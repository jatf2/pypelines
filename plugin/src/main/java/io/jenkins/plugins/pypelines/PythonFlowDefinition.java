package io.jenkins.plugins.pypelines;

import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.Extension;
import hudson.Util;
import hudson.model.Action;
import hudson.model.TaskListener;
import java.io.IOException;
import java.util.List;
import org.jenkinsci.plugins.workflow.flow.FlowDefinition;
import org.jenkinsci.plugins.workflow.flow.FlowDefinitionDescriptor;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.flow.FlowExecutionOwner;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.DataBoundSetter;

/** Inline Python 3 pipeline definition for {@code WorkflowJob}. */
public class PythonFlowDefinition extends FlowDefinition {

    private final String script;

    @Nullable
    private String agentLabel;

    @DataBoundConstructor
    public PythonFlowDefinition(String script) {
        this.script = script != null ? script : "";
    }

    public String getScript() {
        return script;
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
    public FlowExecution create(FlowExecutionOwner owner, TaskListener listener, List<? extends Action> actions)
            throws IOException {
        return new PythonFlowExecution(owner, script, agentLabel);
    }

    @Extension
    public static class DescriptorImpl extends FlowDefinitionDescriptor {

        @NonNull
        @Override
        public String getDisplayName() {
            return "Python Pipeline script";
        }
    }
}
