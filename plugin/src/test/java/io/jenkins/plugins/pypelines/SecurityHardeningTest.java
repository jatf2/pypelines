package io.jenkins.plugins.pypelines;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import hudson.model.Label;
import hudson.model.Result;
import io.jenkins.plugins.pypelines.runtime.AgentSession;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.SingleFileSCM;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class SecurityHardeningTest {

    @ParameterizedTest
    @ValueSource(strings = {"../secret.py", "/etc/passwd", "ci/../../escape.py", "./Jenkinsfile.py", "C:/foo.py"})
    void rejectsUnsafeScmScriptPaths(String badPath) throws Exception {
        SingleFileSCM scm = new SingleFileSCM("Jenkinsfile.py", "pass");
        assertThrows(IllegalArgumentException.class, () -> new PythonScmFlowDefinition(scm, badPath));
    }

    @Test
    void safeAgentLabelExpressionAlwaysExcludesController(JenkinsRule jenkinsRule) {
        String expr = AgentSession.buildSafeAgentLabelExpression("built-in");
        assertEquals("(built-in) && !built-in", expr);
        Label parsed = Label.parseExpression(expr);
        assertFalse(parsed.matches(jenkinsRule.jenkins), "Controller node must never match agent label expression");
    }

    @Test
    void deletedCreatorUserFallsBackToAnonymousInsteadOfSystem(JenkinsRule jenkinsRule) throws Exception {
        WorkflowJob job = jenkinsRule.createProject(WorkflowJob.class, "auth-fallback");
        job.setDefinition(new PythonFlowDefinition("@pipeline\nasync def main(): pass\n"));
        PythonFlowExecution exec =
                new PythonFlowExecution(null, "pass", null, null, "linux", "non-existent-deleted-user");
        assertEquals(Jenkins.ANONYMOUS2, exec.getAuthentication2());
    }

    @Test
    void inlinePipelineStagesRuntimeOutsideWorkspace(JenkinsRule jenkinsRule) throws Exception {
        jenkinsRule.createOnlineSlave(Label.get("linux"));

        String script = """
                from pypelines import echo, pipeline, sh

                @pipeline(agent="linux")
                async def main() -> None:
                    listing = await sh("ls -A", return_stdout=True)
                    assert isinstance(listing, str)
                    await echo("WORKSPACE_ENTRIES=[" + listing.strip() + "]")
                """;

        WorkflowJob job = jenkinsRule.createProject(WorkflowJob.class, "clean-workspace");
        PythonFlowDefinition definition = new PythonFlowDefinition(script);
        definition.setAgentLabel("linux");
        job.setDefinition(definition);

        WorkflowRun run = jenkinsRule.assertBuildStatus(Result.SUCCESS, job.scheduleBuild2(0));
        jenkinsRule.assertLogContains("WORKSPACE_ENTRIES=[]", run);
    }
}
