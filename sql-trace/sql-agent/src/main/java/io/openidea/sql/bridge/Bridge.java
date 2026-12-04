package io.openidea.sql.bridge;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

public final class Bridge {
    private static final Object STATE_LOCK = new Object();
    private static final Object QUEUE_LOCK = new Object();
    private static final WeakIdentityMap<State> STATES = new WeakIdentityMap<>(Bridge::releaseState);
    private static final WeakIdentityMap<Map<String, Object>> CONNECTIONS = new WeakIdentityMap<>();
    private static final Map<String, Map<String, Object>> SOURCES = new LinkedHashMap<>();
    private static final Deque<Queued> QUEUE = new ArrayDeque<>();
    private static final ThreadLocal<Integer> DEPTH = new ThreadLocal<>();
    private static final AtomicLong STATEMENT_IDS = new AtomicLong();
    private static volatile boolean enabled;
    private static long stateBytes;
    private static long queueBytes;
    private static long sequence;
    private static long dropped;
    private static final int STATE_BUDGET = 2 * 1024 * 1024;
    private static final int QUEUE_BUDGET = 1024 * 1024;

    private Bridge() { }

    public static void connected(Object connection, String origin) {
        source(connection, origin, origin.startsWith("org.postgresql.") ? "postgresql" : "mysql");
    }

    public static void enabled(boolean value) {
        enabled = value;
        if (!value) {
            synchronized (STATE_LOCK) {
                for (State state : STATES.values()) {
                    state.parameters.clear();
                    state.batch.clear();
                    state.warnings.removeIf(warning -> !warning.startsWith("SQL模板"));
                }
                stateBytes = 0;
                for (State state : STATES.values()) stateBytes += size(state.sql);
            }
            synchronized (QUEUE_LOCK) {
                dropped += QUEUE.size();
                QUEUE.clear();
                queueBytes = 0;
            }
        }
    }

    public static void prepared(Object connection, Object statement, Object sql, String origin, boolean callable) {
        if (statement == null) return;
        String database = origin.startsWith("org.postgresql.") ? "postgresql" : "mysql";
        Map<String, Object> source = source(connection, origin, database);
        Boolean mode = null;
        if ("mysql".equals(database)) mode = mysqlMode(connection);
        else {
            try { mode = (Boolean) connection.getClass().getMethod("getStandardConformingStrings").invoke(connection); }
            catch (ReflectiveOperationException ignored) { }
        }
        synchronized (STATE_LOCK) {
            if (STATES.get(statement) != null) return;
            if (STATES.size() >= 4096) {
                STATES.clear();
                stateBytes = 0;
            }
            String template = sql instanceof String ? (String) sql : "";
            State state = new State();
            state.id = String.valueOf(STATEMENT_IDS.incrementAndGet());
            state.database = database;
            state.source = source;
            state.sql = limit(template, 65536);
            if (stateBytes + size(state.sql) > STATE_BUDGET) {
                state.sql = "";
                state.warnings.add("SQL模板预算不足");
            }
            stateBytes += size(state.sql);
            state.callable = callable;
            if (template.length() > state.sql.length()) state.warnings.add("SQL模板已截断");
            state.noBackslash = mode;
            STATES.put(statement, state);
        }
    }

