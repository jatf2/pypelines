package io.jenkins.plugins.pypelines;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.Result;
import java.util.ArrayList;
import java.util.List;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.FlowEndNode;
import org.jenkinsci.plugins.workflow.graph.FlowGraphWalker;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.graph.FlowStartNode;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class PythonFlowExecutionTest {

    @Test
    void workflowJobRunsAndPersistsValidFlowGraph(JenkinsRule jenkinsRule) throws Exception {
        WorkflowJob job = jenkinsRule.createProject(WorkflowJob.class, "python-skeleton");
        PythonFlowDefinition definition =
                new PythonFlowDefinition("@pipeline(agent='linux')\nasync def main(): pass\n");
        definition.setAgentLabel("linux");
        job.setDefinition(definition);

        WorkflowRun run = jenkinsRule.assertBuildStatus(Result.SUCCESS, job.scheduleBuild2(0));
        FlowExecution execution = run.getExecution();
        assertNotNull(execution);
        assertInstanceOf(PythonFlowExecution.class, execution);
        assertTrue(execution.isComplete());

        List<FlowNode> nodes = new ArrayList<>();
        FlowGraphWalker walker = new FlowGraphWalker(execution);
        for (FlowNode node : walker) {
            nodes.add(node);
        }

        assertEquals(2, nodes.size(), "Expected FlowEndNode and FlowStartNode");
        assertInstanceOf(FlowEndNode.class, nodes.get(0));
        assertInstanceOf(FlowStartNode.class, nodes.get(1));
        assertEquals(Result.SUCCESS, ((FlowEndNode) nodes.get(0)).getResult());
    }
}
