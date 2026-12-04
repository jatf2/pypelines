package io.jenkins.plugins.pypelines;

import static org.junit.jupiter.api.Assertions.assertEquals;

import hudson.model.Label;
import hudson.model.Result;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.SingleFileSCM;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class ScmFlowDefinitionTest {

    @Test
    void loadsAndExecutesJenkinsfilePyFromScm(JenkinsRule jenkinsRule) throws Exception {
        jenkinsRule.createOnlineSlave(Label.get("linux"));

        String script = """
                from pypelines import echo, pipeline, stage

                @pipeline(agent="linux")
                async def main() -> None:
                    async with stage("SCM Stage"):
                        await echo("loaded-from-scm-ok")
                """;

        SingleFileSCM scm = new SingleFileSCM("Jenkinsfile.py", script);
        PythonScmFlowDefinition definition = new PythonScmFlowDefinition(scm, "Jenkinsfile.py");
        definition.setAgentLabel("linux");

        WorkflowJob job = jenkinsRule.createProject(WorkflowJob.class, "scm-python");
        job.setDefinition(definition);
        assertEquals(1, definition.getSCMs().size());

        WorkflowRun run = jenkinsRule.assertBuildStatus(Result.SUCCESS, job.scheduleBuild2(0));
        jenkinsRule.assertLogContains("loaded-from-scm-ok", run);
    }
}
