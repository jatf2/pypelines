package io.jenkins.plugins.pypelines.runtime;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.EnvVars;
import hudson.FilePath;
import hudson.Launcher;
import hudson.model.Computer;
import hudson.model.Executor;
import hudson.model.Label;
import hudson.model.Node;
import hudson.model.Queue;
import hudson.model.ResourceList;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.model.TopLevelItem;
import hudson.model.queue.CauseOfBlockage;
import hudson.model.queue.QueueTaskFuture;
import hudson.model.queue.SubTask;
import hudson.scm.SCM;
import hudson.scm.SCMRevisionState;
import hudson.security.ACL;
import hudson.slaves.WorkspaceList;
import io.jenkins.plugins.pypelines.PythonScmFlowDefinition;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import org.springframework.security.core.Authentication;

/**
 * Acquires an isolated non-controller Jenkins agent via Jenkins' {@link Queue} and leases a
 * dedicated workspace via {@link WorkspaceList}.
 */
public final class AgentSession {

    private static final Logger LOGGER = Logger.getLogger(AgentSession.class.getName());
    private static final String SDK_RESOURCE = "/io/jenkins/plugins/pypelines/runtime/pypelines-sdk.zip";
    private static final String NON_CONTROLLER_LABEL = "!built-in";

    @FunctionalInterface
    public interface SessionBody {
        void run(AgentContext context, FilePath stagedSdkDir, FilePath stagedScript) throws Exception;
    }

    private final Run<?, ?> run;
    private final TaskListener listener;

    @Nullable
    private final String agentLabel;

    @Nullable
    private final String script;

    @Nullable
    private final SCM scm;

    @Nullable
    private final String scriptPath;

    private final Authentication authentication;

    @Nullable
    private volatile Queue.Item queuedItem;

    public AgentSession(
            Run<?, ?> run,
            TaskListener listener,
            @Nullable String agentLabel,
            @Nullable String script,
            @Nullable SCM scm,
            @Nullable String scriptPath,
            Authentication authentication) {
        this.run = run;
        this.listener = listener;
        this.agentLabel = agentLabel;
        this.script = script;
        this.scm = scm;
        this.scriptPath = scriptPath;
        this.authentication = authentication;
    }

    /** Build an agent label expression guaranteed to exclude the Jenkins controller node. */
    public static String buildSafeAgentLabelExpression(@Nullable String agentLabel) {
        if (agentLabel == null || agentLabel.isBlank()) {
            return NON_CONTROLLER_LABEL;
        }
        return "(" + agentLabel.trim() + ") && " + NON_CONTROLLER_LABEL;
    }