    private static Boolean mysqlMode(Object connection) {
        try {
            Object session = connection.getClass().getMethod("getSession").invoke(connection);
            Object server = session.getClass().getMethod("getServerSession").invoke(session);
            return (Boolean) server.getClass().getMethod("isNoBackslashEscapesSet").invoke(server);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private static Map<String, Object> source(Object connection, String origin, String database) {
        Map<String, Object> cached;
        synchronized (STATE_LOCK) { cached = CONNECTIONS.get(connection); }
        if (cached != null) return cached;
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("database", database); info.put("driverClass", origin);
        info.put("driverVersion", connection.getClass().getPackage() == null ? null : connection.getClass().getPackage().getImplementationVersion());
        try {
            String raw = (String) connection.getClass().getMethod("getURL").invoke(connection);
            URI url = URI.create(raw.substring(5).split("\\?", 2)[0]);
            String name = (String) connection.getClass().getMethod(database.equals("mysql") ? "getDatabase" : "getCatalog").invoke(connection);
            info.put("host", url.getHost());
            info.put("port", url.getPort() < 0 ? database.equals("mysql") ? 3306 : 5432 : url.getPort());
            info.put("databaseName", name);
        } catch (ReflectiveOperationException | IllegalArgumentException ignored) { }
        synchronized (STATE_LOCK) {
            CONNECTIONS.put(connection, info);
            if (SOURCES.size() < 32) SOURCES.put(info.toString(), info);
        }
        return info;
    }

    public static List<Map<String, Object>> sources() {
        synchronized (STATE_LOCK) { return new ArrayList<>(SOURCES.values()); }
    }

    public static void parameter(Object statement, String setter, Object[] args) {
        if (!enabled || args.length < 2 || !(args[0] instanceof Integer)) return;
        int index = (Integer) args[0];
        if (index < 1 || index > 1024) return;
        Map<String, Object> value = Values.parameter(setter, args);
        synchronized (STATE_LOCK) {
            if (!enabled) return;
            State state = STATES.get(statement);
            if (state == null) return;
            int bytes = size(value);
            Map<String, Object> old = state.parameters.get(index);
            if (stateBytes - size(old) + bytes > STATE_BUDGET) {
                state.parameters.remove(index);
                stateBytes -= size(old);
                state.warnings.add("参数快照预算不足");
                return;
            }
            stateBytes += bytes - size(old);
            state.parameters.put(index, value);
        }
    }

    public static void clearParameters(Object statement) {
        synchronized (STATE_LOCK) {
            State state = STATES.get(statement);
            if (state == null) return;
            for (Map<String, Object> p : state.parameters.values()) stateBytes -= size(p);
            state.parameters.clear();
        }
    }

    public static void addBatch(Object statement, Object sql) {
        if (!enabled) return;
        synchronized (STATE_LOCK) {
            State state = STATES.get(statement);
            if (state == null) return;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sqlTemplate", sql instanceof String ? limit((String) sql, 65536) : state.sql);
            if (sql instanceof String && ((String) sql).length() > ((String) item.get("sqlTemplate")).length())
                item.put("captureTruncated", true);
            item.put("parameters", sql instanceof String ? Collections.emptyList() : new ArrayList<>(state.parameters.values()));
            int bytes = size(item);
            if (state.batch.size() >= 2048 || stateBytes + bytes > STATE_BUDGET) {
                state.warnings.add("批处理快照已截断");
                return;
            }
            state.batch.add(item);
            stateBytes += bytes;
        }
    }

    public static void clearBatch(Object statement) {
        synchronized (STATE_LOCK) {
            State state = STATES.get(statement);
            if (state == null) return;
            for (Map<String, Object> item : state.batch) stateBytes -= size(item);
            state.batch.clear();
        }
    }

    public static void closed(Object statement) {
        synchronized (STATE_LOCK) {
            State state = STATES.remove(statement);
            if (state == null) return;
            releaseState(state);
        }
    }

    private static void releaseState(State state) {
        stateBytes -= size(state.sql);
        for (Map<String, Object> p : state.parameters.values()) stateBytes -= size(p);
        for (Map<String, Object> item : state.batch) stateBytes -= size(item);
    }

    public static Object begin(Object statement, String method, Object[] args) {
        Integer depth = DEPTH.get();
        int previous = depth == null ? 0 : depth;
        DEPTH.set(previous + 1);
        if (previous != 0 || !enabled) return null;
        Capture capture = new Capture();
        capture.statement = statement;
        capture.startedAt = Instant.now();
        capture.nanoTime = System.nanoTime();
        capture.threadId = String.valueOf(Thread.currentThread().getId());
        capture.batchCall = method.contains("Batch");
        capture.operation = capture.batchCall ? "batch" : method.contains("Query") ? "query" : method.contains("Update") ? "update" : "execute";
        synchronized (STATE_LOCK) {
            State state = STATES.get(statement);
            capture.statementId = state == null ? "unknown" : state.id;
            capture.database = state == null ? (statement.getClass().getName().startsWith("org.postgresql.") ? "postgresql" : "mysql") : state.database;
            capture.sql = args.length > 0 && args[0] instanceof String ? limit((String) args[0], 65536) : state == null ? "" : state.sql;
            capture.parameters = args.length > 0 && args[0] instanceof String || state == null ? Collections.emptyList() : new ArrayList<>(state.parameters.values());
            capture.batch = state == null ? Collections.emptyList() : new ArrayList<>(state.batch);
            capture.warnings = state == null ? new ArrayList<>(Collections.singletonList("Statement模板未捕获")) : new ArrayList<>(state.warnings);
            if (args.length > 0 && args[0] instanceof String && ((String) args[0]).length() > capture.sql.length()) {
                capture.truncated = true;
                capture.warnings.add("SQL模板已截断");
            }
            if (capture.batchCall && capture.batch.stream().anyMatch(item -> Boolean.TRUE.equals(item.get("captureTruncated")))) {
                capture.truncated = true;
                capture.warnings.add("批处理SQL模板已截断");
            }
            capture.noBackslash = state == null ? null : state.noBackslash;
            capture.source = state == null ? null : state.source;
            if (state != null && state.callable) {
                capture.operation = "callable";
                capture.warnings.add("存储过程内部SQL和OUT参数不属于完整还原范围");
            }
        }
        return capture;
    }

    public static void end(Object context, Object result, Throwable error) {
        Integer depth = DEPTH.get();
        if (depth == null || depth <= 1) DEPTH.remove(); else DEPTH.set(depth - 1);
        if (!(context instanceof Capture)) return;
        Capture capture = (Capture) context;
        long duration = System.nanoTime() - capture.nanoTime;
        if (capture.batchCall) clearBatch(capture.statement);
        if (!enabled) return;
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "sql-execution");
        event.put("protocolVersion", 1);
        event.put("statementId", capture.statementId);
        event.put("database", capture.database);
        event.put("source", capture.source);
        event.put("operation", capture.operation);
        event.put("startedAt", capture.startedAt);
        event.put("durationNanos", String.valueOf(duration));
        event.put("threadId", capture.threadId);
        event.put("sqlTemplate", capture.sql);
        event.put("parameters", capture.parameters);
        event.put("outcome", error == null ? "success" : "error");
        event.put("noBackslashEscapes", capture.noBackslash);
        event.put("captureWarnings", capture.warnings);
        if (capture.truncated) event.put("captureTruncated", true);
        if (result instanceof Integer || result instanceof Long) event.put("affectedRows", result.toString());
        if (error != null) {
            Map<String, Object> failure = new LinkedHashMap<>();
            failure.put("type", error.getClass().getName());
            failure.put("message", limit(error.getMessage(), 2048));
            if (isSqlType(error, "java.sql.SQLException")) {
                try {
                    failure.put("sqlState", error.getClass().getMethod("getSQLState").invoke(error));
                    failure.put("vendorCode", error.getClass().getMethod("getErrorCode").invoke(error));
                } catch (ReflectiveOperationException ignored) { }
            }
            event.put("error", failure);
        }
        if (capture.batchCall) {
            Object counts = result;
            if (error != null && isSqlType(error, "java.sql.BatchUpdateException")) {
                try { counts = error.getClass().getMethod("getLargeUpdateCounts").invoke(error); }
                catch (ReflectiveOperationException ignored) { }
            }
            List<Map<String, Object>> batch = new ArrayList<>();
            for (int i = 0; i < capture.batch.size(); i++) {
                Map<String, Object> item = new LinkedHashMap<>(capture.batch.get(i));
                if (counts instanceof int[] && i < ((int[]) counts).length) item.put("result", String.valueOf(((int[]) counts)[i]));
                if (counts instanceof long[] && i < ((long[]) counts).length) item.put("result", String.valueOf(((long[]) counts)[i]));
                batch.add(item);
            }
            event.put("batch", batch);
        }
        synchronized (QUEUE_LOCK) {
            long seq = ++sequence;
            event.put("seq", String.valueOf(seq));
            int bytes = size(event);
            if (bytes > QUEUE_BUDGET) {
                event.put("parameters", Collections.emptyList());
                event.put("batch", Collections.emptyList());
                event.put("captureTruncated", true);
                capture.warnings.add("执行事件超过队列预算，参数和批次已省略");
                bytes = size(event);
            }
            if (queueBytes + bytes > QUEUE_BUDGET) {
                dropped++;
                return;
            }
            queueBytes += bytes;
            QUEUE.addLast(new Queued(event, bytes));
        }
    }

    public static Map<String, Object> poll() {
        Queued queued;
        synchronized (QUEUE_LOCK) {
            queued = QUEUE.pollFirst();
            if (queued == null) return null;
            queueBytes -= queued.bytes;
        }
        // 时间格式化不占用业务线程或队列锁，执行时刻仍在begin中采集。
        queued.event.put("startedAt", ((Instant) queued.event.get("startedAt")).toString());
        return queued.event;
    }

    public static long dropped() { synchronized (QUEUE_LOCK) { return dropped; } }

    private static boolean isSqlType(Throwable error, String name) {
        for (Class<?> type = error.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().equals(name)) return true;
        }
        return false;
    }

