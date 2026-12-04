package io.jenkins.plugins.pypelines;

import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.Extension;
import hudson.Util;
import hudson.model.Action;
import hudson.model.Item;
import hudson.model.Queue;
import hudson.model.Run;
import hudson.model.TaskListener;
import hudson.scm.SCM;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import jenkins.scm.api.SCMFile;
import jenkins.scm.api.SCMFileSystem;
import org.jenkinsci.plugins.workflow.flow.FlowDefinition;
import org.jenkinsci.plugins.workflow.flow.FlowDefinitionDescriptor;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.flow.FlowExecutionOwner;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

/**
 * Loads a Python 3 pipeline ({@code Jenkinsfile.py}) from an SCM repository, preferring lightweight
 * checkout via {@link SCMFileSystem} and falling back to full agent workspace checkout.
 */
public class PythonScmFlowDefinition extends FlowDefinition {

    public static final String DEFAULT_SCRIPT_PATH = "Jenkinsfile.py";

    private final SCM scm;
    private final String scriptPath;

    @Nullable
    private String agentLabel;

    @DataBoundConstructor
    public PythonScmFlowDefinition(SCM scm, @Nullable String scriptPath) {
        this.scm = scm;
        String trimmed = Util.fixEmptyAndTrim(scriptPath);
        this.scriptPath = validateRelativeScriptPath(trimmed != null ? trimmed : DEFAULT_SCRIPT_PATH);
    }

    /** Validate that scriptPath is a safe relative path within the workspace (no traversal). */
    public static String validateRelativeScriptPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("Pipeline scriptPath must not be blank");
        }
        String normalized = rawPath.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.contains(":")) {
            throw new IllegalArgumentException("Pipeline scriptPath must be a relative path: " + rawPath);
        }
        for (String segment : normalized.split("/")) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException(
                        "Pipeline scriptPath must not contain '.', '..', or empty segments: " + rawPath);
            }
        }
        return normalized;
    }

    public SCM getScm() {
        return scm;
    }

    public String getScriptPath() {
        return scriptPath;
    }

    @Nullable
    public String getAgentLabel() {
        return agentLabel;
    }

    @DataBoundSetter
    public void setAgentLabel(@Nullable String agentLabel) {
        this.agentLabel = Util.fixEmptyAndTrim(agentLabel);
    }

    @Override
    public Collection<? extends SCM> getSCMs() {
        return Collections.singleton(scm);
    }

    @Override
    public FlowExecution create(FlowExecutionOwner owner, TaskListener listener, List<? extends Action> actions)
            throws IOException, InterruptedException {
        String lightweightScript = tryLightweightCheckout(owner, listener);
        if (lightweightScript != null) {
            return new PythonFlowExecution(owner, lightweightScript, agentLabel);
        }
        return new PythonFlowExecution(owner, scm, scriptPath, agentLabel);
    }

    @Nullable
    private String tryLightweightCheckout(FlowExecutionOwner owner, TaskListener listener)
            throws IOException, InterruptedException {
        Queue.Executable executable = owner.getExecutable();
        if (!(executable instanceof Run<?, ?> run)) {
            return null;
        }
        Item item = run.getParent();
        String safePath = validateRelativeScriptPath(scriptPath);

        SCMFileSystem fs;
        try {
            fs = SCMFileSystem.of(item, scm);
        } catch (InterruptedException e) {
            throw e;
        } catch (IOException e) {
            listener.getLogger()
                    .println("[pypelines] Lightweight SCM checkout unavailable ("
                            + e.getMessage()
                            + "); falling back to agent checkout");
            return null;
        }
        if (fs == null) {
            return null;
        }
        try (SCMFileSystem openedFs = fs) {
            SCMFile file = openedFs.child(safePath);
            if (!file.exists() || !file.isFile()) {
                throw new FileNotFoundException("Pipeline script '" + safePath + "' not found in SCM " + scm.getKey());
            }
            listener.getLogger().println("[pypelines] Obtained " + safePath + " via lightweight SCM checkout");
            return file.contentAsString();
        }
    }

    @Extension
    public static class DescriptorImpl extends FlowDefinitionDescriptor {

        @NonNull
        @Override
        public String getDisplayName() {
            return "Python Pipeline script from SCM";
        }
    }
}