    /** Schedule on Jenkins' Queue, lease workspace, stage SDK + script, and run body. */
    public void execute(SessionBody body) throws Exception {
        String labelExpr = buildSafeAgentLabelExpression(agentLabel);
        Label label = Label.parseExpression(labelExpr);
        listener.getLogger().println("[pypelines] Waiting for an available agent matching label '" + labelExpr + "'");

        CompletableFuture<Void> completion = new CompletableFuture<>();
        AgentPlaceholderTask task = new AgentPlaceholderTask(
                run,
                label,
                authentication,
                () -> {
                    Executor executor = Executor.currentExecutor();
                    if (executor == null) {
                        throw new IOException("No current Jenkins executor available");
                    }
                    Computer computer = executor.getOwner();
                    Node node = computer.getNode();
                    if (node == null) {
                        throw new IOException("Assigned computer has no backing Node");
                    }
                    if (node instanceof Jenkins) {
                        throw new IOException("Refusing to execute CPython on the Jenkins controller (BuiltInNode). "
                                + "Configure a Linux/POSIX agent label.");
                    }
                    FilePath baseWs = resolveBaseWorkspace(node, run);
                    if (baseWs == null) {
                        throw new IOException("Could not resolve workspace on agent " + node.getNodeName());
                    }
                    try (WorkspaceList.Lease lease = computer.getWorkspaceList().allocate(baseWs)) {
                        FilePath workspace = lease.path;
                        workspace.mkdirs();
                        Launcher launcher = node.createLauncher(listener);
                        EnvVars env = new EnvVars();
                        EnvVars computerEnv = computer.getEnvironment();
                        if (computerEnv != null) {
                            env.putAll(computerEnv);
                        }
                        env.putAll(run.getEnvironment(listener));

                        FilePath tempBase = WorkspaceList.tempDir(workspace);
                        if (tempBase == null) {
                            tempBase = workspace.withSuffix("@tmp");
                        }
                        FilePath runtimeDir = tempBase.child(
                                "pypelines-" + UUID.randomUUID().toString().substring(0, 8));
                        FilePath sdkDir = runtimeDir.child("sdk");
                        FilePath scriptFile = runtimeDir.child("Jenkinsfile.py");
                        try {
                            sdkDir.mkdirs();
                            stageBundledSdk(sdkDir);
                            if (script != null) {
                                scriptFile.write(script, "UTF-8");
                            } else if (scm != null && scriptPath != null) {
                                String safeScriptPath = PythonScmFlowDefinition.validateRelativeScriptPath(scriptPath);
                                scm.checkout(run, launcher, workspace, listener, null, SCMRevisionState.NONE);
                                FilePath checkedOutScript = workspace.child(safeScriptPath);
                                String wsPrefix = workspace.getRemote().endsWith("/")
                                        ? workspace.getRemote()
                                        : workspace.getRemote() + "/";
                                if (!checkedOutScript.getRemote().startsWith(wsPrefix)) {
                                    throw new SecurityException(
                                            "Resolved scriptPath escaped workspace: " + safeScriptPath);
                                }
                                if (!checkedOutScript.exists()) {
                                    throw new IOException(
                                            "Pipeline script '" + safeScriptPath + "' not found after SCM checkout");
                                }
                                scriptFile = checkedOutScript;
                            } else {
                                throw new IOException("Neither inline script nor SCM was configured");
                            }

                            AgentContext context =
                                    new AgentContext(run, listener, node, computer, workspace, launcher, env);
                            listener.getLogger()
                                    .println("[pypelines] Running Python worker on agent '"
                                            + node.getNodeName()
                                            + "' in "
                                            + workspace.getRemote());
                            body.run(context, sdkDir, scriptFile);
                        } finally {
                            try {
                                runtimeDir.deleteRecursive();
                            } catch (IOException | InterruptedException e) {
                                LOGGER.log(Level.FINE, "Failed to clean staged runtime directory", e);
                            }
                        }
                    }
                },
                completion);

        Queue.WaitingItem waitingItem =
                Jenkins.get().getQueue().schedule2(task, 0).getCreateItem();
        if (waitingItem == null) {
            throw new IOException("Failed to schedule agent allocation task on Jenkins queue");
        }
        this.queuedItem = waitingItem;

        try {
            QueueTaskFuture<Queue.Executable> future = waitingItem.getFuture();
            future.get();
            completion.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) {
                throw ex;
            }
            throw new IOException("Agent execution failed", cause);
        }
    }

    public void cancelQueued() {
        Queue.Item item = this.queuedItem;
        if (item != null) {
            Jenkins.get().getQueue().cancel(item);
        }
    }

    @CheckForNull
    private static FilePath resolveBaseWorkspace(Node node, Run<?, ?> run) {
        if (run.getParent() instanceof TopLevelItem item) {
            return node.getWorkspaceFor(item);
        }
        FilePath root = node.getRootPath();
        return root != null ? root.child("workspace").child(run.getParent().getName()) : null;
    }

    private static void stageBundledSdk(FilePath sdkDir) throws IOException, InterruptedException {
        try (InputStream zipStream = AgentSession.class.getResourceAsStream(SDK_RESOURCE)) {
            if (zipStream == null) {
                throw new IOException("Bundled Python SDK resource not found: " + SDK_RESOURCE);
            }
            sdkDir.unzipFrom(zipStream);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static final class AgentPlaceholderTask implements Queue.Task {

        private final Run<?, ?> run;
        private final Label assignedLabel;
        private final Authentication authentication;
        private final ThrowingRunnable work;
        private final CompletableFuture<Void> completion;

        AgentPlaceholderTask(
                Run<?, ?> run,
                Label assignedLabel,
                Authentication authentication,
                ThrowingRunnable work,
                CompletableFuture<Void> completion) {
            this.run = run;
            this.assignedLabel = assignedLabel;
            this.authentication = authentication != null ? authentication : ACL.SYSTEM2;
            this.work = work;
            this.completion = completion;
        }

        @Override
        public Label getAssignedLabel() {
            return assignedLabel;
        }

        @Override
        public Node getLastBuiltOn() {
            return null;
        }

        @Override
        public boolean isBuildBlocked() {
            return false;
        }

        @Override
        @Deprecated
        public String getWhyBlocked() {
            return null;
        }

        @Override
        public CauseOfBlockage getCauseOfBlockage() {
            return null;
        }

        @Override
        public String getName() {
            return "pypelines: " + run.getFullDisplayName();
        }

        @Override
        public String getFullDisplayName() {
            return getName();
        }

        @Override
        public String getDisplayName() {
            return getName();
        }

        @Override
        public void checkAbortPermission() {
            run.getParent().checkPermission(hudson.model.Item.CANCEL);
        }

        @Override
        public boolean hasAbortPermission() {
            return run.getParent().hasPermission(hudson.model.Item.CANCEL);
        }

        @Override
        public String getUrl() {
            return run.getUrl();
        }

        @Override
        public boolean isConcurrentBuild() {
            return true;
        }

        @Override
        public Collection<? extends SubTask> getSubTasks() {
            return Collections.singleton(this);
        }

        @Override
        public Object getSameNodeConstraint() {
            return null;
        }

        @Override
        public ResourceList getResourceList() {
            return ResourceList.EMPTY;
        }

        @Override
        public long getEstimatedDuration() {
            return -1;
        }

        @Override
        public Queue.Task getOwnerTask() {
            return this;
        }

        @NonNull
        @Override
        public Authentication getDefaultAuthentication2() {
            return authentication;
        }

        @Override
        public Queue.Executable createExecutable() {
            return new Queue.Executable() {
                @Override
                public SubTask getParent() {
                    return AgentPlaceholderTask.this;
                }

                @Override
                public void run() {
                    try {
                        work.run();
                        completion.complete(null);
                    } catch (Throwable t) {
                        completion.completeExceptionally(t);
                    }
                }

                @Override
                public long getEstimatedDuration() {
                    return -1;
                }
            };
        }
    }
}
