package io.openidea.sql.bridge;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class BridgeTest {
    @Test void directSqlTruncationIsReportedPerExecution() {
        Object s = statement();
        String sql = "SELECT 1" + new String(new char[70000]).replace('\0', ' ');
        Object context = Bridge.begin(s, "executeQuery", new Object[]{sql});
        Bridge.end(context, null, null);
        Map<String, Object> event = Bridge.poll();
        assertEquals(65536, ((String) event.get("sqlTemplate")).length());
        assertEquals(true, event.get("captureTruncated"));
        assertFalse(((List<?>) event.get("captureWarnings")).isEmpty());
        context = Bridge.begin(s, "executeQuery", new Object[]{"SELECT 1"});
        Bridge.end(context, null, null);
        event = Bridge.poll();
        assertNotEquals(true, event.get("captureTruncated"));
        assertTrue(((List<?>) event.get("captureWarnings")).isEmpty());
    }
    @Test void eachTruncatedBatchSqlKeepsItsOwnFlag() {
        Object s = statement();
        Bridge.addBatch(s, "SELECT 1" + new String(new char[70000]).replace('\0', ' '));
        Object context = Bridge.begin(s, "executeBatch", new Object[0]);
        Bridge.end(context, new int[]{1}, null);
        Map<String, Object> event = Bridge.poll();
        Map<?, ?> item = (Map<?, ?>) ((List<?>) event.get("batch")).get(0);
        assertEquals(true, item.get("captureTruncated"));
        assertEquals(true, event.get("captureTruncated"));
        Bridge.addBatch(s, "SELECT 2");
        context = Bridge.begin(s, "executeBatch", new Object[0]);
        Bridge.end(context, new int[]{1}, null);
        assertNotEquals(true, Bridge.poll().get("captureTruncated"));
    }
    @BeforeEach void enable() { Bridge.enabled(false); Bridge.enabled(true); }
    @AfterEach void disable() { Bridge.enabled(false); }
    private Object statement() {
        Object s = new Object();
        Bridge.prepared(new Object(),s,"SELECT ?", "org.postgresql.jdbc.PgConnection",false);
        return s;
    }
    private Map<String,Object> execute(Object s) {
        Object token=Bridge.begin(s,"executeQuery",new Object[0]);
        Bridge.end(token,null,null);
        return Bridge.poll();
    }
    @Test void backgroundConsumerKeepsTheOriginalExecutionTimestamp() throws InterruptedException {
        Object s=statement();
        Instant before=Instant.now();
        Object context=Bridge.begin(s,"executeQuery",new Object[0]);
        Bridge.end(context,null,null);
        Instant after=Instant.now();
        AtomicReference<Map<String,Object>> received=new AtomicReference<>();
        Thread consumer=new Thread(() -> received.set(Bridge.poll()));
        consumer.start(); consumer.join();
        Object value=received.get().get("startedAt");
        assertTrue(value instanceof String);
        Instant captured=Instant.parse((String)value);
        assertFalse(captured.isBefore(before));
        assertFalse(captured.isAfter(after));
    }
    @SuppressWarnings("unchecked")
    @Test void repeatedExecutionAndClear() {
        Object s=statement();
        Bridge.parameter(s,"setInt",new Object[]{1,7});
        Map<String,Object> first=execute(s), second=execute(s);
        assertEquals(first.get("parameters"),second.get("parameters"));
        Bridge.clearParameters(s);
        assertTrue(((List<?>)execute(s).get("parameters")).isEmpty());
    }
    @SuppressWarnings("unchecked")
    @Test void snapshotsAreNotMutatedByLaterSetters() {
        Object s=statement();
        Bridge.parameter(s,"setString",new Object[]{1,"first"});
        Object token=Bridge.begin(s,"executeQuery",new Object[0]);
        Bridge.parameter(s,"setString",new Object[]{1,"second"});
        Bridge.end(token,null,null);
        Map<String,Object> event=Bridge.poll();
        assertEquals("first",((List<Map<String,Object>>)event.get("parameters")).get(0).get("value"));
    }
    @SuppressWarnings("unchecked")
    @Test void batchKeepsEachParameterGroupAndCounts() {
        Object s=statement();
        Bridge.parameter(s,"setInt",new Object[]{1,1}); Bridge.addBatch(s,null);
        Bridge.parameter(s,"setInt",new Object[]{1,2}); Bridge.addBatch(s,null);
        Object token=Bridge.begin(s,"executeBatch",new Object[0]); Bridge.end(token,new int[]{1,-2},null);
        List<Map<String,Object>> batch=(List<Map<String,Object>>)Bridge.poll().get("batch");
        assertEquals(2,batch.size()); assertEquals("-2",batch.get(1).get("result"));
        assertEquals("1",((List<Map<String,Object>>)batch.get(0).get("parameters")).get(0).get("value"));
    }
    @Test void nestedDriverCallsCreateOneEventAndExceptionIdentityIsNotChanged() {
        Object s=statement();
        Object outer=Bridge.begin(s,"execute",new Object[0]);
        Object inner=Bridge.begin(s,"executeQuery",new Object[0]);
        SQLException error=new SQLException("fixture failure","42000",1);
        Bridge.end(inner,null,error); Bridge.end(outer,null,error);
        Map<String,Object> event=Bridge.poll();
        assertEquals("error",event.get("outcome"));
        assertEquals("42000",((Map<?,?>)event.get("error")).get("sqlState"));
        assertNull(Bridge.poll());
        assertEquals("42000",error.getSQLState());
    }
    @Test void noParameterRetentionBeforeConsent() {
        Object s=statement(); Bridge.enabled(false);
        Bridge.parameter(s,"setString",new Object[]{1,"not retained"});
        Bridge.enabled(true);
        assertTrue(((List<?>)execute(s).get("parameters")).isEmpty());
    }
}
