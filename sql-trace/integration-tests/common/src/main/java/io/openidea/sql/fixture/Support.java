package io.openidea.sql.fixture;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Logger;

public final class Support {
    public static final String NOTE = "O'Brien 中文 ? FROM <script>probe</script>";
    public static final BigDecimal AMOUNT = new BigDecimal("9007199254740993.12345");
    public static String database;

    private Support() { }

    public static void ready(String[] args) throws Exception {
        database = args[0];
        if (!database.equals("mysql") && !database.equals("postgresql")) throw new IllegalArgumentException("unsupported fixture database");
        System.out.println("FIXTURE_READY pid=" + ProcessHandle.current().pid() + " database=" + database);
        System.out.flush();
        if (System.in.read() < 0) throw new IllegalStateException("fixture not started");
    }

    public static String url() {
        return database.equals("mysql")
            ? "jdbc:mysql://127.0.0.1:33306/sql_trace_it?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=UTF-8"
            : "jdbc:postgresql://127.0.0.1:35432/sql_trace_it";
    }

    public static String user() { return database.equals("mysql") ? "root" : "sql_trace_test"; }

    public static DataSource dataSource() { return new Source(); }

    public static void setup(DataSource source) throws Exception {
        try (Connection connection = source.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS sql_trace_probe (id BIGINT PRIMARY KEY, note VARCHAR(200), amount DECIMAL(30,5), enabled BOOLEAN)");
            statement.executeUpdate("DELETE FROM sql_trace_probe");
        }
    }

    public static void verify(String note, BigDecimal amount) {
        if (!NOTE.equals(note) || AMOUNT.compareTo(amount) != 0) throw new AssertionError("fixture result mismatch");
    }

    public static void done() throws Exception {
        System.out.println("FIXTURE_SUCCESS database=" + database);
        System.out.flush();
        System.in.read();
    }

    private static final class Source implements DataSource {
        @Override public Connection getConnection() throws SQLException { return DriverManager.getConnection(url(), user(), ""); }
        @Override public Connection getConnection(String user, String password) throws SQLException { return DriverManager.getConnection(url(), user, password); }
        @Override public PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(PrintWriter writer) { }
        @Override public void setLoginTimeout(int seconds) { }
        @Override public int getLoginTimeout() { return 0; }
        @Override public Logger getParentLogger() { return Logger.getLogger("sql-trace-fixture"); }
        @Override public <T> T unwrap(Class<T> type) throws SQLException {
            if (type.isInstance(this)) return type.cast(this);
            throw new SQLException("not a wrapper");
        }
        @Override public boolean isWrapperFor(Class<?> type) { return type.isInstance(this); }
    }
}
