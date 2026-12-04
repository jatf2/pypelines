package io.jenkins.plugins.pypelines;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.ExtensionList;
import hudson.model.Action;
import hudson.model.Computer;
import hudson.model.Result;
import hudson.security.ACL;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.CauseOfInterruption;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.actions.ErrorAction;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.flow.FlowExecutionOwner;
import org.jenkinsci.plugins.workflow.flow.GraphListener;
import org.jenkinsci.plugins.workflow.graph.FlowEndNode;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.graph.FlowStartNode;
import org.jenkinsci.plugins.workflow.steps.StepExecution;
import org.jenkinsci.plugins.workflow.support.storage.FlowNodeStorage;
import org.jenkinsci.plugins.workflow.support.storage.SimpleXStreamFlowNodeStorage;
import org.springframework.security.core.Authentication;

/**
 * {@link FlowExecution} backed by an isolated CPython worker communicating over NDJSON RPC.
 *
 * <p>All live runtime handles (storage, listeners, streams, processes) are {@code transient} so
 * Jenkins XStream serialization remains clean and deterministic.
 */
public class PythonFlowExecution extends FlowExecution {

    private static final Logger LOGGER = Logger.getLogger(PythonFlowExecution.class.getName());

    private final String script;

    @Nullable
    private final String agentLabel;

    private final AtomicInteger idGenerator = new AtomicInteger(1);
    private final List<String> headIds = new ArrayList<>();

    @Nullable
    private String startNodeId;

    private boolean done;

    private transient FlowExecutionOwner owner;
    private transient FlowNodeStorage storage;
    private transient List<GraphListener> listeners;
    private transient Map<String, FlowNode> currentHeads;
    private transient Authentication authentication;

    public PythonFlowExecution(FlowExecutionOwner owner, String script, @Nullable String agentLabel) {
        this.owner = owner;
        this.script = script;
        this.agentLabel = agentLabel;
        this.authentication = Jenkins.getAuthentication2();
        initTransientState();
    }

    private synchronized void initTransientState() {
        if (this.listeners == null) {
            this.listeners = new CopyOnWriteArrayList<>();
        }
        if (this.currentHeads == null) {
            this.currentHeads = new LinkedHashMap<>();
        }
        if (this.authentication == null) {
            this.authentication = ACL.SYSTEM2;
        }
    }

    public String getScript() {
        return script;
    }

    @Nullable
    public String getAgentLabel() {
        return agentLabel;
    }

    public String allocateNodeId() {
        return String.valueOf(idGenerator.incrementAndGet());
    }

    private synchronized FlowNodeStorage getStorage() throws IOException {
        if (storage == null) {
            if (owner == null) {
                throw new IOException("FlowExecutionOwner is not initialized");
            }
            storage = new SimpleXStreamFlowNodeStorage(this, new File(owner.getRootDir(), "workflow"));
        }
        return storage;
    }

    @Override
    public void start() throws IOException {
        initTransientState();
        FlowStartNode startNode = new FlowStartNode(this, allocateNodeId());
        synchronized (this) {
            startNodeId = startNode.getId();
            recordNewHead(startNode, null);
        }
        fireGraphListeners(startNode);

        // Phase 2 skeleton: complete asynchronously so WorkflowRun attaches its GraphListener.
        // Phase 3 connects this async task to the isolated CPython worker on a Linux agent.
        Computer.threadPoolForRemoting.submit(() -> {
            try {
                completeExecution(Result.SUCCESS, null);
            } catch (IOException e) {
                LOGGER.log(Level.SEVERE, "Failed to complete PythonFlowExecution", e);
            }
        });
    }

    @Override
    public synchronized void onLoad(FlowExecutionOwner owner) throws IOException {
        this.owner = owner;
        initTransientState();
        FlowNodeStorage nodeStorage = getStorage();
        currentHeads.clear();
        for (String headId : headIds) {
            FlowNode node = nodeStorage.getNode(headId);
            if (node != null) {
                currentHeads.put(headId, node);
            }
        }
    }

    @Override
    public synchronized FlowExecutionOwner getOwner() {
        return owner;
    }

    @Override
    public synchronized List<FlowNode> getCurrentHeads() {
        initTransientState();
        return List.copyOf(currentHeads.values());
    }

