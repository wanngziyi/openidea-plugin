package io.openidea.sql;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.openidea.sql.bridge.Bridge;
import org.java_websocket.WebSocket;
import org.java_websocket.drafts.Draft;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.exceptions.InvalidDataException;
import org.java_websocket.exceptions.WebsocketNotConnectedException;
import org.java_websocket.extensions.IExtension;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.ServerHandshakeBuilder;
import org.java_websocket.protocols.IProtocol;
import org.java_websocket.protocols.Protocol;
import org.java_websocket.server.WebSocketServer;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Collections;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

public final class SessionServer extends WebSocketServer {
    private static final String PROTOCOL = "openidea-sql-trace.v1";
    private final Gson gson = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    private final String sessionId = UUID.randomUUID().toString();
    private final String token;
    private final CountDownLatch started = new CountDownLatch(1);
    private final Map<WebSocket, Client> clients = new ConcurrentHashMap<>();
    private volatile boolean stopping;
    private Path descriptor;
    private final Object historyLock = new Object();
    private final Deque<Frame> history = new ArrayDeque<>();
    private int historyBytes;
    private long lastSequence;
    private boolean capturePaused;
    private boolean hadSubscriber;

    public SessionServer() throws IOException {
        super(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 1,
            Collections.<Draft>singletonList(new Draft_6455(Collections.<IExtension>emptyList(),
                Collections.<IProtocol>singletonList(new Protocol(PROTOCOL)))));
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        StringBuilder hex = new StringBuilder(64);
        for (byte value : bytes) hex.append(String.format("%02x", value & 0xff));
        token = hex.toString();
        setDaemon(true);
        setConnectionLostTimeout(30);
    }

