package io.jenkins.plugins.pypelines.graph;

import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.PluginWrapper;
import io.jenkins.plugins.pypelines.PythonFlowExecution;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.graph.AtomNode;
import org.jenkinsci.plugins.workflow.graph.BlockStartNode;
import org.jenkinsci.plugins.workflow.graph.FlowNode;
import org.jenkinsci.plugins.workflow.steps.StepDescriptor;

/**
 * Factory for creating pipeline {@link FlowNode}s without requiring {@code workflow-cps} at
 * runtime.
 *
 * <p>When {@code workflow-cps} is installed and active (for example alongside {@code
 * pipeline-graph-view} or Stage View), nodes subclass {@code StepStartNode} / {@code StepAtomNode}
 * so those UI plugins render stages, parallel branches, and steps natively without running Groovy
 * CPS. On minimal Groovy-free controllers where {@code workflow-cps} is absent, this factory falls
 * back transparently to pure {@code workflow-api} {@link BlockStartNode} and {@link AtomNode}
 * subclasses.
 */
public final class GraphNodeFactory {

    @Nullable
    private static volatile Boolean cpsOverrideForTesting;

    private GraphNodeFactory() {}

    public static BlockStartNode createBlockStartNode(
            PythonFlowExecution exec, String typeDisplayName, @Nullable StepDescriptor descriptor, FlowNode parent) {
        if (isCpsAvailable()) {
            return CpsGraphBridge.createBlockStartNode(exec, descriptor, parent);
        }
        return new PureBlockStartNode(exec, exec.allocateNodeId(), typeDisplayName, descriptor, parent);
    }

    public static AtomNode createStepAtomNode(
            FlowExecution exec, String id, String stepName, @Nullable StepDescriptor descriptor, FlowNode parent) {
        if (isCpsAvailable()) {
            return CpsGraphBridge.createStepAtomNode(exec, id, stepName, descriptor, parent);
        }
        return new PureStepAtomNode(exec, id, stepName, descriptor, parent);
    }

    public static boolean isCpsAvailable() {
        Boolean override = cpsOverrideForTesting;
        if (override != null) {
            return override;
        }
        Jenkins jenkins = Jenkins.getInstanceOrNull();
        if (jenkins != null) {
            PluginWrapper plugin = jenkins.getPluginManager().getPlugin("workflow-cps");
            if (plugin == null || !plugin.isActive()) {
                return false;
            }
        }
        try {
            Class.forName(
                    "org.jenkinsci.plugins.workflow.cps.nodes.StepStartNode",
                    false,
                    GraphNodeFactory.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    static void setCpsOverrideForTesting(@Nullable Boolean override) {
        cpsOverrideForTesting = override;
    }
}
