package io.jenkins.plugins.pypelines.rpc;

import java.io.IOException;

/** Thrown when an incoming or outgoing NDJSON RPC frame violates protocol v1. */
public class ProtocolException extends IOException {

    private static final long serialVersionUID = 1L;

    public ProtocolException(String message) {
        super(message);
    }

    public ProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
