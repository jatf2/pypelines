package io.jenkins.plugins.pypelines;

import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.ExtensionList;
import hudson.model.Action;
import hudson.model.Computer;
import hudson.model.Queue;
import hudson.model.Result;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.model.User;
import hudson.model.queue.Tasks;
import hudson.scm.SCM;
import hudson.security.ACL;
import io.jenkins.plugins.pypelines.graph.GraphNodeFactory;
import io.jenkins.plugins.pypelines.graph.PythonBlockEndNode;
import io.jenkins.plugins.pypelines.graph.PythonBranchLabelAction;
import io.jenkins.plugins.pypelines.rpc.ErrorInfo;
import io.jenkins.plugins.pypelines.rpc.RpcMessage;
import io.jenkins.plugins.pypelines.rpc.RpcSession;
import io.jenkins.plugins.pypelines.runtime.AgentContext;
import io.jenkins.plugins.pypelines.runtime.AgentSession;
import io.jenkins.plugins.pypelines.steps.StepDispatcher;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.CauseOfInterruption;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.actions.BodyInvocationAction;
import org.jenkinsci.plugins.workflow.actions.ErrorAction;
import org.jenkinsci.plugins.workflow.actions.LabelAction;
import org.jenkinsci.plugins.workflow.actions.TimingAction;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.flow.FlowExecutionOwner;
import org.jenkinsci.plugins.workflow.flow.GraphListener;
import org.jenkinsci.plugins.workflow.graph.BlockStartNode;
import org.jenkinsci.plugins.workflow.graph.FlowEndNode;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.graph.FlowStartNode;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;
import org.jenkinsci.plugins.workflow.steps.StepExecution;
import org.jenkinsci.plugins.workflow.support.storage.FlowNodeStorage;
import org.jenkinsci.plugins.workflow.support.storage.SimpleXStreamFlowNodeStorage;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

/**
 * {@link FlowExecution} backed by an isolated CPython worker communicating over NDJSON RPC.
 *
 * <p>All live runtime handles (storage, listeners, streams, processes, sessions) are {@code
 * transient} so Jenkins XStream serialization remains clean and deterministic.
 */
public class PythonFlowExecution extends FlowExecution {

    private static final Logger LOGGER = Logger.getLogger(PythonFlowExecution.class.getName());
    private static final long CANCEL_GRACE_MILLIS = 5_000L;
    private static final List<String> CAPABILITIES =
            List.of("stage", "echo", "sh", "build", "waitForBuild", "parallel");

    @Nullable
    private final String script;

    @Nullable
    private final SCM scm;

    @Nullable
    private final String scriptPath;

    @Nullable
    private final String agentLabel;

    @Nullable
    private final String user;

    private int nextNodeId = 1;
    private final List<String> headIds = new ArrayList<>();

    @Nullable
    private String startNodeId;

    private boolean done;

    private transient FlowExecutionOwner owner;
    private transient FlowNodeStorage storage;
    private transient List<GraphListener> listeners;
    private transient Map<String, FlowNode> currentHeads;
    private transient Map<String, FlowNode> branchHeads;
    private transient Map<String, BlockStartNode> activeBlocks;
    private transient Map<String, List<FlowNode>> parallelBranchEnds;

    @Nullable
    private transient Object cpsBridge;

    @Nullable
    private transient volatile AgentSession activeAgentSession;

    @Nullable
    private transient volatile RpcSession activeRpcSession;

    @Nullable
    private transient volatile StepDispatcher activeStepDispatcher;

    private transient volatile boolean executionCompleteReceived;
    private transient volatile boolean interrupted;

    @Nullable
    private transient volatile Result pendingResult;

    @Nullable
    private transient volatile Throwable pendingFailure;

    public PythonFlowExecution(FlowExecutionOwner owner, String script, @Nullable String agentLabel) {
        this(owner, script, null, null, agentLabel, captureCreatorUserId());
    }

    public PythonFlowExecution(FlowExecutionOwner owner, SCM scm, String scriptPath, @Nullable String agentLabel) {
        this(owner, null, scm, scriptPath, agentLabel, captureCreatorUserId());
    }

    PythonFlowExecution(
            FlowExecutionOwner owner,
            @Nullable String script,
            @Nullable SCM scm,
            @Nullable String scriptPath,
            @Nullable String agentLabel,
            @Nullable String user) {
        this.owner = owner;
        this.script = script;
        this.scm = scm;
        this.scriptPath = scriptPath;
        this.agentLabel = agentLabel;
        this.user = user;
        initTransientState();
    }

