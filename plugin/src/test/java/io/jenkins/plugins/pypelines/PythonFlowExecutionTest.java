package io.jenkins.plugins.pypelines;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.Label;
import hudson.model.Result;
import io.jenkins.plugins.pypelines.graph.PythonBlockEndNode;
import io.jenkins.plugins.pypelines.graph.PythonBlockStartNode;
import io.jenkins.plugins.pypelines.graph.PythonStepAtomNode;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jenkinsci.plugins.workflow.actions.LabelAction;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.BlockStartNode;
import org.jenkinsci.plugins.workflow.graph.FlowEndNode;
import org.jenkinsci.plugins.workflow.graph.FlowGraphWalker;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.graph.FlowStartNode;
import org.jenkinsci.plugins.workflow.graphanalysis.DepthFirstScanner;
import org.jenkinsci.plugins.workflow.graphanalysis.FlowScanningUtils;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.jenkinsci.plugins.workflow.support.storage.SimpleXStreamFlowNodeStorage;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class PythonFlowExecutionTest {

    private static final Path MILESTONE1_SCRIPT =
            Path.of("..", "examples", "milestone1_basic.py").toAbsolutePath().normalize();

    @Test
    void milestone1RunsRealPythonOnIsolatedAgentAndBuildsValidStageGraph(JenkinsRule jenkinsRule) throws Exception {
        jenkinsRule.createOnlineSlave(Label.get("linux"));

        String script = Files.readString(MILESTONE1_SCRIPT, StandardCharsets.UTF_8);
        WorkflowJob job = jenkinsRule.createProject(WorkflowJob.class, "milestone1-python");
        PythonFlowDefinition definition = new PythonFlowDefinition(script);
        definition.setAgentLabel("linux");
        job.setDefinition(definition);

        WorkflowRun run = jenkinsRule.assertBuildStatus(Result.SUCCESS, job.scheduleBuild2(0));
        jenkinsRule.assertLogContains("Hello from Python, step-0!", run);
        jenkinsRule.assertLogContains("Hello from Python, step-1!", run);
        jenkinsRule.assertLogContains("Running on: Linux", run);

        FlowExecution execution = run.getExecution();
        assertNotNull(execution);
        assertInstanceOf(PythonFlowExecution.class, execution);
        assertTrue(execution.isComplete());

        List<FlowNode> nodes = new ArrayList<>();
        for (FlowNode node : new FlowGraphWalker(execution)) {
            nodes.add(node);
        }

        assertInstanceOf(FlowEndNode.class, nodes.get(0));
        assertInstanceOf(FlowStartNode.class, nodes.get(nodes.size() - 1));

        List<String> stageLabels = new ArrayList<>();
        long blockEndCount = 0;
        long stepAtomCount = 0;
        for (FlowNode node : nodes) {
            if (node instanceof PythonBlockStartNode) {
                assertSame(execution, node.getExecution());
                node.iterateEnclosingBlocks().forEach(ignored -> {});
                assertFalse(node.getEnclosingBlocks().isEmpty(), "Stage block must be enclosed by FlowStartNode");
                LabelAction label = node.getAction(LabelAction.class);
                if (label != null) {
                    stageLabels.add(label.getDisplayName());
                }
            } else if (node instanceof PythonBlockEndNode) {
                blockEndCount++;
            } else if (node instanceof PythonStepAtomNode) {
                assertSame(execution, node.getExecution());
                node.iterateEnclosingBlocks().forEach(ignored -> {});
                stepAtomCount++;
                // Every step in Milestone 1 must be enclosed by its stage block
                List<? extends BlockStartNode> enclosing = node.getEnclosingBlocks();
                assertTrue(
                        enclosing.stream().anyMatch(PythonBlockStartNode.class::isInstance),
                        "Step atom node must be enclosed by a stage block");
            }
        }

        assertEquals(List.of("Second stage", "First stage"), stageLabels);
        assertEquals(2, blockEndCount, "Each stage start must have a paired BlockEndNode");
        assertEquals(4, stepAtomCount, "Expected 3 echo steps + 1 sh step");

        // Verify pipeline-graph-analysis scanner discovers both labelled stage blocks cleanly
        DepthFirstScanner scanner = new DepthFirstScanner();
        List<FlowNode> labelledBlocks = scanner.filteredNodes(
                execution.getCurrentHeads(), FlowScanningUtils.hasActionPredicate(LabelAction.class));
        assertEquals(2, labelledBlocks.size());

        // Verify XStream storage reload preserves execution binding, descriptors, and enclosing blocks
        SimpleXStreamFlowNodeStorage freshStorage =
                new SimpleXStreamFlowNodeStorage(execution, new File(run.getRootDir(), "workflow"));
        for (FlowNode original : nodes) {
            FlowNode reloaded = freshStorage.getNode(original.getId());
            assertNotNull(reloaded);
            assertSame(execution, reloaded.getExecution());
            reloaded.iterateEnclosingBlocks().forEach(ignored -> {});
            if (reloaded instanceof PythonBlockStartNode reloadedStage) {
                assertTrue(reloadedStage.isBody(), "Reloaded stage node must retain BodyInvocationAction");
                assertNotNull(reloadedStage.getDescriptor(), "Reloaded stage node must resolve StepDescriptor");
            }
        }
    }
}
