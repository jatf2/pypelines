package io.jenkins.plugins.pypelines.graph;

import org.jenkinsci.plugins.workflow.actions.LabelAction;
import org.jenkinsci.plugins.workflow.actions.ThreadNameAction;

/** Persistent branch label implementing {@link ThreadNameAction} for Pipeline Graph View. */
public final class PythonBranchLabelAction extends LabelAction implements ThreadNameAction {

    private final String threadName;

    public PythonBranchLabelAction(String branchName) {
        super("Branch: " + branchName);
        this.threadName = branchName;
    }

    @Override
    public String getThreadName() {
        return threadName;
    }
}
