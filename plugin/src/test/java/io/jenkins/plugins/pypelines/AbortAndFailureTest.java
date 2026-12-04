package io.jenkins.plugins.pypelines;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.Label;
import hudson.model.Result;
import hudson.model.queue.QueueTaskFuture;
import io.jenkins.plugins.pypelines.graph.PythonBlockEndNode;
import java.util.concurrent.TimeUnit;
import org.jenkinsci.plugins.workflow.actions.ErrorAction;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.FlowGraphWalker;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class AbortAndFailureTest {

    @Test
    void pythonExceptionFailsBuildAndMarksStageWithErrorAction(JenkinsRule jenkinsRule) throws Exception {
        jenkinsRule.createOnlineSlave(Label.get("linux"));

        String script = """
                from pypelines import echo, pipeline, stage

                @pipeline(agent="linux")
                async def main() -> None:
                    async with stage("Exploding stage"):
                        await echo("before boom")
                        raise RuntimeError("boom")
                """;

        WorkflowJob job = jenkinsRule.createProject(WorkflowJob.class, "failing-python");
        PythonFlowDefinition definition = new PythonFlowDefinition(script);
        definition.setAgentLabel("linux");
        job.setDefinition(definition);

        WorkflowRun run = jenkinsRule.assertBuildStatus(Result.FAILURE, job.scheduleBuild2(0));
        jenkinsRule.assertLogContains("before boom", run);
        jenkinsRule.assertLogContains("RuntimeError: boom", run);

        FlowExecution execution = run.getExecution();
        assertNotNull(execution);

        boolean foundStageError = false;
        for (FlowNode node : new FlowGraphWalker(execution)) {
            if (node instanceof PythonBlockEndNode && node.getAction(ErrorAction.class) != null) {
                foundStageError = true;
            }
        }
        assertTrue(foundStageError, "Failing stage BlockEndNode must carry an ErrorAction");
    }

    @Test
    void abortInterruptsLongRunningShellStepCleanly(JenkinsRule jenkinsRule) throws Exception {
        jenkinsRule.createOnlineSlave(Label.get("linux"));

        String script = """
                from pypelines import echo, pipeline, sh, stage

                @pipeline(agent="linux")
                async def main() -> None:
                    async with stage("Slow stage"):
                        await echo("entering-long-sleep")
                        await sh("sleep 60")
                """;

        WorkflowJob job = jenkinsRule.createProject(WorkflowJob.class, "abort-python");
        PythonFlowDefinition definition = new PythonFlowDefinition(script);
        definition.setAgentLabel("linux");
        job.setDefinition(definition);

        QueueTaskFuture<WorkflowRun> future = job.scheduleBuild2(0);
        assertNotNull(future);
        WorkflowRun run = future.waitForStart();
        jenkinsRule.waitForMessage("entering-long-sleep", run);

        // Give sh("sleep 60") a brief moment to launch, then stop the build
        Thread.sleep(500);
        run.doStop();

        WorkflowRun finished = future.get(20, TimeUnit.SECONDS);
        jenkinsRule.assertBuildStatus(Result.ABORTED, finished);
    }

    @Test
    void abruptWorkerCrashWithoutExecutionCompleteFailsBuildPromptly(JenkinsRule jenkinsRule) throws Exception {
        jenkinsRule.createOnlineSlave(Label.get("linux"));

        String script = """
                import os
                from pypelines import pipeline

                @pipeline(agent="linux")
                async def main() -> None:
                    os._exit(42)
                """;

        WorkflowJob job = jenkinsRule.createProject(WorkflowJob.class, "crash-python");
        PythonFlowDefinition definition = new PythonFlowDefinition(script);
        definition.setAgentLabel("linux");
        job.setDefinition(definition);

        WorkflowRun run = jenkinsRule.assertBuildStatus(Result.FAILURE, job.scheduleBuild2(0));
        jenkinsRule.assertLogContains("Python worker exited unexpectedly with exit code 42", run);
    }
}
