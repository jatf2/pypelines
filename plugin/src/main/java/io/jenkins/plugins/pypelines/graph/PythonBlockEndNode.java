package io.jenkins.plugins.pypelines.graph;

import java.util.List;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.BlockEndNode;
import org.jenkinsci.plugins.workflow.graph.FlowNode;

/** Custom BlockEndNode paired with {@link PythonBlockStartNode}. */
public class PythonBlockEndNode extends BlockEndNode<PythonBlockStartNode> {

    private final String typeDisplayName;

    public PythonBlockEndNode(
            FlowExecution exec,
            String id,
            PythonBlockStartNode startNode,
            String typeDisplayName,
            FlowNode... parents) {
        super(exec, id, startNode, parents);
        this.typeDisplayName = typeDisplayName;
    }

    public PythonBlockEndNode(
            FlowExecution exec,
            String id,
            PythonBlockStartNode startNode,
            String typeDisplayName,
            List<FlowNode> parents) {
        super(exec, id, startNode, parents);
        this.typeDisplayName = typeDisplayName;
    }

    @Override
    protected String getTypeDisplayName() {
        return typeDisplayName;
    }
}
