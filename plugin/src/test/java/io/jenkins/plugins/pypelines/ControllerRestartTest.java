package io.jenkins.plugins.pypelines;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.Label;
import hudson.model.Result;
import hudson.model.queue.QueueTaskFuture;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.jvnet.hudson.test.junit.jupiter.JenkinsSessionExtension;

class ControllerRestartTest {

    @RegisterExtension
    private final JenkinsSessionExtension sessions = new JenkinsSessionExtension();

    @Test
    void inFlightPipelineFailsCleanlyAfterControllerRestart() throws Throwable {
        sessions.then(r -> {
            r.createOnlineSlave(Label.get("linux"));

            String script = """
                    from pypelines import echo, pipeline, sh, stage

                    @pipeline(agent="linux")
                    async def main() -> None:
                        async with stage("Long stage"):
                            await echo("before-controller-restart")
                            await sh("sleep 60")
                    """;

            WorkflowJob job = r.createProject(WorkflowJob.class, "restart-python");
            PythonFlowDefinition definition = new PythonFlowDefinition(script);
            definition.setAgentLabel("linux");
            job.setDefinition(definition);

            QueueTaskFuture<WorkflowRun> future = job.scheduleBuild2(0);
            assertNotNull(future);
            WorkflowRun run = future.waitForStart();
            r.waitForMessage("before-controller-restart", run);
            Thread.sleep(500);
        });

        sessions.then(r -> {
            WorkflowJob job = r.jenkins.getItemByFullName("restart-python", WorkflowJob.class);
            assertNotNull(job);
            WorkflowRun run = job.getBuildByNumber(1);
            assertNotNull(run);

            r.waitForCompletion(run);
            r.assertBuildStatus(Result.FAILURE, run);
            r.assertLogContains("Jenkins controller restarted while Python pipeline was running", run);

            FlowExecution execution = run.getExecution();
            assertNotNull(execution);
            assertTrue(execution.isComplete(), "Execution must be finalized cleanly after restart");
        });
    }
}
