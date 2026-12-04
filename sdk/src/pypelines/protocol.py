"""Strict v1 NDJSON RPC protocol messages and codec (stdlib only)."""

from __future__ import annotations

import json
import re
import uuid
from dataclasses import dataclass
from typing import Any, Literal

from pypelines.exceptions import ProtocolError
from pypelines.models import ErrorInfo

PROTOCOL_VERSION = 1
DEFAULT_MAX_FRAME_BYTES = 1_048_576  # 1 MiB

TerminalStatus = Literal["success", "failure", "aborted"]
StepStatus = Literal["success", "error", "aborted"]

_UUID_RE = re.compile(
    r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
)
_TERMINAL_STATUSES: frozenset[str] = frozenset({"success", "failure", "aborted"})
_STEP_STATUSES: frozenset[str] = frozenset({"success", "error", "aborted"})


def new_message_id() -> str:
    """Generate a new UUIDv4 correlation identifier."""
    return str(uuid.uuid4())


# --- Python -> Jenkins messages ---


@dataclass(frozen=True, slots=True)
class HelloMessage:
    id: str
    sdk_version: str
    python_version: str
    version: int = PROTOCOL_VERSION
    type: Literal["hello"] = "hello"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "sdk_version": self.sdk_version,
            "python_version": self.python_version,
        }


@dataclass(frozen=True, slots=True)
class StageStartMessage:
    id: str
    name: str
    parent_node_id: str
    branch_id: str
    version: int = PROTOCOL_VERSION
    type: Literal["stage_start"] = "stage_start"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "name": self.name,
            "parent_node_id": self.parent_node_id,
            "branch_id": self.branch_id,
        }


@dataclass(frozen=True, slots=True)
class StageEndMessage:
    id: str
    node_id: str
    branch_id: str
    status: TerminalStatus
    error: ErrorInfo | None = None
    version: int = PROTOCOL_VERSION
    type: Literal["stage_end"] = "stage_end"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "node_id": self.node_id,
            "branch_id": self.branch_id,
            "status": self.status,
            "error": self.error.to_dict() if self.error is not None else None,
        }


@dataclass(frozen=True, slots=True)
class StepInvokeMessage:
    id: str
    step: str
    arguments: dict[str, Any]
    parent_node_id: str
    branch_id: str
    version: int = PROTOCOL_VERSION
    type: Literal["step_invoke"] = "step_invoke"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "step": self.step,
            "arguments": self.arguments,
            "parent_node_id": self.parent_node_id,
            "branch_id": self.branch_id,
        }


@dataclass(frozen=True, slots=True)
class ParallelStartMessage:
    id: str
    parent_node_id: str
    branch_id: str
    branches: tuple[str, ...]
    fail_fast: bool
    version: int = PROTOCOL_VERSION
    type: Literal["parallel_start"] = "parallel_start"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "parent_node_id": self.parent_node_id,
            "branch_id": self.branch_id,
            "branches": list(self.branches),
            "fail_fast": self.fail_fast,
        }


@dataclass(frozen=True, slots=True)
class BranchStartMessage:
    id: str
    name: str
    parent_node_id: str
    branch_id: str
    version: int = PROTOCOL_VERSION
    type: Literal["branch_start"] = "branch_start"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "name": self.name,
            "parent_node_id": self.parent_node_id,
            "branch_id": self.branch_id,
        }


@dataclass(frozen=True, slots=True)
class BranchEndMessage:
    id: str
    node_id: str
    branch_id: str
    status: TerminalStatus
    error: ErrorInfo | None = None
    version: int = PROTOCOL_VERSION
    type: Literal["branch_end"] = "branch_end"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "node_id": self.node_id,
            "branch_id": self.branch_id,
            "status": self.status,
            "error": self.error.to_dict() if self.error is not None else None,
        }


