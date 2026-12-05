package io.jenkins.plugins.pypelines.graph;

import edu.umd.cs.findbugs.annotations.Nullable;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.BlockStartNode;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.graph.StepNode;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;

/** Pure {@code workflow-api} {@link BlockStartNode} fallback used when {@code workflow-cps} is absent. */
public class PureBlockStartNode extends BlockStartNode implements StepNode {

    @Nullable
    private final String descriptorId;

    private final String typeDisplayName;

    @Nullable
    private transient StepDescriptor descriptor;

    public PureBlockStartNode(
            FlowExecution exec,
            String id,
            String typeDisplayName,
            @Nullable StepDescriptor descriptor,
            FlowNode... parents) {
        super(exec, id, parents);
        this.typeDisplayName = typeDisplayName;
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
        return typeDisplayName;
    }
}