    @Nullable
    private static String captureCreatorUserId() {
        Authentication auth = Jenkins.getAuthentication2();
        return auth.equals(ACL.SYSTEM2) ? null : auth.getName();
    }

    private synchronized void initTransientState() {
        if (this.listeners == null) {
            this.listeners = new CopyOnWriteArrayList<>();
        }
        if (this.currentHeads == null) {
            this.currentHeads = new LinkedHashMap<>();
        }
        if (this.branchHeads == null) {
            this.branchHeads = new HashMap<>();
        }
        if (this.activeBlocks == null) {
            this.activeBlocks = new HashMap<>();
        }
        if (this.parallelBranchEnds == null) {
            this.parallelBranchEnds = new HashMap<>();
        }
    }

    @Nullable
    public String getScript() {
        return script;
    }

    @Nullable
    public String getAgentLabel() {
        return agentLabel;
    }

    public synchronized String allocateNodeId() {
        return String.valueOf(++nextNodeId);
    }

    /** Return or lazily create the shared optional CPS execution bridge for this execution. */
    public synchronized Object getOrCreateCpsBridge(Supplier<Object> factory) {
        if (cpsBridge == null) {
            cpsBridge = factory.get();
        }
        return cpsBridge;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof FlowExecution)) {
            return false;
        }
        Object bridge;
        synchronized (this) {
            bridge = cpsBridge;
        }
        return bridge != null && bridge == obj;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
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
        startNode.addAction(new TimingAction());
        synchronized (this) {
            startNodeId = startNode.getId();
            recordNewHead(startNode, null, "main");
        }
        fireGraphListeners(startNode);

        Computer.threadPoolForRemoting.submit(this::runWorkerLifecycle);
    }

    private void runWorkerLifecycle() {
        TaskListener listener = null;
        try {
            FlowExecutionOwner execOwner = getOwner();
            listener = execOwner.getListener();
            Queue.Executable executable = execOwner.getExecutable();
            if (!(executable instanceof Run<?, ?> run)) {
                throw new IOException("FlowExecutionOwner executable is not a Run: " + executable);
            }

            AgentSession agentSession =
                    new AgentSession(run, listener, agentLabel, script, scm, scriptPath, getAuthentication2());
            this.activeAgentSession = agentSession;

            agentSession.execute((agentContext, sdkDir, stagedScript) -> {
                StepDispatcher dispatcher = new StepDispatcher();
                this.activeStepDispatcher = dispatcher;
                try (RpcSession rpcSession = new RpcSession()) {
                    this.activeRpcSession = rpcSession;
                    int exitCode = rpcSession.run(
                            agentContext,
                            sdkDir,
                            stagedScript,
                            (msg, session) -> handleRpcMessage(msg, agentContext, dispatcher, session));
                    if (!executionCompleteReceived && !isComplete()) {
                        String errMsg = "Python worker exited unexpectedly with exit code "
                                + exitCode
                                + " before sending execution_complete";
                        agentContext.listener().error("[pypelines] " + errMsg);
                        pendingResult = interrupted ? Result.ABORTED : Result.FAILURE;
                        pendingFailure = new IOException(errMsg);
                    }
                } finally {
                    dispatcher.stopAll(new InterruptedException("Python worker session ended"));
                    this.activeRpcSession = null;
                    this.activeStepDispatcher = null;
                }
            });
            Result finalResult =
                    pendingResult != null ? pendingResult : (interrupted ? Result.ABORTED : Result.SUCCESS);
            completeExecution(finalResult, pendingFailure);
        } catch (InterruptedException | CancellationException e) {
            Thread.currentThread().interrupt();
            finishSafely(Result.ABORTED, e);
        } catch (Throwable t) {
            if (listener != null) {
                listener.error("[pypelines] Pipeline execution failed: " + t.getMessage());
            }
            LOGGER.log(Level.WARNING, "PythonFlowExecution failed", t);
            finishSafely(interrupted ? Result.ABORTED : Result.FAILURE, t);
        } finally {
            this.activeAgentSession = null;
        }
    }

    private void handleRpcMessage(
            RpcMessage message, AgentContext agentContext, StepDispatcher dispatcher, RpcSession session)
            throws IOException {
        if (message instanceof RpcMessage.Hello hello) {
            String rootId;
            synchronized (this) {
                rootId = startNodeId != null ? startNodeId : "2";
            }
            session.send(new RpcMessage.HelloAck(hello.id(), rootId, CAPABILITIES));
        } else if (message instanceof RpcMessage.StageStart stageStart) {
            FlowNode parent = resolveParentNode(stageStart.parentNodeId(), stageStart.branchId());
            StepDescriptor stageDescriptor = findStepDescriptor("stage");
            BlockStartNode stageNode = GraphNodeFactory.createBlockStartNode(this, "Stage", stageDescriptor, parent);
            stageNode.addAction(new BodyInvocationAction());
            stageNode.addAction(new LabelAction(stageStart.name()));
            stageNode.addAction(new TimingAction());
            synchronized (this) {
                activeBlocks.put(stageNode.getId(), stageNode);
            }
            recordAndNotifyHead(stageNode, parent.getId(), stageStart.branchId());
            session.send(new RpcMessage.StageStarted(stageStart.id(), stageNode.getId()));
        } else if (message instanceof RpcMessage.StageEnd stageEnd) {
            BlockStartNode startNode;
            FlowNode latestParent;
            synchronized (this) {
                startNode = activeBlocks.remove(stageEnd.nodeId());
                latestParent = branchHeads.getOrDefault(stageEnd.branchId(), startNode);
            }
            if (startNode == null) {
                throw new IOException("Unknown stage_end node_id: " + stageEnd.nodeId());
            }
            FlowNode parent = latestParent != null ? latestParent : startNode;
            PythonBlockEndNode endNode = new PythonBlockEndNode(this, allocateNodeId(), startNode, "Stage", parent);
            endNode.addAction(new TimingAction());
            if (stageEnd.error() != null) {
                endNode.addAction(new ErrorAction(toException(stageEnd.error())));
            }
            recordAndNotifyHead(endNode, parent.getId(), stageEnd.branchId());
            session.send(new RpcMessage.StageEnded(stageEnd.id(), endNode.getId()));
        } else if (message instanceof RpcMessage.StepInvoke stepInvoke) {
            FlowNode parent = resolveParentNode(stepInvoke.parentNodeId(), stepInvoke.branchId());
            dispatcher.invoke(stepInvoke, this, agentContext, parent, session);
        } else if (message instanceof RpcMessage.ParallelStart parallelStart) {
            FlowNode parent = resolveParentNode(parallelStart.parentNodeId(), parallelStart.branchId());
            StepDescriptor parallelDescriptor = findStepDescriptor("parallel");
            BlockStartNode pNode = GraphNodeFactory.createBlockStartNode(this, "Parallel", parallelDescriptor, parent);
            pNode.addAction(new TimingAction());
            synchronized (this) {
                activeBlocks.put(pNode.getId(), pNode);
                parallelBranchEnds.put(pNode.getId(), new ArrayList<>());
            }
            recordAndNotifyHead(pNode, parent.getId(), parallelStart.branchId());
            session.send(new RpcMessage.ParallelStarted(parallelStart.id(), pNode.getId()));
        } else if (message instanceof RpcMessage.BranchStart branchStart) {
            FlowNode parent = resolveParentNode(branchStart.parentNodeId(), branchStart.branchId());
            StepDescriptor parallelDescriptor = findStepDescriptor("parallel");
            BlockStartNode bNode = GraphNodeFactory.createBlockStartNode(
                    this, "Branch: " + branchStart.name(), parallelDescriptor, parent);
            bNode.addAction(new BodyInvocationAction());
            bNode.addAction(new PythonBranchLabelAction(branchStart.name()));
            bNode.addAction(new TimingAction());
            synchronized (this) {
                activeBlocks.put(bNode.getId(), bNode);
            }
            recordAndNotifyHead(bNode, parent.getId(), branchStart.branchId());
            session.send(new RpcMessage.BranchStarted(branchStart.id(), bNode.getId()));
        } else if (message instanceof RpcMessage.BranchEnd branchEnd) {
            BlockStartNode startNode;
            FlowNode latestParent;
            synchronized (this) {
                startNode = activeBlocks.remove(branchEnd.nodeId());
                latestParent = branchHeads.remove(branchEnd.branchId());
            }
            if (startNode == null) {
                throw new IOException("Unknown branch_end node_id: " + branchEnd.nodeId());
            }
            FlowNode parent = latestParent != null ? latestParent : startNode;
            PythonBlockEndNode endNode = new PythonBlockEndNode(this, allocateNodeId(), startNode, "Branch", parent);
            endNode.addAction(new TimingAction());
            if (branchEnd.error() != null) {
                endNode.addAction(new ErrorAction(toException(branchEnd.error())));
            }
            recordAndNotifyHead(endNode, parent.getId(), null);
            List<FlowNode> startParents = startNode.getParents();
            if (!startParents.isEmpty()) {
                String parallelNodeId = startParents.get(0).getId();
                synchronized (this) {
                    List<FlowNode> branchEnds = parallelBranchEnds.get(parallelNodeId);
                    if (branchEnds != null) {
                        branchEnds.add(endNode);
                    }
                }
            }
            session.send(new RpcMessage.BranchEnded(branchEnd.id(), endNode.getId()));
        } else if (message instanceof RpcMessage.ParallelEnd parallelEnd) {
            BlockStartNode startNode;
            List<FlowNode> branchEnds;
            synchronized (this) {
                startNode = activeBlocks.remove(parallelEnd.nodeId());
                branchEnds = parallelBranchEnds.remove(parallelEnd.nodeId());
            }
            if (startNode == null) {
                throw new IOException("Unknown parallel_end node_id: " + parallelEnd.nodeId());
            }
            List<FlowNode> parents = (branchEnds != null && !branchEnds.isEmpty()) ? branchEnds : List.of(startNode);
            PythonBlockEndNode endNode = new PythonBlockEndNode(this, allocateNodeId(), startNode, "Parallel", parents);
            endNode.addAction(new TimingAction());
            if (parallelEnd.error() != null) {
                endNode.addAction(new ErrorAction(toException(parallelEnd.error())));
            }
            List<String> replacedIds = parents.stream().map(FlowNode::getId).toList();
            recordAndNotifyMultiParentHead(endNode, replacedIds, parallelEnd.branchId());
            session.send(new RpcMessage.ParallelEnded(parallelEnd.id(), endNode.getId()));
        } else if (message instanceof RpcMessage.ExecutionComplete complete) {
            executionCompleteReceived = true;
            ErrorInfo error = complete.error();
            if (error != null && error.traceback() != null && !error.traceback().isEmpty()) {
                agentContext.listener().getLogger().println(error.traceback());
            }
            Result result = switch (complete.status()) {
                case "success" -> Result.SUCCESS;
                case "aborted" -> Result.ABORTED;
                default -> Result.FAILURE;
            };
            Throwable failure = error != null ? toException(error) : null;
            pendingResult = result;
            pendingFailure = failure;
            if (result != Result.SUCCESS) {
                dispatcher.stopAll(
                        failure != null
                                ? failure
                                : new InterruptedException("Pipeline ended with status: " + complete.status()));
            }
        } else {
            throw new IOException("Unsupported client RPC message: " + message.type());
        }
    }

    private FlowNode resolveParentNode(String parentNodeId, String branchId) throws IOException {
        synchronized (this) {
            FlowNode branchHead = branchHeads.get(branchId);
            if (branchHead != null && branchHead.getId().equals(parentNodeId)) {
                return branchHead;
            }
        }
        FlowNode node = getNode(parentNodeId);
        if (node != null) {
            return node;
        }
        synchronized (this) {
            FlowNode fallback = branchHeads.get(branchId);
            if (fallback != null) {
                return fallback;
            }
        }
        throw new IOException("Unknown parent_node_id: " + parentNodeId);
    }

    @Nullable
    private static StepDescriptor findStepDescriptor(String functionName) {
        for (StepDescriptor d : StepDescriptor.all()) {
            if (functionName.equals(d.getFunctionName())) {
                return d;
            }
        }
        return null;
    }

    private static Throwable toException(ErrorInfo error) {
        return new RuntimeException(error.type() + ": " + error.message());
    }

    private void finishSafely(Result result, @Nullable Throwable failure) {
        try {
            completeExecution(result, failure);
        } catch (IOException e) {
            LOGGER.log(Level.SEVERE, "Failed to finalize PythonFlowExecution", e);
        }
    }

    @Override
    public void onLoad(FlowExecutionOwner owner) throws IOException {
        boolean needsCleanFailure;
        synchronized (this) {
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
            needsCleanFailure = !done;
        }
        if (needsCleanFailure) {
            // v1 (Mode 1 — Clean Failure): the live NDJSON RPC pipe to CPython was lost on restart.
            // Finalize asynchronously so WorkflowRun attaches its GraphListener first.
            Computer.threadPoolForRemoting.submit(() -> {
                String msg = "Jenkins controller restarted while Python pipeline was running; "
                        + "RPC channel was lost (v1 clean-failure mode).";
                try {
                    owner.getListener().error("[pypelines] " + msg);
                } catch (IOException e) {
                    LOGGER.log(Level.WARNING, "Could not write restart message to build log", e);
                }
                finishSafely(Result.FAILURE, new IOException(msg));
            });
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
        StepDispatcher dispatcher = this.activeStepDispatcher;
        if (dispatcher == null) {
            return Futures.immediateFuture(Collections.emptyList());
        }
        return Futures.immediateFuture(dispatcher.getActiveExecutions());
    }

    @Override
    public void interrupt(Result r, CauseOfInterruption... causes) throws IOException, InterruptedException {
        if (isComplete()) {
            return;
        }
        interrupted = true;
        StringBuilder reason = new StringBuilder("Build interrupted");
        if (causes != null && causes.length > 0) {
            reason.append(": ").append(causes[0].getShortDescription());
        }
        String reasonText = reason.toString();
        InterruptedException cause = new InterruptedException(reasonText);

        AgentSession agentSession = this.activeAgentSession;
        if (agentSession != null) {
            agentSession.cancelQueued();
        }
        StepDispatcher dispatcher = this.activeStepDispatcher;
        if (dispatcher != null) {
            dispatcher.stopAll(cause);
        }
        RpcSession rpcSession = this.activeRpcSession;
        if (rpcSession != null) {
            Computer.threadPoolForRemoting.submit(() -> {
                rpcSession.cancelAndTerminate(reasonText, CANCEL_GRACE_MILLIS);
                finishSafely(r, cause);
            });
        } else {
            completeExecution(r, cause);
        }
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
        if (user != null) {
            User u = User.getById(user, false);
            if (u == null) {
                return Jenkins.ANONYMOUS2;
            }
            try {
                return u.impersonate2();
            } catch (UsernameNotFoundException e) {
                LOGGER.log(Level.WARNING, "Recorded build user '" + user + "' not found; using ANONYMOUS", e);
                return Jenkins.ANONYMOUS2;
            }
        }
        FlowExecutionOwner execOwner = getOwner();
        if (execOwner != null) {
            try {
                Queue.Executable executable = execOwner.getExecutable();
                if (executable instanceof Run<?, ?> r && r.getParent() instanceof Queue.Task task) {
                    return Tasks.getAuthenticationOf2(task);
                }
            } catch (IOException e) {
                LOGGER.log(Level.FINE, "Could not resolve owner executable for authentication", e);
            }
        }
        return ACL.SYSTEM2;
    }

    /** Persist a newly created head node, update branch pointer, and notify GraphListeners. */
    public void recordAndNotifyHead(FlowNode node, @Nullable String replacedHeadId, @Nullable String branchId)
            throws IOException {
        recordNewHead(node, replacedHeadId, branchId);
        fireGraphListeners(node);
    }

    /** Persist a join node (e.g. ParallelEnd) replacing multiple branch heads simultaneously. */
    protected void recordAndNotifyMultiParentHead(FlowNode node, List<String> replacedHeadIds, String branchId)
            throws IOException {
        synchronized (this) {
            initTransientState();
            FlowNodeStorage nodeStorage = getStorage();
            nodeStorage.storeNode(node);
            for (String oldId : replacedHeadIds) {
                currentHeads.remove(oldId);
                headIds.remove(oldId);
            }
            currentHeads.put(node.getId(), node);
            if (!headIds.contains(node.getId())) {
                headIds.add(node.getId());
            }
            branchHeads.put(branchId, node);
        }
        fireGraphListeners(node);
    }

    /** Persist a newly created head node, optionally replacing a previous head. */
    protected synchronized void recordNewHead(FlowNode node, @Nullable String replacedHeadId, @Nullable String branchId)
            throws IOException {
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
        if (branchId != null) {
            branchHeads.put(branchId, node);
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
        List<GraphListener> allListeners = new ArrayList<>(listeners);
        for (GraphListener ext : ExtensionList.lookup(GraphListener.class)) {
            allListeners.add(ext);
        }
        for (GraphListener listener : allListeners) {
            if (listener instanceof GraphListener.Synchronous) {
                notifyListenerSafely(listener, node);
            }
        }
        for (GraphListener listener : allListeners) {
            if (!(listener instanceof GraphListener.Synchronous)) {
                notifyListenerSafely(listener, node);
            }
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
