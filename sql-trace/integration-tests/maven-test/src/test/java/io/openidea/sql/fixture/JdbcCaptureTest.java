package io.openidea.sql.fixture;

import org.junit.jupiter.api.Test;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import static org.junit.jupiter.api.Assertions.*;

class JdbcCaptureTest {
    @Test void jdbcInTheActualForkedJvm() throws Exception {
        String marker = System.getProperty("fixture.marker");
        org.junit.jupiter.api.Assumptions.assumeTrue(marker != null, "Run through the external Maven fork verifier");
        Path directory = Paths.get(marker);
        Files.createDirectories(directory);
        Files.write(directory.resolve("ready"), String.valueOf(ProcessHandle.current().pid()).getBytes(StandardCharsets.UTF_8));
        waitFor(directory.resolve("go"));
        assertTrue(ManagementFactory.getRuntimeMXBean().getInputArguments().stream().anyMatch(a -> a.contains("jacoco")), "JaCoCo was overwritten");
        assertTrue(ManagementFactory.getRuntimeMXBean().getInputArguments().stream().anyMatch(a -> a.contains("sql-agent")), "SQL agent is not in the test JVM");
        Support.database = System.getProperty("fixture.database", "mysql");
        try (Connection c = Support.dataSource().getConnection();
             PreparedStatement p = c.prepareStatement("SELECT ? AS maven_fork_probe")) {
            p.setString(1, "Maven fork 中文");
            try (ResultSet r = p.executeQuery()) { assertTrue(r.next()); assertEquals("Maven fork 中文", r.getString(1)); }
        }
        Files.write(directory.resolve("done"), new byte[]{1});
        waitFor(directory.resolve("release"));
    }

    private static void waitFor(Path path) throws Exception {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (!Files.exists(path)) {
            if (System.nanoTime() > deadline) throw new AssertionError("fixture handshake timeout");
            Thread.sleep(25);
        }
    }
}
