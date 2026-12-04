package io.jenkins.plugins.pypelines.rpc;

import edu.umd.cs.findbugs.annotations.Nullable;
import hudson.EnvVars;
import hudson.FilePath;
import hudson.Proc;
import io.jenkins.plugins.pypelines.runtime.AgentContext;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Manages the isolated CPython worker process on a Jenkins agent and exchanges NDJSON RPC frames
 * over dedicated {@code stdin}/{@code stdout} pipes while forwarding {@code stderr} to the build
 * console.
 */
public final class RpcSession implements AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(RpcSession.class.getName());
    private static final int PIPE_BUFFER_BYTES = 65_536;

    @FunctionalInterface
    public interface MessageHandler {
        void onMessage(RpcMessage message, RpcSession session) throws Exception;
    }

    private final ProtocolCodec codec;
    private final int maxFrameBytes;
    private final Object writeLock = new Object();

    @Nullable
    private volatile Proc process;

    @Nullable
    private volatile PipedOutputStream toPython;

    @Nullable
    private volatile PipedInputStream fromPython;

    private volatile boolean closed;

    public RpcSession() {
        this(ProtocolCodec.DEFAULT_MAX_FRAME_BYTES);
    }

    public RpcSession(int maxFrameBytes) {
        this.maxFrameBytes = maxFrameBytes;
        this.codec = new ProtocolCodec(maxFrameBytes);
    }

    /**
     * Launch {@code python3 -m pypelines.runner <script>} on the agent and pump incoming NDJSON
     * frames until EOF or error. Returns the worker process exit code.
     */
    public int run(AgentContext context, FilePath stagedSdkDir, FilePath stagedScript, MessageHandler handler)
            throws IOException, InterruptedException {
        PipedOutputStream javaToPythonOut = new PipedOutputStream();
        PipedInputStream procStdin = new PipedInputStream(javaToPythonOut, PIPE_BUFFER_BYTES);

        PipedOutputStream procStdout = new PipedOutputStream();
        PipedInputStream pythonToJavaIn = new PipedInputStream(procStdout, PIPE_BUFFER_BYTES);

        this.toPython = javaToPythonOut;
        this.fromPython = pythonToJavaIn;

        EnvVars launchEnv = new EnvVars(context.env());
        String existingPythonPath = launchEnv.get("PYTHONPATH");
        String newPythonPath = (existingPythonPath == null || existingPythonPath.isEmpty())
                ? stagedSdkDir.getRemote()
                : stagedSdkDir.getRemote() + ":" + existingPythonPath;
        launchEnv.put("PYTHONPATH", newPythonPath);
        launchEnv.put("PYTHONUNBUFFERED", "1");

        Proc proc = context.launcher()
                .launch()
                .cmds(
                        "python3",
                        "-m",
                        "pypelines.runner",
                        "--max-frame-bytes",
                        String.valueOf(maxFrameBytes),
                        stagedScript.getRemote())
                .envs(launchEnv)
                .pwd(context.workspace())
                .stdin(procStdin)
                .stdout(procStdout)
                .stderr(context.listener().getLogger())
                .start();
        this.process = proc;

        // Jenkins ProcStarter does not close stdout OutputStream when the remote process exits
        // (to protect shared build logs). Close procStdout once proc terminates so readLoop sees EOF.
        Thread exitWatcher = new Thread(
                () -> {
                    try {
                        while (!closed && proc.isAlive()) {
                            Thread.sleep(50);
                        }
                    } catch (IOException | InterruptedException ignored) {
                        // Normal shutdown
                    } finally {
                        try {
                            procStdout.close();
                        } catch (IOException ignored) {
                            // Ignore on close
                        }
                    }
                },
                "pypelines-proc-watcher");
        exitWatcher.setDaemon(true);
        exitWatcher.start();

        try {
            readLoop(new BufferedInputStream(pythonToJavaIn, 8192), handler);
        } finally {
            exitWatcher.interrupt();
            closeStreamsQuietly();
        }
        return proc.join();
    }

    public void send(RpcMessage message) throws IOException {
        byte[] frame = codec.encode(message);
        synchronized (writeLock) {
            PipedOutputStream out = this.toPython;
            if (out == null || closed) {
                throw new IOException("RPC output stream is closed");
            }
            out.write(frame);
            out.flush();
        }
    }

    /** Send async {@code cancel}, wait briefly for clean shutdown, then terminate the worker. */
    public void cancelAndTerminate(String reason, long graceMillis) {
        try {
            send(new RpcMessage.Cancel(UUID.randomUUID().toString(), reason));
        } catch (IOException e) {
            LOGGER.log(Level.FINE, "Could not send cancel frame to Python worker", e);
        }
        Proc proc = this.process;
        if (proc != null) {
            try {
                int code = proc.joinWithTimeout(graceMillis, TimeUnit.MILLISECONDS, null);
                LOGGER.log(Level.FINE, "Python worker exited after cancel with code {0}", code);
            } catch (IOException | InterruptedException e) {
                try {
                    proc.kill();
                } catch (IOException | InterruptedException killErr) {
                    LOGGER.log(Level.FINE, "Failed to kill Python worker process", killErr);
                }
            }
        }
        close();
    }

    @Override
    public void close() {
        closed = true;
        closeStreamsQuietly();
        Proc proc = this.process;
        if (proc != null) {
            try {
                if (proc.isAlive()) {
                    proc.kill();
                }
            } catch (IOException | InterruptedException e) {
                LOGGER.log(Level.FINE, "Error killing Python worker on close", e);
            }
        }
    }

    private void readLoop(InputStream in, MessageHandler handler) throws IOException, InterruptedException {
        ByteArrayOutputStream lineBuf = new ByteArrayOutputStream(1024);
        int b;
        while ((b = in.read()) != -1) {
            lineBuf.write(b);
            if (lineBuf.size() > maxFrameBytes) {
                throw new ProtocolException("Incoming NDJSON frame exceeded max limit of " + maxFrameBytes + " bytes");
            }
            if (b == '\n') {
                byte[] frameBytes = lineBuf.toByteArray();
                lineBuf.reset();
                RpcMessage msg = codec.decode(frameBytes);
                try {
                    handler.onMessage(msg, this);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw e;
                } catch (IOException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException("RPC handler failed for message " + msg.type(), e);
                }
                if (msg instanceof RpcMessage.ExecutionComplete) {
                    break;
                }
            }
        }
        if (lineBuf.size() > 0) {
            RpcMessage msg = codec.decode(lineBuf.toByteArray());
            try {
                handler.onMessage(msg, this);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw e;
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("RPC handler failed for trailing message " + msg.type(), e);
            }
        }
    }

    private void closeStreamsQuietly() {
        synchronized (writeLock) {
            if (toPython != null) {
                try {
                    toPython.close();
                } catch (IOException ignored) {
                    // ignore on close
                }
                toPython = null;
            }
        }
        if (fromPython != null) {
            try {
                fromPython.close();
            } catch (IOException ignored) {
                // ignore on close
            }
            fromPython = null;
        }
    }
}
