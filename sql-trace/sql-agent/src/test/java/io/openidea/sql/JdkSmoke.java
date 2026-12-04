package io.openidea.sql;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

public final class JdkSmoke {
    public static void main(String[] args) throws Exception {
        String db = args[0];
        String url = db.equals("mysql")
            ? "jdbc:mysql://127.0.0.1:33306/sql_trace_it?useSSL=false&allowPublicKeyRetrieval=true"
            : "jdbc:postgresql://127.0.0.1:35432/sql_trace_it";
        System.out.println("FIXTURE_READY");
        System.out.flush();
        if (System.in.read() < 0) throw new AssertionError("not started");
        try (Connection connection = DriverManager.getConnection(url, db.equals("mysql") ? "root" : "sql_trace_test", "");
             PreparedStatement statement = connection.prepareStatement("SELECT ? AS jdk_smoke")) {
            statement.setString(1, "JDK 中文 O'Brien");
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next() || !result.getString(1).equals("JDK 中文 O'Brien")) throw new AssertionError("result");
            }
        }
        System.out.println("FIXTURE_SUCCESS");
        System.out.flush();
        System.in.read();
    }
}
