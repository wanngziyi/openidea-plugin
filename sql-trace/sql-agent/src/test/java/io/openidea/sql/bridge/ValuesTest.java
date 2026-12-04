package io.openidea.sql.bridge;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.sql.Types;
import java.sql.JDBCType;
import java.sql.SQLType;
import org.postgresql.util.PGobject;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ValuesTest {
    @Test void explicitObjectConversionsAreNotAdvertisedAsComplete() {
        Map<String, Object> scaled = Values.parameter("setObject", new Object[]{1, new BigDecimal("1.239"), Types.NUMERIC, 2});
        assertEquals("unsupported", scaled.get("kind"));
        assertEquals("1.239", scaled.get("value"));
        assertEquals(2, scaled.get("scaleOrLength"));
        assertFalse(((java.util.List<?>) scaled.get("captureWarnings")).isEmpty());
        assertEquals("unsupported", Values.parameter("setObject", new Object[]{1, 7, Types.VARCHAR}).get("kind"));
        assertEquals("unsupported", Values.parameter("setObject", new Object[]{1, Long.MAX_VALUE, Types.INTEGER}).get("kind"));
    }
    @Test void unchangedObjectBindingsRemainSupported() {
        assertEquals("integer", Values.parameter("setObject", new Object[]{1, 7, Types.INTEGER}).get("kind"));
        assertEquals("string", Values.parameter("setObject", new Object[]{1, "text", Types.VARCHAR}).get("kind"));
        assertEquals("decimal", Values.parameter("setObject", new Object[]{1, new BigDecimal("1.239"), Types.NUMERIC}).get("kind"));
    }
    @Test void explicitOtherTypeDoesNotErasePostgresJsonbType() throws Exception {
        PGobject value = new PGobject();
        value.setType("jsonb"); value.setValue("{\"n\":1}");
        Map<String, Object> parameter = Values.parameter("setObject", new Object[]{1, value, Types.OTHER});
        assertEquals("json", parameter.get("kind"));
        assertEquals("jsonb", parameter.get("jdbcType"));
        assertEquals(Types.OTHER, parameter.get("targetJdbcType"));
    }
    @Test void standardJdbcTypeUsesTheSameSafeBindingRules() {
        Map<String, Object> parameter = Values.parameter("setObject", new Object[]{1, 7, JDBCType.INTEGER});
        assertEquals("integer", parameter.get("kind"));
        assertEquals(Types.INTEGER, parameter.get("targetJdbcType"));
        assertEquals("unsupported", Values.parameter("setObject",
            new Object[]{1, new BigDecimal("1.239"), JDBCType.NUMERIC, 2}).get("kind"));
    }
    @Test void customSqlTypeMethodsAreNeverInvoked() {
        SQLType type = new SQLType() {
            public String getName() { throw new AssertionError("must not call"); }
            public String getVendor() { throw new AssertionError("must not call"); }
            public Integer getVendorTypeNumber() { throw new AssertionError("must not call"); }
        };
        assertEquals("unsupported", Values.parameter("setObject", new Object[]{1, 7, type}).get("kind"));
    }
    @Test void preservesDecimalWithoutDoubleConversion() {
        Map<String, Object> p = Values.parameter("setBigDecimal", new Object[]{1, new BigDecimal("9007199254740993.12300")});
        assertEquals("decimal", p.get("kind"));
        assertEquals("9007199254740993.12300", p.get("value"));
    }
    @Test void doesNotReadStreamsOrUnknownObjects() {
        Object value = new Object() { @Override public String toString() { throw new AssertionError("must not call"); } };
        assertEquals("unsupported", Values.parameter("setObject",new Object[]{1,value}).get("kind"));
        java.io.InputStream stream = new java.io.InputStream() { @Override public int read() { throw new AssertionError("must not read"); } };
        assertEquals("stream", Values.parameter("setBinaryStream",new Object[]{1,stream}).get("kind"));
    }
    @Test void bytesAndStringsAreBounded() {
        assertEquals("00ff", Values.parameter("setBytes",new Object[]{1,new byte[]{0,(byte)255}}).get("value"));
        assertEquals(true, Values.parameter("setString",new Object[]{1,new String(new char[20000]).replace('\0','a')}).get("truncated"));
    }
    @Test void weakIdentityUsesIdentityNotEquals() {
        WeakIdentityMap<String> map = new WeakIdentityMap<>();
        Object a = new String("equal"), b = new String("equal");
        map.put(a,"a"); map.put(b,"b");
        assertEquals("a",map.get(a)); assertEquals("b",map.get(b));
    }
    @Test void collectedEntriesReleaseBudget() throws Exception {
        java.util.concurrent.atomic.AtomicInteger released=new java.util.concurrent.atomic.AtomicInteger();
        WeakIdentityMap<String> map=new WeakIdentityMap<>(value -> released.incrementAndGet());
        Object key=new Object(); map.put(key,"tracked");
        java.lang.reflect.Field field=WeakIdentityMap.class.getDeclaredField("entries"); field.setAccessible(true);
        java.util.Map<?,?> entries=(java.util.Map<?,?>)field.get(map);
        java.lang.ref.Reference<?> reference=(java.lang.ref.Reference<?>)entries.keySet().iterator().next();
        reference.clear(); reference.enqueue();
        assertEquals(0,map.size()); assertEquals(1,released.get());
    }
}
