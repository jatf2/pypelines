package io.jenkins.plugins.pypelines.graph;

import java.util.List;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.BlockEndNode;
import org.jenkinsci.plugins.workflow.graph.BlockStartNode;
import org.jenkinsci.plugins.workflow.graph.FlowNode;

/** Custom {@link BlockEndNode} paired with a stage, parallel, or branch {@link BlockStartNode}. */
public class PythonBlockEndNode extends BlockEndNode<BlockStartNode> {

    private final String typeDisplayName;

    public PythonBlockEndNode(
            FlowExecution exec, String id, BlockStartNode startNode, String typeDisplayName, FlowNode... parents) {
        super(exec, id, startNode, parents);
        this.typeDisplayName = typeDisplayName;
    }

    public PythonBlockEndNode(
            FlowExecution exec, String id, BlockStartNode startNode, String typeDisplayName, List<FlowNode> parents) {
        super(exec, id, startNode, parents);
        this.typeDisplayName = typeDisplayName;
    }

    @Override
    protected String getTypeDisplayName() {
        return typeDisplayName;
    }
}
