package io.jenkins.plugins.pypelines.graph;

import edu.umd.cs.findbugs.annotations.Nullable;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.AtomNode;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.graph.StepNode;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;

/** Pure {@code workflow-api} {@link AtomNode} fallback used when {@code workflow-cps} is absent. */
public class PureStepAtomNode extends AtomNode implements StepNode {

    @Nullable
    private final String descriptorId;

    private final String stepName;

    @Nullable
    private transient StepDescriptor descriptor;

    public PureStepAtomNode(
            FlowExecution exec, String id, String stepName, @Nullable StepDescriptor descriptor, FlowNode... parents) {
        super(exec, id, parents);
        this.stepName = stepName;
        this.descriptor = descriptor;
        this.descriptorId = descriptor != null ? descriptor.getId() : null;
    }

    @Override
    @Nullable
    public StepDescriptor getDescriptor() {
        if (descriptor == null && descriptorId != null) {
            for (StepDescriptor candidate : StepDescriptor.all()) {
                if (descriptorId.equals(candidate.getId())) {
                    descriptor = candidate;
                    break;
                }
            }
        }
        return descriptor;
    }

    @Override
    protected String getTypeDisplayName() {
        StepDescriptor d = getDescriptor();
        return d != null ? d.getDisplayName() : stepName;
    }
}
