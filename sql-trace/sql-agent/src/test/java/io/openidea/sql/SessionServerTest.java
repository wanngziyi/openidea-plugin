package io.openidea.sql;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class SessionServerTest {
    @Test void fittedEventsAreEncodedOnceAndRemainBoundedUtf8() throws Exception {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("sqlTemplate", new String(new char[100000]).replace('\0', '中'));
        event.put("parameters", java.util.Collections.emptyList());
        Method fit = SessionServer.class.getDeclaredMethod("fit", Map.class);
        fit.setAccessible(true);
        Object result = fit.invoke(new SessionServer(), event);
        assertTrue(result instanceof byte[]);
        byte[] bytes = (byte[]) result;
        assertTrue(bytes.length <= 256 * 1024);
        assertTrue(JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8))
            .getAsJsonObject().get("captureTruncated").getAsBoolean());
    }
}
