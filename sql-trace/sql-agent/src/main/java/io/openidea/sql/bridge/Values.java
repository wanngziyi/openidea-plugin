package io.openidea.sql.bridge;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URL;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.util.Calendar;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

final class Values {
    private static final int MAX_TEXT = 16384;

    static Map<String, Object> parameter(String setter, Object[] args) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("index", ((Number) args[0]).intValue());
        p.put("setter", setter);
        Object value = args.length > 1 ? args[1] : null;
        p.put("kind", "unsupported");
        p.put("value", null);
        if ("setNull".equals(setter)) {
            p.put("kind", "null");
            p.put("jdbcType", value);
            return p;
        }
        if (value == null) {
            p.put("kind", "null");
        } else if (value instanceof String || value instanceof Character || value instanceof URL) {
            text(p, "string", String.valueOf(value));
        } else if (value instanceof Boolean) {
            p.put("kind", "boolean"); p.put("value", value);
        } else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long || value instanceof BigInteger) {
            text(p, "integer", value.toString());
        } else if (value instanceof BigDecimal || value instanceof Float || value instanceof Double) {
            text(p, "decimal", value.toString());
        } else if (value instanceof byte[]) {
            byte[] bytes = (byte[]) value;
            int length = Math.min(bytes.length, MAX_TEXT / 2);
            char[] hex = new char[length * 2];
            char[] digits = "0123456789abcdef".toCharArray();
            for (int i = 0; i < length; i++) {
                hex[i * 2] = digits[(bytes[i] & 0xff) >>> 4];
                hex[i * 2 + 1] = digits[bytes[i] & 15];
            }
            text(p, "bytes", new String(hex));
            if (length != bytes.length) p.put("truncated", true);
        } else if (value instanceof java.util.Date && (
            value.getClass().getName().equals("java.sql.Timestamp")
                || value.getClass().getName().equals("java.sql.Date")
                || value.getClass().getName().equals("java.sql.Time"))) {
            String name = value.getClass().getName();
            String kind = name.equals("java.sql.Timestamp") ? "timestamp" : name.equals("java.sql.Date") ? "date" : "time";
            // JDK9起java.sql由平台类加载器加载，bootstrap辅助层不能直接链接这些类型。
            text(p, kind, ((java.util.Date) value).clone().toString());
        } else if (value instanceof LocalDate) {
            text(p, "date", value.toString());
        } else if (value instanceof LocalTime || value instanceof OffsetTime) {
            text(p, "time", value.toString());
        } else if (value instanceof LocalDateTime || value instanceof OffsetDateTime) {
            text(p, "timestamp", value.toString());
        } else if (value instanceof UUID) {
            text(p, "uuid", value.toString());
        } else if (value.getClass().getName().equals("org.postgresql.util.PGobject")) {
            try {
                String type = (String) value.getClass().getMethod("getType").invoke(value);
                String content = (String) value.getClass().getMethod("getValue").invoke(value);
                if ("json".equals(type) || "jsonb".equals(type)) {
                    text(p, "json", content);
                    p.put("jdbcType", type);
                }
            } catch (ReflectiveOperationException ignored) { }
        } else if (value instanceof java.io.InputStream || value instanceof java.io.Reader) {
            p.put("kind", "stream");
        }
        if (args.length > 2 && args[2] instanceof Calendar) {
            p.put("timezone", ((Calendar) args[2]).getTimeZone().getID());
        } else if (setter.equals("setObject") && args.length > 2) {
            Object targetType = args[2];
            if (targetType != null && targetType.getClass().getName().equals("java.sql.JDBCType")) {
                try { targetType = targetType.getClass().getMethod("getVendorTypeNumber").invoke(targetType); }
                catch (ReflectiveOperationException ignored) { }
            }
            if (targetType instanceof Integer) {
                p.put("targetJdbcType", targetType);
                if (!p.containsKey("jdbcType")) p.put("jdbcType", targetType);
            }
            if (args.length > 3 && args[3] instanceof Integer) p.put("scaleOrLength", args[3]);
            if (!(targetType instanceof Integer) || !unchangedObjectBinding(value, (String) p.get("kind"), (Integer) targetType, args.length > 3)) {
                p.put("kind", "unsupported");
                p.put("captureWarnings", Collections.singletonList("setObject目标JDBC类型或精度转换未验证"));
            }
        }
        return p;
    }

    private static boolean unchangedObjectBinding(Object value, String kind, int type, boolean hasScale) {
        if ("null".equals(kind)) return true;
        switch (type) {
            case Types.BIT:
            case Types.BOOLEAN:
                return value instanceof Boolean;
            case Types.TINYINT:
                return value instanceof Byte;
            case Types.SMALLINT:
                return value instanceof Byte || value instanceof Short;
            case Types.INTEGER:
                return value instanceof Byte || value instanceof Short || value instanceof Integer;
            case Types.BIGINT:
                return value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long;
            case Types.REAL:
                return value instanceof Float;
            case Types.FLOAT:
            case Types.DOUBLE:
                return value instanceof Double;
            case Types.NUMERIC:
            case Types.DECIMAL:
                return value instanceof BigDecimal && !hasScale;
            case Types.CHAR:
            case Types.VARCHAR:
            case Types.LONGVARCHAR:
            case Types.NCHAR:
            case Types.NVARCHAR:
            case Types.LONGNVARCHAR:
                return value instanceof String;
            case Types.OTHER:
                return "json".equals(kind);
            default:
                return false;
        }
    }

    private static void text(Map<String, Object> p, String kind, String text) {
        p.put("kind", kind);
        if (text == null) {
            p.put("kind", "null");
            p.put("value", null);
            return;
        }
        int end = Math.min(text.length(), MAX_TEXT);
        if (end > 0 && end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        p.put("value", text.substring(0, end));
        if (end < text.length()) p.put("truncated", true);
    }
}