@dataclass(frozen=True, slots=True)
class ParallelEndMessage:
    id: str
    node_id: str
    branch_id: str
    status: TerminalStatus
    error: ErrorInfo | None = None
    version: int = PROTOCOL_VERSION
    type: Literal["parallel_end"] = "parallel_end"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "node_id": self.node_id,
            "branch_id": self.branch_id,
            "status": self.status,
            "error": self.error.to_dict() if self.error is not None else None,
        }


@dataclass(frozen=True, slots=True)
class ExecutionCompleteMessage:
    id: str
    status: TerminalStatus
    error: ErrorInfo | None = None
    version: int = PROTOCOL_VERSION
    type: Literal["execution_complete"] = "execution_complete"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "status": self.status,
            "error": self.error.to_dict() if self.error is not None else None,
        }


# --- Jenkins -> Python messages ---


@dataclass(frozen=True, slots=True)
class HelloAckMessage:
    id: str
    root_node_id: str
    capabilities: tuple[str, ...]
    version: int = PROTOCOL_VERSION
    type: Literal["hello_ack"] = "hello_ack"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "root_node_id": self.root_node_id,
            "capabilities": list(self.capabilities),
        }


@dataclass(frozen=True, slots=True)
class StageStartedMessage:
    id: str
    node_id: str
    version: int = PROTOCOL_VERSION
    type: Literal["stage_started"] = "stage_started"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "node_id": self.node_id,
        }


@dataclass(frozen=True, slots=True)
class StageEndedMessage:
    id: str
    node_id: str
    version: int = PROTOCOL_VERSION
    type: Literal["stage_ended"] = "stage_ended"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "node_id": self.node_id,
        }


@dataclass(frozen=True, slots=True)
class StepResultMessage:
    id: str
    node_id: str
    status: StepStatus
    value: Any = None
    error: ErrorInfo | None = None
    version: int = PROTOCOL_VERSION
    type: Literal["step_result"] = "step_result"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "node_id": self.node_id,
            "status": self.status,
            "value": self.value,
            "error": self.error.to_dict() if self.error is not None else None,
        }


@dataclass(frozen=True, slots=True)
class ParallelStartedMessage:
    id: str
    node_id: str
    version: int = PROTOCOL_VERSION
    type: Literal["parallel_started"] = "parallel_started"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "node_id": self.node_id,
        }


@dataclass(frozen=True, slots=True)
class BranchStartedMessage:
    id: str
    node_id: str
    version: int = PROTOCOL_VERSION
    type: Literal["branch_started"] = "branch_started"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "node_id": self.node_id,
        }


@dataclass(frozen=True, slots=True)
class BranchEndedMessage:
    id: str
    node_id: str
    version: int = PROTOCOL_VERSION
    type: Literal["branch_ended"] = "branch_ended"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "node_id": self.node_id,
        }


@dataclass(frozen=True, slots=True)
class ParallelEndedMessage:
    id: str
    node_id: str
    version: int = PROTOCOL_VERSION
    type: Literal["parallel_ended"] = "parallel_ended"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "node_id": self.node_id,
        }


@dataclass(frozen=True, slots=True)
class CancelMessage:
    id: str
    reason: str
    version: int = PROTOCOL_VERSION
    type: Literal["cancel"] = "cancel"

    def to_dict(self) -> dict[str, Any]:
        return {
            "version": self.version,
            "id": self.id,
            "type": self.type,
            "reason": self.reason,
        }


ClientMessage = (
    HelloMessage
    | StageStartMessage
    | StageEndMessage
    | StepInvokeMessage
    | ParallelStartMessage
    | BranchStartMessage
    | BranchEndMessage
    | ParallelEndMessage
    | ExecutionCompleteMessage
)

ServerMessage = (
    HelloAckMessage
    | StageStartedMessage
    | StageEndedMessage
    | StepResultMessage
    | ParallelStartedMessage
    | BranchStartedMessage
    | BranchEndedMessage
    | ParallelEndedMessage
    | CancelMessage
)

ProtocolMessage = ClientMessage | ServerMessage


# --- Validation helpers ---


