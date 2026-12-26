package com.localassistant.os.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.ByteChannel;
import java.nio.channels.SocketChannel;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.file.attribute.PosixFilePermissions;
import com.localassistant.os.platform.HostPlatform;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import com.localassistant.os.config.AssistantProperties;

/**
 * Private, process-owned bridge to the native helper: a named pipe to the C++ bridge on Windows, a
 * user-private Unix domain socket to the Swift bridge on macOS. Same protocol v1 on both. A failed
 * mutation is never automatically replayed.
 */
@Service
public class WindowsBridgeClient implements AutoCloseable {
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Path executable;
    private final Duration queueTimeout;
    private final Duration callTimeout;
    private final ExecutorService io = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("native-bridge-io").factory());
    private Process process;
    private final Object connectionLock = new Object();
    private volatile ByteChannel pipe;
    private Path socketDirectory;
    private final ReentrantLock dispatchLock = new ReentrantLock(true);
    private volatile boolean closed;
    private final boolean diagnostics = "1".equals(System.getenv("LIVE_DESKTOP_DIAGNOSTICS"));
    private final java.util.concurrent.atomic.AtomicInteger samples = new java.util.concurrent.atomic.AtomicInteger();

    @Autowired
    public WindowsBridgeClient(AssistantProperties properties) {
        this(defaultExecutable(properties.installRoot()));
    }

    static Path defaultExecutable(Path installRoot) {
        return HostPlatform.isMac()
                ? installRoot.resolve("native-macos/.build/release/live-desktop-macos-bridge")
                : installRoot.resolve("native/build/Release/live-desktop-windows-bridge.exe");
    }

    WindowsBridgeClient(Path executable) { this(executable, DEFAULT_QUEUE_TIMEOUT, DEFAULT_CALL_TIMEOUT); }

    WindowsBridgeClient(Path executable, Duration queueTimeout, Duration callTimeout) {
        this.executable = executable;
        this.queueTimeout = queueTimeout;
        this.callTimeout = callTimeout;
    }

    /** How long a call may wait for the bridge while another call is in flight. */
    static final Duration DEFAULT_QUEUE_TIMEOUT = Duration.ofSeconds(15);
    /** How long a dispatched call may run before the bridge is considered hung and restarted. */
    static final Duration DEFAULT_CALL_TIMEOUT = Duration.ofSeconds(15);

    public Map<String, Object> request(String operation, Map<String, Object> arguments) {
        if (!supported()) {
            return Map.of("available", false, "detail", "Native integration is available on Windows and macOS only.");
        }
        long enqueued = System.nanoTime();
        long dispatched = enqueued;
        boolean acquired = false;
        try {
            // Queue wait and call time are separate budgets (issue #10). Waiting behind a
            // slow but healthy call is not a bridge failure, so it must never reset the bridge.
            acquired = dispatchLock.tryLock(queueTimeout.toNanos(), TimeUnit.NANOSECONDS);
            if (!acquired) return Map.of("available", false, "code", "BRIDGE_BUSY",
                    "detail", "Native bridge is busy with another request. Refresh state and try again.");
            if (closed) return Map.of("available", false, "detail", "Native bridge is shutting down.");
            dispatched = System.nanoTime();
            var task = io.submit(() -> exchange(operation, arguments));
            try {
                return task.get(callTimeout.toNanos(), TimeUnit.NANOSECONDS);
            } catch (Exception error) {
                // Only the dispatched call itself failed or overran its own deadline here.
                reset();
                task.cancel(true);
                if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                return Map.of("available", false, "detail",
                        "Native bridge failed or timed out. The request was not retried; refresh state before trying again.");
            }
        } catch (Exception error) {
            if (acquired) reset();
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            return Map.of("available", false, "detail", "Native bridge is unavailable.");
        } finally {
            if (diagnostics && samples.getAndIncrement() < 1000) System.out.printf(java.util.Locale.ROOT,
                    "PERF bridge=%s queue_ms=%.3f total_ms=%.3f%n", operation,
                    ((acquired ? dispatched : System.nanoTime()) - enqueued) / 1_000_000.0, (System.nanoTime() - enqueued) / 1_000_000.0);
            if (acquired) dispatchLock.unlock();
        }
    }

    boolean supported() {
        return HostPlatform.nativeSupported();
    }

    /** One request/response exchange over the pipe. Runs on the single IO thread. */
    Map<String, Object> exchange(String operation, Map<String, Object> arguments) throws Exception {
        connect();
        ByteChannel channel = pipe;
        String id = UUID.randomUUID().toString();
        byte[] payload = mapper.writeValueAsBytes(Map.of("protocolVersion", 1,
                "requestId", id, "operation", operation, "arguments", arguments));
        ByteBuffer output = ByteBuffer.wrap((new String(payload, StandardCharsets.UTF_8) + "\n")
                .getBytes(StandardCharsets.UTF_8));
        while (output.hasRemaining()) channel.write(output);
        var response = new java.io.ByteArrayOutputStream();
        ByteBuffer byteBuffer = ByteBuffer.allocate(8192);
        while (response.size() < MAX_RESPONSE_BYTES) {
            byteBuffer.clear();
            if (channel.read(byteBuffer) < 0) throw new IOException("Native radio bridge disconnected.");
            if (byteBuffer.position() == 0) continue;
            byteBuffer.flip();
            while (byteBuffer.hasRemaining()) {
                byte value = byteBuffer.get();
                if (value == '\n') return decode(mapper, response.toByteArray(), id);
                if (response.size() >= MAX_RESPONSE_BYTES) throw new IOException("Native response exceeded the size limit.");
                response.write(value);
            }
        }
        throw new IOException("Native radio bridge response exceeded the size limit.");
    }

    static Map<String, Object> decode(ObjectMapper mapper, byte[] bytes, String expectedId) throws IOException {
        var root = mapper.readTree(bytes);
        if (root == null || !root.isObject() || root.path("protocolVersion").asInt(-1) != 1 || !root.path("requestId").asText().equals(expectedId)
                || !root.path("ok").isBoolean()) throw new IOException("Invalid native radio bridge envelope.");
        if (!root.path("ok").asBoolean()) {
            String code = root.path("error").path("code").asText("NATIVE_ERROR");
            String message = root.path("error").path("message").asText("Native operation failed.");
            return Map.of("available", false, "code", code, "detail", message);
        }
        if (!root.path("result").isObject()) throw new IOException("Invalid native radio bridge result.");
        return mapper.convertValue(root.get("result"), new TypeReference<Map<String, Object>>() {});
    }

    private void connect() throws Exception {
        synchronized (connectionLock) {
        if (closed) throw new IOException("Native bridge is shutting down.");
        if (process != null && process.isAlive() && pipe != null && pipe.isOpen()) return;
        reset();
        if (!Files.isRegularFile(executable)) throw new IOException("Build the native bridge before selecting native mode.");
        boolean mac = HostPlatform.isMac();
        String name;
        if (mac) {
            // A fresh 0700 directory keeps the socket reachable by this user only. The path must stay
            // under the ~104-byte sockaddr_un limit, so it lives in the default temp directory.
            socketDirectory = Files.createTempDirectory("ld-bridge-",
                    java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rwx------")));
            name = socketDirectory.resolve("b.sock").toString();
        } else {
            name = "\\\\.\\pipe\\LiveDesktop.WindowsBridge." + UUID.randomUUID();
        }
        process = new ProcessBuilder(executable.toString(), mac ? "--socket" : "--pipe", name, "--parent-pid",
                Long.toString(ProcessHandle.current().pid()))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (process.isAlive() && System.nanoTime() < deadline) {
            try {
                if (mac) {
                    var socket = SocketChannel.open(StandardProtocolFamily.UNIX);
                    try {
                        socket.connect(UnixDomainSocketAddress.of(name));
                    } catch (IOException notReady) {
                        socket.close();
                        throw notReady;
                    }
                    pipe = socket;
                } else {
                    pipe = new RandomAccessFile(name, "rw").getChannel();
                }
                return;
            } catch (IOException notReady) {
                Thread.sleep(20);
            }
        }
        throw new IOException("Native radio bridge did not become ready.");
        }
    }

    void reset() {
        synchronized (connectionLock) {
        // Terminate the peer first to release any blocking pipe IO, then close the channel.
        if (process != null) process.destroyForcibly();
        process = null;
        var current = pipe;
        pipe = null;
        if (current != null) try { current.close(); } catch (IOException ignored) { }
        Path directory = socketDirectory;
        socketDirectory = null;
        if (directory != null) {
            try { Files.deleteIfExists(directory.resolve("b.sock")); Files.deleteIfExists(directory); }
            catch (IOException ignored) { }
        }
        }
    }

    @PreDestroy
    @Override public synchronized void close() {
        closed = true;
        reset();
        io.shutdownNow();
    }
}
