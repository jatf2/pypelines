package io.jenkins.plugins.pypelines.rpc;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.Nullable;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Strict NDJSON encoder and decoder aligned with protocol/v1/schema.json. */
public final class ProtocolCodec {

    public static final int DEFAULT_MAX_FRAME_BYTES = 1_048_576;

    private static final Pattern UUID_PATTERN =
            Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Set<String> TERMINAL_STATUSES = Set.of("success", "failure", "aborted");
    private static final Set<String> STEP_STATUSES = Set.of("success", "error", "aborted");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final ObjectMapper mapper;
    private final int maxFrameBytes;

    public ProtocolCodec() {
        this(DEFAULT_MAX_FRAME_BYTES);
    }

    public ProtocolCodec(int maxFrameBytes) {
        this.mapper = new ObjectMapper();
        this.maxFrameBytes = maxFrameBytes;
    }

    public byte[] encode(RpcMessage message) throws ProtocolException {
        ObjectNode root = toObjectNode(message);
        String json;
        try {
            json = mapper.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new ProtocolException("Failed to serialize message '" + message.type() + "'", e);
        }
        byte[] frame = (json + "\n").getBytes(StandardCharsets.UTF_8);
        if (frame.length > maxFrameBytes) {
            throw new ProtocolException(
                    "Encoded frame size (" + frame.length + " bytes) exceeds limit (" + maxFrameBytes + " bytes)");
        }
        return frame;
    }

