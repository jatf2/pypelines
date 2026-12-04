package io.jenkins.plugins.pypelines.rpc;

import edu.umd.cs.findbugs.annotations.Nullable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Sealed hierarchy of all v1 RPC messages exchanged between Jenkins and CPython. */
public sealed interface RpcMessage {

    int PROTOCOL_VERSION = 1;

    default int version() {
        return PROTOCOL_VERSION;
    }

    String id();

    String type();

    // --- Python -> Jenkins ---

    record Hello(String id, String sdkVersion, String pythonVersion) implements RpcMessage {
        @Override
        public String type() {
            return "hello";
        }
    }

    record StageStart(String id, String name, String parentNodeId, String branchId) implements RpcMessage {
        @Override
        public String type() {
            return "stage_start";
        }
    }

    record StageEnd(
            String id,
            String nodeId,
            String branchId,
            String status,
            @Nullable ErrorInfo error) implements RpcMessage {
        @Override
        public String type() {
            return "stage_end";
        }
    }

    record StepInvoke(String id, String step, Map<String, Object> arguments, String parentNodeId, String branchId)
            implements RpcMessage {
        public StepInvoke {
            Objects.requireNonNull(arguments, "arguments");
            arguments = Collections.unmodifiableMap(new LinkedHashMap<>(arguments));
        }

        @Override
        public String type() {
            return "step_invoke";
        }
    }

    record ParallelStart(String id, String parentNodeId, String branchId, List<String> branches, boolean failFast)
            implements RpcMessage {
        public ParallelStart {
            branches = List.copyOf(branches);
        }

        @Override
        public String type() {
            return "parallel_start";
        }
    }

    record BranchStart(String id, String name, String parentNodeId, String branchId) implements RpcMessage {
        @Override
        public String type() {
            return "branch_start";
        }
    }

    record BranchEnd(
            String id,
            String nodeId,
            String branchId,
            String status,
            @Nullable ErrorInfo error) implements RpcMessage {
        @Override
        public String type() {
            return "branch_end";
        }
    }

    record ParallelEnd(
            String id,
            String nodeId,
            String branchId,
            String status,
            @Nullable ErrorInfo error) implements RpcMessage {
        @Override
        public String type() {
            return "parallel_end";
        }
    }

    record ExecutionComplete(
            String id, String status, @Nullable ErrorInfo error) implements RpcMessage {
        @Override
        public String type() {
            return "execution_complete";
        }
    }

    // --- Jenkins -> Python ---

    record HelloAck(String id, String rootNodeId, List<String> capabilities) implements RpcMessage {
        public HelloAck {
            capabilities = List.copyOf(capabilities);
        }

        @Override
        public String type() {
            return "hello_ack";
        }
    }

    record StageStarted(String id, String nodeId) implements RpcMessage {
        @Override
        public String type() {
            return "stage_started";
        }
    }

    record StageEnded(String id, String nodeId) implements RpcMessage {
        @Override
        public String type() {
            return "stage_ended";
        }
    }

    record StepResult(
            String id,
            String nodeId,
            String status,
            @Nullable Object value,
            @Nullable ErrorInfo error) implements RpcMessage {
        @Override
        public String type() {
            return "step_result";
        }
    }

    record ParallelStarted(String id, String nodeId) implements RpcMessage {
        @Override
        public String type() {
            return "parallel_started";
        }
    }

    record BranchStarted(String id, String nodeId) implements RpcMessage {
        @Override
        public String type() {
            return "branch_started";
        }
    }

    record BranchEnded(String id, String nodeId) implements RpcMessage {
        @Override
        public String type() {
            return "branch_ended";
        }
    }

    record ParallelEnded(String id, String nodeId) implements RpcMessage {
        @Override
        public String type() {
            return "parallel_ended";
        }
    }

    record Cancel(String id, String reason) implements RpcMessage {
        @Override
        public String type() {
            return "cancel";
        }
    }
}
