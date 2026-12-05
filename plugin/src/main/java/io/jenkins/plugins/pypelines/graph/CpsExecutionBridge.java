package io.jenkins.plugins.pypelines.graph;

import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.model.Action;
import hudson.model.Queue;
import io.jenkins.plugins.pypelines.PythonFlowExecution;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import org.jenkinsci.plugins.workflow.cps.CpsFlowExecution;
import org.jenkinsci.plugins.workflow.flow.FlowDurabilityHint;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.flow.FlowExecutionOwner;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.graph.GraphLookupView;
import org.springframework.security.core.Authentication;

/**
 * Minimal {@link CpsFlowExecution} adapter used solely to satisfy the {@code StepStartNode} /
 * {@code StepAtomNode} constructor signatures without running Groovy CPS. All {@link FlowNode}
 * graph, action, and owner operations delegate directly to the owning {@link FlowExecution}.
 */
final class CpsExecutionBridge extends CpsFlowExecution {

    private final FlowExecution delegate;

    @Nullable
    private final String preallocatedId;

    private CpsExecutionBridge(FlowExecution delegate, @Nullable String preallocatedId) throws IOException {
        super("", true, new DelegateOwner(delegate), FlowDurabilityHint.MAX_SURVIVABILITY);
        this.delegate = delegate;
        this.preallocatedId = preallocatedId;
    }

    static CpsExecutionBridge create(FlowExecution delegate, @Nullable String preallocatedId) {
        try {
            return new CpsExecutionBridge(delegate, preallocatedId);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to initialize CpsExecutionBridge", e);
        }
    }

    @Override
    public String iotaStr() {
        if (preallocatedId != null) {
            return preallocatedId;
        }
        if (delegate instanceof PythonFlowExecution pythonExec) {
            return pythonExec.allocateNodeId();
        }
        throw new IllegalStateException("No preallocatedId and delegate is not a PythonFlowExecution");
    }

    @Override
    public FlowExecutionOwner getOwner() {
        return delegate.getOwner();
    }

    @Override
    @Nullable
    public FlowNode getNode(String id) throws IOException {
        return delegate.getNode(id);
    }

    @Override
    protected synchronized GraphLookupView getInternalGraphLookup() {
        return delegate;
    }

    @Override
    public boolean equals(Object obj) {
        return obj == this || delegate.equals(obj);
    }

    @Override
    public int hashCode() {
        return delegate.hashCode();
    }

    @Override
    public List<Action> loadActions(FlowNode node) throws IOException {
        return delegate.loadActions(node);
    }

    @Override
    public void saveActions(FlowNode node, List<Action> actions) throws IOException {
        delegate.saveActions(node, actions);
    }

    @Override
    public boolean isComplete() {
        return delegate.isComplete();
    }

    @Override
    public List<FlowNode> getCurrentHeads() {
        return delegate.getCurrentHeads();
    }

    @Override
    public String getUrl() throws IOException {
        return delegate.getUrl();
    }

    @Override
    public Authentication getAuthentication2() {
        return delegate.getAuthentication2();
    }

    private static final class DelegateOwner extends FlowExecutionOwner {

        private static final long serialVersionUID = 1L;
        private final transient FlowExecution delegate;

        DelegateOwner(FlowExecution delegate) {
            this.delegate = delegate;
        }

        @Override
        public FlowExecution get() {
            return delegate;
        }

        @Override
        public FlowExecution getOrNull() {
            return delegate;
        }

        @Override
        public File getRootDir() throws IOException {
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
