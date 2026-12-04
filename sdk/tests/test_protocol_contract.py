from __future__ import annotations

import json
from pathlib import Path

import pytest
from jsonschema import ValidationError

from fake_server import REPO_ROOT, load_v1_validator
from pypelines.exceptions import ProtocolError
from pypelines.protocol import (
    HelloMessage,
    decode_message,
    encode_message,
    new_message_id,
)

VALID_FIXTURES_DIR = REPO_ROOT / "protocol" / "v1" / "fixtures" / "valid"
INVALID_FIXTURES_DIR = REPO_ROOT / "protocol" / "v1" / "fixtures" / "invalid"


def _fixture_paths(directory: Path) -> list[Path]:
    return sorted(directory.glob("*.json"))


@pytest.mark.parametrize("fixture_path", _fixture_paths(VALID_FIXTURES_DIR), ids=lambda p: p.name)
def test_valid_fixtures_match_schema_and_roundtrip(fixture_path: Path) -> None:
    validator = load_v1_validator()
    raw_text = fixture_path.read_text(encoding="utf-8")
    raw_dict = json.loads(raw_text)

    # Validate raw JSON fixture against JSON Schema Draft 2020-12
    validator.validate(raw_dict)

    # Decode into typed dataclass and re-encode to NDJSON
    msg = decode_message(raw_text)
    encoded = encode_message(msg)
    assert encoded.endswith(b"\n")
    assert b"\n" not in encoded[:-1]

    roundtripped = json.loads(encoded.decode("utf-8"))
    validator.validate(roundtripped)
    assert roundtripped == raw_dict


@pytest.mark.parametrize("fixture_path", _fixture_paths(INVALID_FIXTURES_DIR), ids=lambda p: p.name)
def test_invalid_fixtures_rejected_by_schema_and_decoder(fixture_path: Path) -> None:
    validator = load_v1_validator()
    raw_text = fixture_path.read_text(encoding="utf-8")
    raw_dict = json.loads(raw_text)

    with pytest.raises(ValidationError):
        validator.validate(raw_dict)

    with pytest.raises(ProtocolError):
        decode_message(raw_text)


def test_frame_size_limit_enforced_on_encode_and_decode() -> None:
    msg = HelloMessage(id=new_message_id(), sdk_version="0.1.0", python_version="3.12.3")
    with pytest.raises(ProtocolError, match="exceeds limit"):
        encode_message(msg, max_frame_bytes=16)

    valid_frame = encode_message(msg)
    with pytest.raises(ProtocolError, match="exceeds limit"):
        decode_message(valid_frame, max_frame_bytes=16)


@pytest.mark.parametrize(
    "bad_frame",
    [
        b"",
        b"   \n",
        b"{not valid json}\n",
        b"[1, 2, 3]\n",
        b"\xff\xfe\xfd\n",
    ],
)
def test_malformed_frames_raise_protocol_error(bad_frame: bytes) -> None:
    with pytest.raises(ProtocolError):
        decode_message(bad_frame)
