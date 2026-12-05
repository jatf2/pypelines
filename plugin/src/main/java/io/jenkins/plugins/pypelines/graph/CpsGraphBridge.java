package io.jenkins.plugins.pypelines.graph;

import edu.umd.cs.findbugs.annotations.Nullable;
import io.jenkins.plugins.pypelines.PythonFlowExecution;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.AtomNode;
import org.jenkinsci.plugins.workflow.graph.BlockStartNode;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;

/** Isolated classloaded holder for optional {@code workflow-cps} graph node subclasses. */
final class CpsGraphBridge {

    private CpsGraphBridge() {}

    static BlockStartNode createBlockStartNode(
            PythonFlowExecution exec, @Nullable StepDescriptor descriptor, FlowNode parent) {
        return new PythonBlockStartNode(exec, descriptor, parent);
    }

    static AtomNode createStepAtomNode(
            FlowExecution exec, String id, String stepName, @Nullable StepDescriptor descriptor, FlowNode parent) {
        return new PythonStepAtomNode(exec, id, stepName, descriptor, parent);
    }
}