    public void startAndPublish() throws Exception {
        start();
        if (!started.await(5, TimeUnit.SECONDS)) throw new IOException("listen timeout");
        Path home = Paths.get(System.getProperty("user.home"));
        Path parent = home.resolve(".openidea-sql-trace");
        Path directory = parent.resolve("sessions");
        if (Files.isSymbolicLink(parent) || Files.isSymbolicLink(directory)) throw new IOException("registry symlink");
        Files.createDirectories(directory);
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"));
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        descriptor = directory.resolve(sessionId + ".json");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("protocolVersion", 1); data.put("agentVersion", "0.1.0");
        data.put("sessionId", sessionId);
        data.put("pid", ManagementFactory.getRuntimeMXBean().getName().split("@")[0]);
        data.put("startedAt", Instant.now().toString());
        data.put("workingDirectory", Paths.get(System.getProperty("user.dir")).toRealPath().toString());
        data.put("port", getPort()); data.put("authToken", token);
        Path temporary = Files.createTempFile(directory, sessionId, ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.write(temporary, gson.toJson(data).getBytes(StandardCharsets.UTF_8));
        Files.move(temporary, descriptor, StandardCopyOption.ATOMIC_MOVE);
        Thread sender = new Thread(this::sendLoop, "sql-trace-events");
        sender.setDaemon(true);
        sender.start();
    }

    @Override
    public ServerHandshakeBuilder onWebsocketHandshakeReceivedAsServer(WebSocket connection, Draft draft, ClientHandshake request) throws InvalidDataException {
        String authorization = request.getFieldValue("Authorization");
        byte[] expected = ("Bearer " + token).getBytes(StandardCharsets.UTF_8);
        if (!"/sql-trace".equals(request.getResourceDescriptor())
            || !MessageDigest.isEqual(expected, authorization.getBytes(StandardCharsets.UTF_8))
            || !PROTOCOL.equals(request.getFieldValue("Sec-WebSocket-Protocol"))) {
            throw new InvalidDataException(1008, "SQL_TRACE_UNAUTHORIZED");
        }
        return super.onWebsocketHandshakeReceivedAsServer(connection, draft, request);
    }

    @Override public void onOpen(WebSocket connection, ClientHandshake handshake) {
        if (clients.size() >= 8) {
            connection.close(1013, "SQL_TRACE_CLIENT_LIMIT");
            return;
        }
        clients.put(connection, new Client());
        Map<String, Object> hello = message("hello");
        hello.put("sources", Bridge.sources());
        synchronized (historyLock) {
            hello.put("firstSeq", history.isEmpty() ? null : String.valueOf(history.peekFirst().seq));
            hello.put("lastSeq", String.valueOf(lastSequence));
        }
        send(connection, gson.toJson(hello));
    }

    @Override public void onClose(WebSocket connection, int code, String reason, boolean remote) {
        clients.remove(connection);
        if (clients.values().stream().noneMatch(c -> c.subscribed)) {
            Bridge.enabled(false);
            synchronized (historyLock) {
                history.clear(); historyBytes = 0;
                capturePaused = hadSubscriber;
            }
        }
    }

    @Override public void onMessage(WebSocket connection, ByteBuffer bytes) {
        if (bytes.remaining() > 4096) { connection.close(1009); return; }
        try {
            onMessage(connection, StandardCharsets.UTF_8.newDecoder().decode(bytes.asReadOnlyBuffer()).toString());
        } catch (CharacterCodingException error) {
            connection.close(1008, "SQL_TRACE_INVALID_UTF8");
        }
    }

    @Override public void onMessage(WebSocket connection, String text) {
        if (text.length() > 4096) { connection.close(1009); return; }
        try {
            JsonObject request = JsonParser.parseString(text).getAsJsonObject();
            String type = request.get("type").getAsString();
            Client client = clients.get(connection);
            if (client == null) return;
            if ("subscribe".equals(type) && request.get("protocolVersion").getAsInt() == 1) {
                boolean paused;
                synchronized (client) {
                    synchronized (historyLock) {
                        client.lastSent = request.has("afterSeq") && !request.get("afterSeq").isJsonNull()
                            ? request.get("afterSeq").getAsLong() : lastSequence;
                        paused = capturePaused;
                        hadSubscriber = true;
                    }
                    client.subscribed = true;
                }
                Bridge.enabled(true);
                Map<String, Object> subscribed = message("subscribed");
                subscribed.put("startSeq", String.valueOf(client.lastSent));
                send(connection, gson.toJson(subscribed));
                if (paused) {
                    Map<String, Object> gap = message("gap");
                    gap.put("reason", "capture-paused");
                    gap.put("droppedTotal", 0);
                    send(connection, gson.toJson(gap));
                }
            } else if ("ping".equals(type)) {
                Map<String, Object> heartbeat = message("heartbeat");
                Long watermark = Bridge.idleWatermark();
                heartbeat.put("lastSeq", watermark == null ? null : String.valueOf(watermark));
                send(connection, gson.toJson(heartbeat));
            } else if ("disconnect".equals(type)) {
                connection.close();
            } else if (!"ack".equals(type)) {
                connection.close(1008, "SQL_TRACE_INVALID_OPERATION");
            }
        } catch (RuntimeException e) {
            connection.close(1008, "SQL_TRACE_INVALID_MESSAGE");
        }
    }

    @Override public void onError(WebSocket connection, Exception error) {
        System.err.println("SQL_TRACE_TRANSPORT_ERROR type=" + error.getClass().getSimpleName());
    }

    @Override public void onStart() { started.countDown(); }

    private Map<String, Object> message(String type) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", type); data.put("protocolVersion", 1); data.put("sessionId", sessionId);
        return data;
    }

