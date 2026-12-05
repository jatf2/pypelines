package io.jenkins.plugins.pypelines.graph;

import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.model.Queue;
import io.jenkins.plugins.pypelines.PythonFlowExecution;
import java.io.IOException;
import org.jenkinsci.plugins.workflow.cps.CpsFlowExecution;
import org.jenkinsci.plugins.workflow.cps.nodes.StepStartNode;
import org.jenkinsci.plugins.workflow.flow.FlowDurabilityHint;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.flow.FlowExecutionOwner;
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

    public PythonBlockStartNode(PythonFlowExecution exec, @Nullable StepDescriptor descriptor, FlowNode parent)
            throws IOException {
        super(new CpsBridge(exec), descriptor, parent);
        this.pythonExec = exec;
    }

    @Override
    public FlowExecution getExecution() {
        return pythonExec != null ? pythonExec : super.getExecution();
    }

    private static final class CpsBridge extends CpsFlowExecution {

        private final PythonFlowExecution delegate;

        CpsBridge(PythonFlowExecution delegate) throws IOException {
            super("", true, new DummyOwner(delegate), FlowDurabilityHint.MAX_SURVIVABILITY);
            this.delegate = delegate;
        }

        @Override
        public String iotaStr() {
            return delegate.allocateNodeId();
        }
    }

    private static final class DummyOwner extends FlowExecutionOwner {

        private static final long serialVersionUID = 1L;
        private final transient PythonFlowExecution delegate;

        DummyOwner(PythonFlowExecution delegate) {
            this.delegate = delegate;
        }

        @Override
        public FlowExecution get() throws IOException {
            return delegate;
        }

        @Override
        public FlowExecution getOrNull() {
            return delegate;
        }

        @Override
        public java.io.File getRootDir() throws IOException {
            return delegate.getOwner().getRootDir();
        }

        @Override
        public Queue.Executable getExecutable() throws IOException {
            return delegate.getOwner().getExecutable();
        }

        @Override
        public String getUrl() throws IOException {
            return delegate.getOwner().getUrl();
        }

        @Override
        public boolean equals(Object o) {
            return this == o;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }
}
