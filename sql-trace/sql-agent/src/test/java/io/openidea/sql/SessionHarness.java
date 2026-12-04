package io.openidea.sql;

import io.openidea.sql.bridge.Bridge;

public final class SessionHarness {
    public static void main(String[] args) throws Exception {
        SessionServer server = new SessionServer();
        server.startAndPublish();
        System.out.println("SQL_TRACE_TEST_SESSION_READY");
        Runtime.getRuntime().addShutdownHook(new Thread(server::shutdown));
        Object statement = new Object();
        Bridge.prepared(new Object(), statement, "SELECT ? AS id, ? AS note", "org.postgresql.jdbc.PgConnection", false);
        while (true) {
            Thread.sleep(1000);
            Bridge.parameter(statement, "setInt", new Object[]{1, 7});
            Bridge.parameter(statement, "setString", new Object[]{2, "本地链路验证"});
            Object context = Bridge.begin(statement, "executeQuery", new Object[0]);
            Bridge.end(context, null, null);
        }
    }
}