    @Override
    public synchronized boolean isCurrentHead(FlowNode n) {
        initTransientState();
        return currentHeads.containsKey(n.getId());
    }

    @Override
    public synchronized boolean isComplete() {
        return done || super.isComplete();
    }

    @Override
    public ListenableFuture<List<StepExecution>> getCurrentExecutions(boolean innerMostOnly) {
        return Futures.immediateFuture(Collections.emptyList());
    }

    @Override
    public void interrupt(Result r, CauseOfInterruption... causes) throws IOException, InterruptedException {
        if (isComplete()) {
            return;
        }
        StringBuilder reason = new StringBuilder("Build interrupted");
        if (causes != null && causes.length > 0) {
            reason.append(": ").append(causes[0].getShortDescription());
        }
        completeExecution(r, new InterruptedException(reason.toString()));
    }

    @Override
    public void addListener(GraphListener listener) {
        FlowNode completedEndNode = null;
        synchronized (this) {
            initTransientState();
            listeners.add(listener);
            if (done && currentHeads.size() == 1) {
                FlowNode head = currentHeads.values().iterator().next();
                if (head instanceof FlowEndNode) {
                    completedEndNode = head;
                }
            }
        }
        if (completedEndNode != null) {
            notifyListenerSafely(listener, completedEndNode);
        }
    }

    @Override
    public void removeListener(GraphListener listener) {
        initTransientState();
        listeners.remove(listener);
    }

    @Override
    @CheckForNull
    public FlowNode getNode(String id) throws IOException {
        return getStorage().getNode(id);
    }

    @Override
    public List<Action> loadActions(FlowNode node) throws IOException {
        return getStorage().loadActions(node);
    }

    @Override
    public void saveActions(FlowNode node, List<Action> actions) throws IOException {
        getStorage().saveActions(node, actions);
    }

    @NonNull
    @Override
    public Authentication getAuthentication2() {
        initTransientState();
        return authentication;
    }

    /** Persist a newly created head node, optionally replacing a previous head. */
    protected synchronized void recordNewHead(FlowNode node, @Nullable String replacedHeadId) throws IOException {
        initTransientState();
        FlowNodeStorage nodeStorage = getStorage();
        nodeStorage.storeNode(node);
        if (replacedHeadId != null) {
            currentHeads.remove(replacedHeadId);
            headIds.remove(replacedHeadId);
        }
        currentHeads.put(node.getId(), node);
        if (!headIds.contains(node.getId())) {
            headIds.add(node.getId());
        }
    }

    /** Finalize the FlowExecution by appending a FlowEndNode and flushing storage. */
    protected void completeExecution(Result result, @Nullable Throwable failure) throws IOException {
        FlowEndNode endNode;
        synchronized (this) {
            if (done) {
                return;
            }
            FlowNodeStorage nodeStorage = getStorage();
            FlowStartNode startNode = startNodeId != null ? (FlowStartNode) nodeStorage.getNode(startNodeId) : null;
            if (startNode == null) {
                startNode = new FlowStartNode(this, allocateNodeId());
                startNodeId = startNode.getId();
                nodeStorage.storeNode(startNode);
            }
            FlowNode[] parents = currentHeads.isEmpty()
                    ? new FlowNode[] {startNode}
                    : currentHeads.values().toArray(new FlowNode[0]);
            endNode = new FlowEndNode(this, allocateNodeId(), startNode, result, parents);
            if (failure != null) {
                endNode.addAction(new ErrorAction(failure));
            }
            currentHeads.clear();
            headIds.clear();
            currentHeads.put(endNode.getId(), endNode);
            headIds.add(endNode.getId());
            done = true;
            nodeStorage.storeNode(endNode);
            nodeStorage.flush();
        }
        fireGraphListeners(endNode);
    }

    protected void fireGraphListeners(FlowNode node) {
        initTransientState();
        for (GraphListener listener : listeners) {
            notifyListenerSafely(listener, node);
        }
        for (GraphListener listener : ExtensionList.lookup(GraphListener.class)) {
            notifyListenerSafely(listener, node);
        }
    }

    private static void notifyListenerSafely(GraphListener listener, FlowNode node) {
        try {
            listener.onNewHead(node);
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "GraphListener " + listener.getClass().getName() + " threw an exception", e);
        }
    }
}
