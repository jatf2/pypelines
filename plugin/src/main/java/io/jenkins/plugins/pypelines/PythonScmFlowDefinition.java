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
        this.scriptPath = trimmed != null ? trimmed : DEFAULT_SCRIPT_PATH;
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
        try (SCMFileSystem fs = SCMFileSystem.of(item, scm)) {
            if (fs == null) {
                return null;
            }
            SCMFile file = fs.child(scriptPath);
            if (!file.exists()) {
                throw new IOException("Pipeline script '" + scriptPath + "' not found in SCM " + scm.getKey());
            }
            listener.getLogger().println("[pypelines] Obtained " + scriptPath + " via lightweight SCM checkout");
            return file.contentAsString();
        } catch (IOException | InterruptedException e) {
            if (e.getMessage() != null && e.getMessage().contains("not found in SCM")) {
                throw e;
            }
            listener.getLogger()
                    .println("[pypelines] Lightweight SCM checkout unavailable ("
                            + e.getMessage()
                            + "); falling back to agent checkout");
            return null;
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
