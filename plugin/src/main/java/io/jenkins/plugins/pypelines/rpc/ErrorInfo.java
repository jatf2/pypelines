package io.jenkins.plugins.pypelines.rpc;

import edu.umd.cs.findbugs.annotations.Nullable;

/** Structured error payload exchanged over the RPC protocol. */
public record ErrorInfo(
        String type, String message, @Nullable String traceback) {}