    public RpcMessage decode(byte[] rawFrame) throws ProtocolException {
        if (rawFrame.length > maxFrameBytes) {
            throw new ProtocolException(
                    "Incoming frame size (" + rawFrame.length + " bytes) exceeds limit (" + maxFrameBytes + " bytes)");
        }
        String text;
        try {
            text = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(rawFrame))
                    .toString()
                    .trim();
        } catch (CharacterCodingException e) {
            throw new ProtocolException("Invalid UTF-8 in protocol frame: " + e.getMessage(), e);
        }
        if (text.isEmpty()) {
            throw new ProtocolException("Empty protocol frame");
        }
        JsonNode node;
        try {
            node = mapper.readTree(text);
        } catch (JsonProcessingException e) {
            throw new ProtocolException("Invalid JSON in protocol frame: " + e.getMessage(), e);
        }
        if (!(node instanceof ObjectNode obj)) {
            throw new ProtocolException("Protocol frame must be a JSON object");
        }
        return parseObjectNode(obj);
    }

    public RpcMessage decode(String rawFrame) throws ProtocolException {
        return decode(rawFrame.getBytes(StandardCharsets.UTF_8));
    }

    private ObjectNode toObjectNode(RpcMessage msg) {
        ObjectNode node = mapper.createObjectNode();
        node.put("version", msg.version());
        node.put("id", msg.id());
        node.put("type", msg.type());

        if (msg instanceof RpcMessage.Hello m) {
            node.put("sdk_version", m.sdkVersion());
            node.put("python_version", m.pythonVersion());
        } else if (msg instanceof RpcMessage.HelloAck m) {
            node.put("root_node_id", m.rootNodeId());
            ArrayNode caps = node.putArray("capabilities");
            m.capabilities().forEach(caps::add);
        } else if (msg instanceof RpcMessage.StageStart m) {
            node.put("name", m.name());
            node.put("parent_node_id", m.parentNodeId());
            node.put("branch_id", m.branchId());
        } else if (msg instanceof RpcMessage.StageStarted m) {
            node.put("node_id", m.nodeId());
        } else if (msg instanceof RpcMessage.StageEnd m) {
            node.put("node_id", m.nodeId());
            node.put("branch_id", m.branchId());
            node.put("status", m.status());
            putError(node, m.error());
        } else if (msg instanceof RpcMessage.StageEnded m) {
            node.put("node_id", m.nodeId());
        } else if (msg instanceof RpcMessage.StepInvoke m) {
            node.put("step", m.step());
            node.set("arguments", mapper.valueToTree(m.arguments()));
            node.put("parent_node_id", m.parentNodeId());
            node.put("branch_id", m.branchId());
        } else if (msg instanceof RpcMessage.StepResult m) {
            node.put("node_id", m.nodeId());
            node.put("status", m.status());
            node.set("value", mapper.valueToTree(m.value()));
            putError(node, m.error());
        } else if (msg instanceof RpcMessage.ParallelStart m) {
            node.put("parent_node_id", m.parentNodeId());
            node.put("branch_id", m.branchId());
            ArrayNode branches = node.putArray("branches");
            m.branches().forEach(branches::add);
            node.put("fail_fast", m.failFast());
        } else if (msg instanceof RpcMessage.ParallelStarted m) {
            node.put("node_id", m.nodeId());
        } else if (msg instanceof RpcMessage.BranchStart m) {
            node.put("name", m.name());
            node.put("parent_node_id", m.parentNodeId());
            node.put("branch_id", m.branchId());
        } else if (msg instanceof RpcMessage.BranchStarted m) {
            node.put("node_id", m.nodeId());
        } else if (msg instanceof RpcMessage.BranchEnd m) {
            node.put("node_id", m.nodeId());
            node.put("branch_id", m.branchId());
            node.put("status", m.status());
            putError(node, m.error());
        } else if (msg instanceof RpcMessage.BranchEnded m) {
            node.put("node_id", m.nodeId());
        } else if (msg instanceof RpcMessage.ParallelEnd m) {
            node.put("node_id", m.nodeId());
            node.put("branch_id", m.branchId());
            node.put("status", m.status());
            putError(node, m.error());
        } else if (msg instanceof RpcMessage.ParallelEnded m) {
            node.put("node_id", m.nodeId());
        } else if (msg instanceof RpcMessage.ExecutionComplete m) {
            node.put("status", m.status());
            putError(node, m.error());
        } else if (msg instanceof RpcMessage.Cancel m) {
            node.put("reason", m.reason());
        }
        return node;
    }

    private void putError(ObjectNode parent, @Nullable ErrorInfo error) {
        if (error == null) {
            parent.putNull("error");
            return;
        }
        ObjectNode errNode = parent.putObject("error");
        errNode.put("type", error.type());
        errNode.put("message", error.message());
        if (error.traceback() == null) {
            errNode.putNull("traceback");
        } else {
            errNode.put("traceback", error.traceback());
        }
    }

    private RpcMessage parseObjectNode(ObjectNode obj) throws ProtocolException {
        JsonNode versionNode = obj.get("version");
        if (versionNode == null
                || !versionNode.isIntegralNumber()
                || versionNode.intValue() != RpcMessage.PROTOCOL_VERSION) {
            throw new ProtocolException("Unsupported protocol version: " + versionNode);
        }

        String id = requireNonEmptyString(obj, "id");
        if (!UUID_PATTERN.matcher(id).matches()) {
            throw new ProtocolException("Field 'id' must be a valid UUID string: " + id);
        }

        String type = requireNonEmptyString(obj, "type");
        return switch (type) {
            case "hello" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "sdk_version", "python_version"), type);
                yield new RpcMessage.Hello(
                        id, requireNonEmptyString(obj, "sdk_version"), requireNonEmptyString(obj, "python_version"));
            }
            case "hello_ack" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "root_node_id", "capabilities"), type);
                yield new RpcMessage.HelloAck(
                        id, requireNonEmptyString(obj, "root_node_id"), requireStringList(obj, "capabilities", 0));
            }
            case "stage_start" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "name", "parent_node_id", "branch_id"), type);
                yield new RpcMessage.StageStart(
                        id,
                        requireNonEmptyString(obj, "name"),
                        requireNonEmptyString(obj, "parent_node_id"),
                        requireNonEmptyString(obj, "branch_id"));
            }
            case "stage_started" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "node_id"), type);
                yield new RpcMessage.StageStarted(id, requireNonEmptyString(obj, "node_id"));
            }
            case "stage_end" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "node_id", "branch_id", "status", "error"), type);
                yield new RpcMessage.StageEnd(
                        id,
                        requireNonEmptyString(obj, "node_id"),
                        requireNonEmptyString(obj, "branch_id"),
                        requireTerminalStatus(obj),
                        parseErrorInfo(obj.get("error")));
            }
            case "stage_ended" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "node_id"), type);
                yield new RpcMessage.StageEnded(id, requireNonEmptyString(obj, "node_id"));
            }
            case "step_invoke" -> {
                requireExactKeys(
                        obj, Set.of("version", "id", "type", "step", "arguments", "parent_node_id", "branch_id"), type);
                JsonNode argsNode = obj.get("arguments");
                if (argsNode == null || !argsNode.isObject()) {
                    throw new ProtocolException("Field 'arguments' must be a JSON object");
                }
                Map<String, Object> args = mapper.convertValue(argsNode, MAP_TYPE);
                yield new RpcMessage.StepInvoke(
                        id,
                        requireNonEmptyString(obj, "step"),
                        args,
                        requireNonEmptyString(obj, "parent_node_id"),
                        requireNonEmptyString(obj, "branch_id"));
            }
            case "step_result" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "node_id", "status", "value", "error"), type);
                Object value = mapper.convertValue(obj.get("value"), Object.class);
                yield new RpcMessage.StepResult(
                        id,
                        requireNonEmptyString(obj, "node_id"),
                        requireStepStatus(obj),
                        value,
                        parseErrorInfo(obj.get("error")));
            }
            case "parallel_start" -> {
                requireExactKeys(
                        obj,
                        Set.of("version", "id", "type", "parent_node_id", "branch_id", "branches", "fail_fast"),
                        type);
                yield new RpcMessage.ParallelStart(
                        id,
                        requireNonEmptyString(obj, "parent_node_id"),
                        requireNonEmptyString(obj, "branch_id"),
                        requireStringList(obj, "branches", 1),
                        requireBoolean(obj, "fail_fast"));
            }
            case "parallel_started" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "node_id"), type);
                yield new RpcMessage.ParallelStarted(id, requireNonEmptyString(obj, "node_id"));
            }
            case "branch_start" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "name", "parent_node_id", "branch_id"), type);
                yield new RpcMessage.BranchStart(
                        id,
                        requireNonEmptyString(obj, "name"),
                        requireNonEmptyString(obj, "parent_node_id"),
                        requireNonEmptyString(obj, "branch_id"));
            }
            case "branch_started" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "node_id"), type);
                yield new RpcMessage.BranchStarted(id, requireNonEmptyString(obj, "node_id"));
            }
            case "branch_end" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "node_id", "branch_id", "status", "error"), type);
                yield new RpcMessage.BranchEnd(
                        id,
                        requireNonEmptyString(obj, "node_id"),
                        requireNonEmptyString(obj, "branch_id"),
                        requireTerminalStatus(obj),
                        parseErrorInfo(obj.get("error")));
            }
            case "branch_ended" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "node_id"), type);
                yield new RpcMessage.BranchEnded(id, requireNonEmptyString(obj, "node_id"));
            }
            case "parallel_end" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "node_id", "branch_id", "status", "error"), type);
                yield new RpcMessage.ParallelEnd(
                        id,
                        requireNonEmptyString(obj, "node_id"),
                        requireNonEmptyString(obj, "branch_id"),
                        requireTerminalStatus(obj),
                        parseErrorInfo(obj.get("error")));
            }
            case "parallel_ended" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "node_id"), type);
                yield new RpcMessage.ParallelEnded(id, requireNonEmptyString(obj, "node_id"));
            }
            case "execution_complete" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "status", "error"), type);
                yield new RpcMessage.ExecutionComplete(
                        id, requireTerminalStatus(obj), parseErrorInfo(obj.get("error")));
            }
            case "cancel" -> {
                requireExactKeys(obj, Set.of("version", "id", "type", "reason"), type);
                yield new RpcMessage.Cancel(id, requireString(obj, "reason"));
            }
            default -> throw new ProtocolException("Unknown message type: " + type);
        };
    }

    private static void requireExactKeys(ObjectNode obj, Set<String> expected, String type) throws ProtocolException {
        Set<String> actual = new HashSet<>();
        obj.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(expected)) {
            throw new ProtocolException(
                    "Message '" + type + "' fields mismatch. Expected " + expected + ", got " + actual);
        }
    }

    private static String requireNonEmptyString(ObjectNode obj, String field) throws ProtocolException {
        JsonNode node = obj.get(field);
        if (node == null || !node.isTextual() || node.asText().isEmpty()) {
            throw new ProtocolException("Field '" + field + "' must be a non-empty string");
        }
        return node.asText();
    }

    private static String requireString(ObjectNode obj, String field) throws ProtocolException {
        JsonNode node = obj.get(field);
        if (node == null || !node.isTextual()) {
            throw new ProtocolException("Field '" + field + "' must be a string");
        }
        return node.asText();
    }

    private static boolean requireBoolean(ObjectNode obj, String field) throws ProtocolException {
        JsonNode node = obj.get(field);
        if (node == null || !node.isBoolean()) {
            throw new ProtocolException("Field '" + field + "' must be a boolean");
        }
        return node.asBoolean();
    }

    private static List<String> requireStringList(ObjectNode obj, String field, int minItems) throws ProtocolException {
        JsonNode node = obj.get(field);
        if (node == null || !node.isArray() || node.size() < minItems) {
            throw new ProtocolException("Field '" + field + "' must be an array with at least " + minItems + " items");
        }
        List<String> items = new ArrayList<>(node.size());
        for (JsonNode element : node) {
            if (!element.isTextual() || element.asText().isEmpty()) {
                throw new ProtocolException("All items in '" + field + "' must be non-empty strings");
            }
            items.add(element.asText());
        }
        return items;
    }

    private static String requireTerminalStatus(ObjectNode obj) throws ProtocolException {
        String status = requireNonEmptyString(obj, "status");
        if (!TERMINAL_STATUSES.contains(status)) {
            throw new ProtocolException("Invalid terminal status: " + status);
        }
        return status;
    }

    private static String requireStepStatus(ObjectNode obj) throws ProtocolException {
        String status = requireNonEmptyString(obj, "status");
        if (!STEP_STATUSES.contains(status)) {
            throw new ProtocolException("Invalid step status: " + status);
        }
        return status;
    }

    @Nullable
    private static ErrorInfo parseErrorInfo(@Nullable JsonNode node) throws ProtocolException {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!(node instanceof ObjectNode errObj)) {
            throw new ProtocolException("Field 'error' must be an object or null");
        }
        Set<String> keys = new HashSet<>();
        errObj.fieldNames().forEachRemaining(keys::add);
        Set<String> allowed = Set.of("type", "message", "traceback");
        if (!allowed.containsAll(keys)) {
            throw new ProtocolException("Field 'error' has unexpected keys: " + keys);
        }
        String errType = requireNonEmptyString(errObj, "type");
        String errMsg = requireString(errObj, "message");
        JsonNode tbNode = errObj.get("traceback");
        String tb = null;
        if (tbNode != null && !tbNode.isNull()) {
            if (!tbNode.isTextual()) {
                throw new ProtocolException("Field 'error.traceback' must be a string or null");
            }
            tb = tbNode.asText();
        }
        return new ErrorInfo(errType, errMsg, tb);
    }
}
