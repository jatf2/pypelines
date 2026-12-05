package io.jenkins.plugins.pypelines;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.BooleanParameterDefinition;
import hudson.model.Cause;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Label;
import hudson.model.ParametersDefinitionProperty;
import hudson.model.Result;
import hudson.model.StringParameterDefinition;
import hudson.tasks.Shell;
import io.jenkins.plugins.pypelines.graph.PythonBlockEndNode;
import io.jenkins.plugins.pypelines.graph.PythonBlockStartNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.jenkinsci.plugins.workflow.actions.ThreadNameAction;
import org.jenkinsci.plugins.workflow.cps.steps.ParallelStep;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.FlowGraphWalker;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.jenkinsci.plugins.workflow.support.steps.StageStep;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class ParallelAndBuildJobTest {

    private static final Path PARALLEL_SCRIPT =
            Path.of("..", "examples", "parallel_stages.py").toAbsolutePath().normalize();
    private static final Path DOWNSTREAM_SCRIPT =
            Path.of("..", "examples", "trigger_downstream.py").toAbsolutePath().normalize();

    @Test
    void buildJobTriggersDownstreamWithNativeUpstreamCause(JenkinsRule jenkinsRule) throws Exception {
        jenkinsRule.createOnlineSlave(Label.get("linux"));

        FreeStyleProject downstream = jenkinsRule.createFreeStyleProject("downstream-job");
        downstream.addProperty(new ParametersDefinitionProperty(
                new StringParameterDefinition("ENV", "dev", "Target environment"),
                new BooleanParameterDefinition("DRY_RUN", true, "Dry run flag")));
        downstream.getBuildersList().add(new Shell("echo downstream-env=$ENV dry=$DRY_RUN"));

        String script = Files.readString(DOWNSTREAM_SCRIPT, StandardCharsets.UTF_8);
        WorkflowJob upstream = jenkinsRule.createProject(WorkflowJob.class, "upstream-python");
        PythonFlowDefinition definition = new PythonFlowDefinition(script);
        definition.setAgentLabel("linux");
        upstream.setDefinition(definition);

        WorkflowRun parentRun = jenkinsRule.assertBuildStatus(Result.SUCCESS, upstream.scheduleBuild2(0));
        jenkinsRule.assertLogContains("Downstream #1 finished with SUCCESS", parentRun);

        FreeStyleBuild childRun = downstream.getLastBuild();
        assertNotNull(childRun, "Downstream build must have been triggered");
        jenkinsRule.assertLogContains("downstream-env=staging dry=false", childRun);

        Cause.UpstreamCause upstreamCause = childRun.getCause(Cause.UpstreamCause.class);
        assertNotNull(upstreamCause, "Downstream build must carry native UpstreamCause");
        assertEquals(upstream.getFullName(), upstreamCause.getUpstreamProject());
        assertEquals(parentRun.getNumber(), upstreamCause.getUpstreamBuild());
    }

    @Test
    void parallelExecutesConcurrentBranchesAndJoinsGraph(JenkinsRule jenkinsRule) throws Exception {
        jenkinsRule.createOnlineSlave(Label.get("linux"));

        String script = Files.readString(PARALLEL_SCRIPT, StandardCharsets.UTF_8);
        WorkflowJob job = jenkinsRule.createProject(WorkflowJob.class, "parallel-python");
        PythonFlowDefinition definition = new PythonFlowDefinition(script);
        definition.setAgentLabel("linux");
        job.setDefinition(definition);

        WorkflowRun run = jenkinsRule.assertBuildStatus(Result.SUCCESS, job.scheduleBuild2(0));
        jenkinsRule.assertLogContains("lint-ok", run);
        jenkinsRule.assertLogContains("tests-ok", run);

        FlowExecution execution = run.getExecution();
        assertNotNull(execution);

        Set<String> threadNames = new HashSet<>();
        int parallelBlocks = 0;
        int parallelBranches = 0;
        int nestedStages = 0;
        boolean foundParallelJoinWithTwoParents = false;
        for (FlowNode node : new FlowGraphWalker(execution)) {
            node.iterateEnclosingBlocks().forEach(ignored -> {});
            if (node instanceof PythonBlockStartNode startNode) {
                ThreadNameAction tna = startNode.getAction(ThreadNameAction.class);
                if (tna != null) {
                    threadNames.add(tna.getThreadName());
                    assertTrue(startNode.isBody(), "Parallel branch node must carry BodyInvocationAction");
                    assertEquals(
                            ParallelStep.DescriptorImpl.class,
                            startNode.getDescriptor().getClass());
                    parallelBranches++;
                } else if (startNode.getDescriptor() instanceof ParallelStep.DescriptorImpl) {
                    assertFalse(startNode.isBody(), "Outer parallel block must not carry BodyInvocationAction");
                    parallelBlocks++;
                } else if (startNode.getDescriptor() instanceof StageStep.DescriptorImpl) {
                    assertTrue(startNode.isBody(), "Stage block must carry BodyInvocationAction");
                    nestedStages++;
                }
            } else if (node instanceof PythonBlockEndNode && node.getParents().size() == 2) {
                foundParallelJoinWithTwoParents = true;
            }
        }

        assertEquals(Set.of("lint", "tests"), threadNames);
        assertEquals(1, parallelBlocks, "Expected 1 outer parallel block");
        assertEquals(2, parallelBranches, "Expected 2 parallel branches");
        assertEquals(2, nestedStages, "Expected 2 nested stages inside parallel branches");
        assertTrue(foundParallelJoinWithTwoParents, "Parallel BlockEndNode must join both sibling branch end nodes");
    }

    @Test
    void parallelFailFastCancelsSurvivingBranch(JenkinsRule jenkinsRule) throws Exception {
        jenkinsRule.createOnlineSlave(Label.get("linux"));

        String script = """
                import asyncio
                from pypelines import parallel, pipeline, sh

                async def fast_fail() -> None:
                    await asyncio.sleep(0.3)
                    raise RuntimeError("fast-branch-boom")

                async def slow_branch() -> None:
                    await sh("sleep 60")

                @pipeline(agent="linux")
                async def main() -> None:
                    await parallel({"fast": fast_fail(), "slow": slow_branch()}, fail_fast=True)
                """;

        WorkflowJob job = jenkinsRule.createProject(WorkflowJob.class, "parallel-fail-fast");
        PythonFlowDefinition definition = new PythonFlowDefinition(script);
        definition.setAgentLabel("linux");
        job.setDefinition(definition);

        long startNanos = System.nanoTime();
        WorkflowRun run = jenkinsRule.assertBuildStatus(Result.FAILURE, job.scheduleBuild2(0));
        long elapsedSeconds = (System.nanoTime() - startNanos) / 1_000_000_000L;

        jenkinsRule.assertLogContains("fast-branch-boom", run);
        assertTrue(
                elapsedSeconds < 25,
                "fail_fast=True should stop the 60s shell step immediately (took " + elapsedSeconds + "s)");
        FlowExecution execution = run.getExecution();
        assertNotNull(execution);
        assertTrue(
                execution.getCurrentExecutions(false).get().isEmpty(),
                "No orphaned StepExecutions may remain active after fail_fast termination");
    }
}