    private void sendLoop() {
        long heartbeat = System.nanoTime();
        while (!stopping) {
            Map<String, Object> event = Bridge.poll();
            if (event != null) {
                event.put("sessionId", sessionId);
                event.put("executionId", sessionId + ":" + event.get("seq"));
                byte[] payload = fit(event);
                int bytes = payload.length;
                synchronized (historyLock) {
                    lastSequence = Long.parseLong(String.valueOf(event.get("seq")));
                    if (bytes <= 256 * 1024) {
                        history.addLast(new Frame(lastSequence, payload, bytes));
                        historyBytes += bytes;
                        while (historyBytes > 1024 * 1024) historyBytes -= history.removeFirst().bytes;
                    }
                }
            } else {
                Long watermark = Bridge.idleWatermark();
                if (watermark != null) synchronized (historyLock) { lastSequence = Math.max(lastSequence, watermark); }
            }
            for (Map.Entry<WebSocket, Client> entry : clients.entrySet()) flush(entry.getKey(), entry.getValue());
            if (System.nanoTime() - heartbeat > TimeUnit.SECONDS.toNanos(10)) {
                for (Map.Entry<WebSocket, Client> entry : clients.entrySet()) {
                    if (entry.getKey().isOpen() && !entry.getKey().hasBufferedData()) {
                        send(entry.getKey(), gson.toJson(message("heartbeat")));
                        Map<String, Object> sources = message("source-info");
                        sources.put("sources", Bridge.sources());
                        send(entry.getKey(), gson.toJson(sources));
                    }
                }
                heartbeat = System.nanoTime();
            }
            if (event == null) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
    }

    private void flush(WebSocket connection, Client client) {
        synchronized (client) {
            if (!client.subscribed || !connection.isOpen() || connection.hasBufferedData()) return;
            java.util.List<Frame> frames;
            long watermark;
            synchronized (historyLock) {
                frames = new ArrayList<>();
                for (Frame frame : history) {
                    if (frame.seq > client.lastSent) frames.add(frame);
                    if (frames.size() >= 16) break;
                }
                watermark = lastSequence;
            }
            int sentBytes = 0;
            for (Frame frame : frames) {
                if (sentBytes > 0 && sentBytes + frame.bytes > 64 * 1024) break;
                if (frame.seq > client.lastSent + 1) {
                    client.dropped += frame.seq - client.lastSent - 1;
                    client.lastSent = frame.seq - 1;
                    reportGap(connection, client);
                }
                if (!send(connection, frame.payload)) return;
                client.lastSent = frame.seq;
                sentBytes += frame.bytes;
            }
            if (frames.isEmpty() && watermark > client.lastSent) {
                client.dropped += watermark - client.lastSent;
                client.lastSent = watermark;
                reportGap(connection, client);
            }
        }
    }

    private byte[] fit(Map<String, Object> event) {
        byte[] payload = gson.toJson(event).getBytes(StandardCharsets.UTF_8);
        while (payload.length > 256 * 1024) {
            event.put("captureTruncated", true);
            java.util.List<String> warnings = new ArrayList<>();
            Object oldWarnings = event.get("captureWarnings");
            if (oldWarnings instanceof Iterable) for (Object warning : (Iterable<?>) oldWarnings) warnings.add(String.valueOf(warning));
            if (!warnings.contains("执行事件超过256KiB，已截断")) warnings.add("执行事件超过256KiB，已截断");
            event.put("captureWarnings", warnings);
            Object batch = event.get("batch");
            Object parameters = event.get("parameters");
            if (batch instanceof java.util.List && !((java.util.List<?>) batch).isEmpty()) {
                java.util.List<?> items = (java.util.List<?>) batch;
                event.put("batch", new ArrayList<>(items.subList(0, items.size() / 2)));
            } else if (parameters instanceof java.util.List && !((java.util.List<?>) parameters).isEmpty()) {
                java.util.List<?> items = (java.util.List<?>) parameters;
                event.put("parameters", new ArrayList<>(items.subList(0, items.size() / 2)));
            } else {
                String sql = String.valueOf(event.get("sqlTemplate"));
                int end = sql.length() / 2;
                if (end > 0 && Character.isHighSurrogate(sql.charAt(end - 1))) end--;
                event.put("sqlTemplate", sql.substring(0, end));
            }
            payload = gson.toJson(event).getBytes(StandardCharsets.UTF_8);
        }
        return payload;
    }

    private void reportGap(WebSocket connection, Client client) {
        long count = client.dropped;
        if (count <= client.reported) return;
        Map<String, Object> gap = message("gap");
        gap.put("droppedTotal", count);
        send(connection, gson.toJson(gap));
        client.reported = count;
    }

    public void shutdown() {
        stopping = true;
        Bridge.enabled(false);
        for (WebSocket connection : clients.keySet()) {
            if (connection.isOpen()) send(connection, gson.toJson(message("session-ending")));
        }
        try { stop(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        if (descriptor != null) {
            try { Files.deleteIfExists(descriptor); } catch (IOException e) { System.err.println("SQL_TRACE_REGISTRY_CLEANUP_FAILED"); }
        }
    }

    private boolean send(WebSocket connection, String text) {
        return send(connection, text.getBytes(StandardCharsets.UTF_8));
    }

    private boolean send(WebSocket connection, byte[] bytes) {
        try {
            // OpenIDEA的宿主WebSocket只把二进制帧放入插件收件箱。
            connection.send(bytes);
            return true;
        } catch (WebsocketNotConnectedException ignored) {
            return false;
        }
    }

    private static final class Client {
        volatile boolean subscribed;
        long dropped;
        long reported;
        long lastSent;
    }

    private static final class Frame {
        final long seq;
        final byte[] payload;
        final int bytes;
        Frame(long seq, byte[] payload, int bytes) { this.seq = seq; this.payload = payload; this.bytes = bytes; }
    }
}