def _require_exact_keys(data: dict[str, Any], expected: frozenset[str], msg_type: str) -> None:
    keys = set(data.keys())
    missing = expected - keys
    extra = keys - expected
    if missing:
        raise ProtocolError(f"Message '{msg_type}' missing fields: {sorted(missing)}")
    if extra:
        raise ProtocolError(f"Message '{msg_type}' has unexpected fields: {sorted(extra)}")


def _require_non_empty_str(data: dict[str, Any], key: str) -> str:
    val = data.get(key)
    if not isinstance(val, str) or not val:
        raise ProtocolError(f"Field '{key}' must be a non-empty string")
    return val


def _require_str(data: dict[str, Any], key: str) -> str:
    val = data.get(key)
    if not isinstance(val, str):
        raise ProtocolError(f"Field '{key}' must be a string")
    return val


def _require_bool(data: dict[str, Any], key: str) -> bool:
    val = data.get(key)
    if not isinstance(val, bool):
        raise ProtocolError(f"Field '{key}' must be a boolean")
    return val


def _require_str_list(data: dict[str, Any], key: str, *, min_items: int = 0) -> tuple[str, ...]:
    val = data.get(key)
    if not isinstance(val, list) or len(val) < min_items:
        raise ProtocolError(f"Field '{key}' must be a list with at least {min_items} items")
    items: list[str] = []
    for item in val:
        if not isinstance(item, str) or not item:
            raise ProtocolError(f"All entries in '{key}' must be non-empty strings")
        items.append(item)
    return tuple(items)


def _require_terminal_status(data: dict[str, Any]) -> TerminalStatus:
    val = _require_non_empty_str(data, "status")
    if val not in _TERMINAL_STATUSES:
        raise ProtocolError(f"Invalid terminal status: {val!r}")
    return val  # type: ignore[return-value]


def _require_step_status(data: dict[str, Any]) -> StepStatus:
    val = _require_non_empty_str(data, "status")
    if val not in _STEP_STATUSES:
        raise ProtocolError(f"Invalid step status: {val!r}")
    return val  # type: ignore[return-value]


def _parse_error_info(raw: Any) -> ErrorInfo | None:
    if raw is None:
        return None
    if not isinstance(raw, dict):
        raise ProtocolError("Field 'error' must be an object or null")
    extra = set(raw.keys()) - {"type", "message", "traceback"}
    if extra:
        raise ProtocolError(f"Field 'error' has unexpected keys: {sorted(extra)}")
    err_type = _require_non_empty_str(raw, "type")
    err_msg = _require_str(raw, "message")
    tb = raw.get("traceback")
    if tb is not None and not isinstance(tb, str):
        raise ProtocolError("Field 'error.traceback' must be a string or null")
    return ErrorInfo(type=err_type, message=err_msg, traceback=tb)


# --- Public codec API ---


def encode_message(
    message: ProtocolMessage,
    *,
    max_frame_bytes: int = DEFAULT_MAX_FRAME_BYTES,
) -> bytes:
    """Serialize a protocol message to a newline-terminated UTF-8 NDJSON frame."""
    try:
        payload = json.dumps(message.to_dict(), separators=(",", ":"), ensure_ascii=False)
    except (TypeError, ValueError) as exc:
        raise ProtocolError(f"Failed to serialize message '{message.type}': {exc}") from exc
    frame = (payload + "\n").encode("utf-8")
    if len(frame) > max_frame_bytes:
        raise ProtocolError(
            f"Encoded frame size ({len(frame)} bytes) exceeds limit ({max_frame_bytes} bytes)"
        )
    return frame