    public static Long idleWatermark() {
        synchronized (QUEUE_LOCK) {
            return QUEUE.isEmpty() ? sequence : null;
        }
    }

    private static int size(Object value) {
        if (value == null) return 0;
        if (value instanceof String) return 32 + ((String) value).length() * 3;
        if (value instanceof Map) {
            int total = 64;
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) total += size(entry.getKey()) + size(entry.getValue());
            return total;
        }
        if (value instanceof Iterable) {
            int total = 32;
            for (Object item : (Iterable<?>) value) total += size(item);
            return total;
        }
        return 32;
    }

    private static String limit(String text, int length) {
        if (text == null) return null;
        if (text.length() <= length) return text;
        int end = Character.isHighSurrogate(text.charAt(length - 1)) ? length - 1 : length;
        return text.substring(0, end);
    }

    private static final class State {
        String id;
        String database;
        String sql;
        boolean callable;
        Boolean noBackslash;
        Map<String, Object> source;
        final Map<Integer, Map<String, Object>> parameters = new TreeMap<>();
        final List<Map<String, Object>> batch = new ArrayList<>();
        final Set<String> warnings = new LinkedHashSet<>();
    }

    private static final class Capture {
        Object statement;
        String statementId;
        String database;
        String operation;
        Instant startedAt;
        long nanoTime;
        String threadId;
        String sql;
        Boolean noBackslash;
        Map<String, Object> source;
        boolean batchCall;
        boolean truncated;
        List<Map<String, Object>> parameters;
        List<Map<String, Object>> batch;
        List<String> warnings;
    }

    private static final class Queued {
        final Map<String, Object> event;
        final int bytes;
        Queued(Map<String, Object> event, int bytes) { this.event = event; this.bytes = bytes; }
    }
}
