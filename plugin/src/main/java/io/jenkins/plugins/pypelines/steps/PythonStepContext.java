package io.jenkins.plugins.pypelines.steps;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.EnvVars;
import hudson.FilePath;
import hudson.Launcher;
import hudson.model.Computer;
import hudson.model.Node;
import hudson.model.Result;
import hudson.model.Run;
import hudson.model.TaskListener;
import io.jenkins.plugins.pypelines.PythonFlowExecution;
import io.jenkins.plugins.pypelines.runtime.AgentContext;
import java.io.IOException;
import java.util.Objects;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.steps.BodyInvoker;
import org.jenkinsci.plugins.workflow.steps.StepContext;

/** {@link StepContext} implementation bridging native Jenkins Steps with Pypelines RPC callbacks. */
public final class PythonStepContext extends StepContext {

    private static final long serialVersionUID = 1L;

    @FunctionalInterface
    public interface CompletionCallback {
        void onComplete(@Nullable Object returnValue, @Nullable Throwable failure);
    }

    private final String nodeId;
    private transient PythonFlowExecution execution;
    private transient AgentContext agentContext;
    private transient FlowNode flowNode;
    private transient CompletionCallback callback;

    public PythonStepContext(
            PythonFlowExecution execution, AgentContext agentContext, FlowNode flowNode, CompletionCallback callback) {
        this.nodeId = flowNode.getId();
        this.execution = execution;
        this.agentContext = agentContext;
        this.flowNode = flowNode;
        this.callback = callback;
    }

    @Override
    @CheckForNull
    public <T> T get(Class<T> key) throws IOException, InterruptedException {
        if (key == Run.class) {
            return key.cast(agentContext.run());
        }
        if (key == TaskListener.class) {
            return key.cast(agentContext.listener());
        }
        if (key == FilePath.class) {
            return key.cast(agentContext.workspace());
        }
        if (key == Launcher.class) {
            return key.cast(agentContext.launcher());
        }
        if (key == EnvVars.class) {
            return key.cast(agentContext.env());
        }
        if (key == Computer.class) {
            return key.cast(agentContext.computer());
        }
        if (key == Node.class) {
            return key.cast(agentContext.node());
        }
        if (key == FlowNode.class) {
            return key.cast(flowNode);
        }
        if (key == FlowExecution.class) {
            return key.cast(execution);
        }
        return null;
    }

    @Override
    public void onSuccess(@Nullable Object returnValue) {
        callback.onComplete(returnValue, null);
    }

    @Override
    public void onFailure(@NonNull Throwable t) {
        callback.onComplete(null, t);
    }

    @Override
    public boolean isReady() {
        return agentContext != null;
    }

    @Override
    public ListenableFuture<Void> saveState() {
        return Futures.immediateFuture(null);
    }

    @Override
    public void setResult(Result r) {
        if (agentContext != null) {
            agentContext.run().setResult(r);
        }
    }

    @Override
    public BodyInvoker newBodyInvoker() throws IllegalStateException {
        throw new IllegalStateException("BodyInvoker is not supported for atomic Python steps");
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PythonStepContext that)) {
            return false;
        }
        return Objects.equals(nodeId, that.nodeId) && Objects.equals(execution, that.execution);
    }

    @Override
    public int hashCode() {
        return Objects.hash(nodeId, execution);
    }
}
