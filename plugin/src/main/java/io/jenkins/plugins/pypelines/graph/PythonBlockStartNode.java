package io.jenkins.plugins.pypelines.graph;

import edu.umd.cs.findbugs.annotations.Nullable;
import io.jenkins.plugins.pypelines.PythonFlowExecution;
import org.jenkinsci.plugins.workflow.cps.nodes.StepStartNode;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;

/**
 * {@link StepStartNode} subclass bound to {@link PythonFlowExecution} so {@code pipeline-graph-view}
 * and {@code pipeline-stage-view} render Python stages, parallel blocks, and parallel branches
 * natively without executing Groovy CPS.
 */
public class PythonBlockStartNode extends StepStartNode {

    @Nullable
    private transient PythonFlowExecution pythonExec;

    public PythonBlockStartNode(PythonFlowExecution exec, @Nullable StepDescriptor descriptor, FlowNode parent) {
        super(CpsExecutionBridge.prepare(exec, null), descriptor, parent);
        this.pythonExec = exec;
    }

    @Override
    public FlowExecution getExecution() {
        return pythonExec != null ? pythonExec : super.getExecution();
    }
}