def decode_message(
    raw_frame: bytes | str,
    *,
    max_frame_bytes: int = DEFAULT_MAX_FRAME_BYTES,
) -> ProtocolMessage:
    """Parse and strictly validate a single NDJSON protocol v1 frame."""
    frame_bytes = raw_frame.encode("utf-8") if isinstance(raw_frame, str) else raw_frame

    if len(frame_bytes) > max_frame_bytes:
        raise ProtocolError(
            f"Incoming frame size ({len(frame_bytes)} bytes) exceeds limit "
            f"({max_frame_bytes} bytes)"
        )

    try:
        text = frame_bytes.decode("utf-8").strip()
    except UnicodeDecodeError as exc:
        raise ProtocolError(f"Invalid UTF-8 in protocol frame: {exc}") from exc

    if not text:
        raise ProtocolError("Empty protocol frame")

    try:
        data = json.loads(text)
    except json.JSONDecodeError as exc:
        raise ProtocolError(f"Invalid JSON in protocol frame: {exc}") from exc

    if not isinstance(data, dict):
        raise ProtocolError("Protocol frame must be a JSON object")

    return parse_message_dict(data)


def parse_message_dict(data: dict[str, Any]) -> ProtocolMessage:
    """Strictly validate a parsed JSON dictionary into a typed protocol message."""
    version = data.get("version")
    if isinstance(version, bool) or version != PROTOCOL_VERSION:
        raise ProtocolError(f"Unsupported protocol version: {version!r}")

    msg_id = data.get("id")
    if not isinstance(msg_id, str) or not _UUID_RE.match(msg_id):
        raise ProtocolError(f"Field 'id' must be a valid UUID string, got: {msg_id!r}")

    msg_type = data.get("type")
    if not isinstance(msg_type, str):
        raise ProtocolError("Field 'type' must be a string")

    if msg_type == "hello":
        _require_exact_keys(
            data, frozenset({"version", "id", "type", "sdk_version", "python_version"}), msg_type
        )
        return HelloMessage(
            id=msg_id,
            sdk_version=_require_non_empty_str(data, "sdk_version"),
            python_version=_require_non_empty_str(data, "python_version"),
        )

    if msg_type == "hello_ack":
        _require_exact_keys(
            data, frozenset({"version", "id", "type", "root_node_id", "capabilities"}), msg_type
        )
        return HelloAckMessage(
            id=msg_id,
            root_node_id=_require_non_empty_str(data, "root_node_id"),
            capabilities=_require_str_list(data, "capabilities"),
        )

    if msg_type == "stage_start":
        _require_exact_keys(
            data,
            frozenset({"version", "id", "type", "name", "parent_node_id", "branch_id"}),
            msg_type,
        )
        return StageStartMessage(
            id=msg_id,
            name=_require_non_empty_str(data, "name"),
            parent_node_id=_require_non_empty_str(data, "parent_node_id"),
            branch_id=_require_non_empty_str(data, "branch_id"),
        )

    if msg_type == "stage_started":
        _require_exact_keys(data, frozenset({"version", "id", "type", "node_id"}), msg_type)
        return StageStartedMessage(id=msg_id, node_id=_require_non_empty_str(data, "node_id"))

    if msg_type == "stage_end":
        _require_exact_keys(
            data,
            frozenset({"version", "id", "type", "node_id", "branch_id", "status", "error"}),
            msg_type,
        )
        return StageEndMessage(
            id=msg_id,
            node_id=_require_non_empty_str(data, "node_id"),
            branch_id=_require_non_empty_str(data, "branch_id"),
            status=_require_terminal_status(data),
            error=_parse_error_info(data.get("error")),
        )

    if msg_type == "stage_ended":
        _require_exact_keys(data, frozenset({"version", "id", "type", "node_id"}), msg_type)
        return StageEndedMessage(id=msg_id, node_id=_require_non_empty_str(data, "node_id"))

    if msg_type == "step_invoke":
        _require_exact_keys(
            data,
            frozenset(
                {"version", "id", "type", "step", "arguments", "parent_node_id", "branch_id"}
            ),
            msg_type,
        )
        arguments = data.get("arguments")
        if not isinstance(arguments, dict):
            raise ProtocolError("Field 'arguments' must be a JSON object")
        return StepInvokeMessage(
            id=msg_id,
            step=_require_non_empty_str(data, "step"),
            arguments=arguments,
            parent_node_id=_require_non_empty_str(data, "parent_node_id"),
            branch_id=_require_non_empty_str(data, "branch_id"),
        )

    if msg_type == "step_result":
        _require_exact_keys(
            data,
            frozenset({"version", "id", "type", "node_id", "status", "value", "error"}),
            msg_type,
        )
        return StepResultMessage(
            id=msg_id,
            node_id=_require_non_empty_str(data, "node_id"),
            status=_require_step_status(data),
            value=data.get("value"),
            error=_parse_error_info(data.get("error")),
        )

    if msg_type == "parallel_start":
        _require_exact_keys(
            data,
            frozenset(
                {"version", "id", "type", "parent_node_id", "branch_id", "branches", "fail_fast"}
            ),
            msg_type,
        )
        return ParallelStartMessage(
            id=msg_id,
            parent_node_id=_require_non_empty_str(data, "parent_node_id"),
            branch_id=_require_non_empty_str(data, "branch_id"),
            branches=_require_str_list(data, "branches", min_items=1),
            fail_fast=_require_bool(data, "fail_fast"),
        )

    if msg_type == "parallel_started":
        _require_exact_keys(data, frozenset({"version", "id", "type", "node_id"}), msg_type)
        return ParallelStartedMessage(id=msg_id, node_id=_require_non_empty_str(data, "node_id"))

    if msg_type == "branch_start":
        _require_exact_keys(
            data,
            frozenset({"version", "id", "type", "name", "parent_node_id", "branch_id"}),
            msg_type,
        )
        return BranchStartMessage(
            id=msg_id,
            name=_require_non_empty_str(data, "name"),
            parent_node_id=_require_non_empty_str(data, "parent_node_id"),
            branch_id=_require_non_empty_str(data, "branch_id"),
        )

    if msg_type == "branch_started":
        _require_exact_keys(data, frozenset({"version", "id", "type", "node_id"}), msg_type)
        return BranchStartedMessage(id=msg_id, node_id=_require_non_empty_str(data, "node_id"))

    if msg_type == "branch_end":
        _require_exact_keys(
            data,
            frozenset({"version", "id", "type", "node_id", "branch_id", "status", "error"}),
            msg_type,
        )
        return BranchEndMessage(
            id=msg_id,
            node_id=_require_non_empty_str(data, "node_id"),
            branch_id=_require_non_empty_str(data, "branch_id"),
            status=_require_terminal_status(data),
            error=_parse_error_info(data.get("error")),
        )

    if msg_type == "branch_ended":
        _require_exact_keys(data, frozenset({"version", "id", "type", "node_id"}), msg_type)
        return BranchEndedMessage(id=msg_id, node_id=_require_non_empty_str(data, "node_id"))

    if msg_type == "parallel_end":
        _require_exact_keys(
            data,
            frozenset({"version", "id", "type", "node_id", "branch_id", "status", "error"}),
            msg_type,
        )
        return ParallelEndMessage(
            id=msg_id,
            node_id=_require_non_empty_str(data, "node_id"),
            branch_id=_require_non_empty_str(data, "branch_id"),
            status=_require_terminal_status(data),
            error=_parse_error_info(data.get("error")),
        )

    if msg_type == "parallel_ended":
        _require_exact_keys(data, frozenset({"version", "id", "type", "node_id"}), msg_type)
        return ParallelEndedMessage(id=msg_id, node_id=_require_non_empty_str(data, "node_id"))

    if msg_type == "execution_complete":
        _require_exact_keys(data, frozenset({"version", "id", "type", "status", "error"}), msg_type)
        return ExecutionCompleteMessage(
            id=msg_id,
            status=_require_terminal_status(data),
            error=_parse_error_info(data.get("error")),
        )

    if msg_type == "cancel":
        _require_exact_keys(data, frozenset({"version", "id", "type", "reason"}), msg_type)
        return CancelMessage(id=msg_id, reason=_require_str(data, "reason"))

    raise ProtocolError(f"Unknown message type: {msg_type!r}")
