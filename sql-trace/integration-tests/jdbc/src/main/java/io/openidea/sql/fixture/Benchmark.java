package io.openidea.sql.fixture;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

final class Benchmark {
    static void run(int rate, int count) throws Exception {
        try (Connection connection = Support.dataSource().getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT ? AS benchmark")) {
            statement.setInt(1, 7);
            for (int i = 0; i < 200; i++) query(statement);
            long[] durations = new long[count];
            String measurementStartedAt = Instant.now().toString();
            long start = System.nanoTime();
            long interval = 1_000_000_000L / rate;
            for (int i = 0; i < count; i++) {
                long scheduled = start + i * interval;
                long wait = scheduled - System.nanoTime();
                if (wait > 0) LockSupport.parkNanos(wait);
                long before = System.nanoTime();
                query(statement);
                durations[i] = System.nanoTime() - before;
            }
            long elapsed = System.nanoTime() - start;
            String measurementEndedAt = Instant.now().toString();
            Arrays.sort(durations);
            System.out.println("BENCHMARK_RESULT={\"rate\":" + rate + ",\"count\":" + count
                + ",\"p50Nanos\":" + durations[count / 2] + ",\"p95Nanos\":"
                + durations[(int) (count * .95)] + ",\"elapsedNanos\":" + elapsed
                + ",\"measurementStartedAt\":\"" + measurementStartedAt
                + "\",\"measurementEndedAt\":\"" + measurementEndedAt + "\"}");
        }
        Support.done();
    }

    private static void query(PreparedStatement statement) throws Exception {
        try (ResultSet result = statement.executeQuery()) {
            if (!result.next() || result.getInt(1) != 7) throw new AssertionError("benchmark result");
        }
    }
}
