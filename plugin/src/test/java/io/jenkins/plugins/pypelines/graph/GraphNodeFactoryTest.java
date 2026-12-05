package io.jenkins.plugins.pypelines.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.Queue;
import io.jenkins.plugins.pypelines.PythonFlowExecution;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jenkinsci.plugins.workflow.flow.FlowExecution;
import org.jenkinsci.plugins.workflow.flow.FlowExecutionOwner;
import org.jenkinsci.plugins.workflow.flow.GraphListener;
import org.jenkinsci.plugins.workflow.graph.AtomNode;
import org.jenkinsci.plugins.workflow.graph.BlockStartNode;
import org.jenkinsci.plugins.workflow.graph.FlowStartNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GraphNodeFactoryTest {

    @Test
    void pureWorkflowApiFallbackCreatesNodesWithoutCps(@TempDir Path tempDir) {
        FlowExecutionOwner owner = new StubOwner(tempDir.toFile());
        PythonFlowExecution exec = new PythonFlowExecution(owner, "pass", "linux");
        FlowStartNode root = new FlowStartNode(exec, exec.allocateNodeId());

        GraphNodeFactory.setCpsOverrideForTesting(false);
        try {
            BlockStartNode block = GraphNodeFactory.createBlockStartNode(exec, "Stage", null, root);
            AtomNode atom = GraphNodeFactory.createStepAtomNode(exec, exec.allocateNodeId(), "echo", null, block);

            assertInstanceOf(PureBlockStartNode.class, block);
            assertInstanceOf(PureStepAtomNode.class, atom);
            assertSame(exec, block.getExecution());
            assertSame(exec, atom.getExecution());
            assertEquals("Stage", block.getDisplayName());
            assertEquals("echo", atom.getDisplayName());
        } finally {
            GraphNodeFactory.setCpsOverrideForTesting(null);
        }
    }

    @Test
    void sharedCpsExecutionBridgeIsReusedAndSymmetric(@TempDir Path tempDir) {
        FlowExecutionOwner owner = new StubOwner(tempDir.toFile());
        PythonFlowExecution exec = new PythonFlowExecution(owner, "pass", "linux");
        FlowStartNode root = new FlowStartNode(exec, exec.allocateNodeId());

        GraphNodeFactory.setCpsOverrideForTesting(true);
        try {
            CpsExecutionBridge bridge1 = CpsExecutionBridge.prepare(exec, "10");
            assertEquals("10", bridge1.iotaStr());
            CpsExecutionBridge bridge2 = CpsExecutionBridge.prepare(exec, "11");
            assertEquals("11", bridge2.iotaStr());

            assertSame(bridge1, bridge2, "A single CpsExecutionBridge must be reused per PythonFlowExecution");
            assertTrue(exec.equals(bridge1) && bridge1.equals(exec), "equals() must be symmetric");
            assertEquals(exec.hashCode(), bridge1.hashCode(), "hashCode() must match across equal instances");

            BlockStartNode block = GraphNodeFactory.createBlockStartNode(exec, "Stage", null, root);
            assertInstanceOf(PythonBlockStartNode.class, block);
            assertSame(exec, block.getExecution());
        } finally {
            GraphNodeFactory.setCpsOverrideForTesting(null);
        }
    }

    @Test
    void synchronousGraphListenersRunBeforeAsyncListeners(@TempDir Path tempDir) throws Exception {
        FlowExecutionOwner owner = new StubOwner(tempDir.toFile());
        PythonFlowExecution exec = new PythonFlowExecution(owner, "pass", "linux");
        List<String> order = new ArrayList<>();

        GraphListener asyncFirstRegistered = node -> order.add("async");
        GraphListener.Synchronous syncRegisteredSecond = node -> order.add("sync");
        exec.addListener(asyncFirstRegistered);
        exec.addListener(syncRegisteredSecond);

        FlowStartNode start = new FlowStartNode(exec, exec.allocateNodeId());
        exec.recordAndNotifyHead(start, null, "main");
        assertEquals(List.of("sync", "async"), order);
    }

    private static final class StubOwner extends FlowExecutionOwner {
        private static final long serialVersionUID = 1L;
        private final File rootDir;

        StubOwner(File rootDir) {
            this.rootDir = rootDir;
        }

        @Override
        public FlowExecution get() {
            throw new UnsupportedOperationException();
        }

        @Override
        public File getRootDir() {
            return rootDir;
        }

        @Override
        public Queue.Executable getExecutable() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getUrl() {
            return "job/test/1/";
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
