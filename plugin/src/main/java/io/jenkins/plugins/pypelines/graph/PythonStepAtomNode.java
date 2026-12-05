package io.jenkins.plugins.pypelines.graph;

import edu.umd.cs.findbugs.annotations.Nullable;
import org.jenkinsci.plugins.workflow.cps.nodes.StepAtomNode;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;

/**
 * {@link StepAtomNode} subclass representing a single Jenkins step invoked from Python so
 * {@code pipeline-graph-view} maps it cleanly as a {@code STEP} node without Groovy CPS.
 */
public class PythonStepAtomNode extends StepAtomNode {

    @Nullable
    private transient FlowExecution pythonExec;

    private final String stepName;

    public PythonStepAtomNode(
            FlowExecution exec, String id, String stepName, @Nullable StepDescriptor descriptor, FlowNode parent) {
        super(CpsExecutionBridge.prepare(exec, id), descriptor, parent);
        this.pythonExec = exec;
        this.stepName = stepName;
    }

    @Override
    public FlowExecution getExecution() {
        return pythonExec != null ? pythonExec : super.getExecution();
    }

    @Override
    protected String getTypeDisplayName() {
        StepDescriptor d = getDescriptor();
        return d != null ? d.getDisplayName() : stepName;
    }
}
