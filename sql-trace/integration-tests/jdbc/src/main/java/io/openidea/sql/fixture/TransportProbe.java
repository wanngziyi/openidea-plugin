package io.openidea.sql.fixture;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.concurrent.locks.LockSupport;

public final class TransportProbe {
    public static void main(String[] args) throws Exception {
        Support.database = args[0];
        System.out.println("TRANSPORT_READY pid=" + ProcessHandle.current().pid());
        System.out.flush();
        try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
             Connection c = Support.dataSource().getConnection();
             PreparedStatement p = c.prepareStatement("SELECT ? AS transport_probe")) {
            long value = 0;
            String command;
            while ((command = input.readLine()) != null && !command.equals("EXIT")) {
                String[] parts = command.split(" ");
                if (!parts[0].equals("QUERY")) throw new AssertionError("unknown test command");
                int count = Integer.parseInt(parts[1]);
                int rate = parts.length > 2 ? Integer.parseInt(parts[2]) : 1000;
                long start = System.nanoTime();
                for (int i = 0; i < count; i++) {
                    long delay = start + i * (1_000_000_000L / rate) - System.nanoTime();
                    if (delay > 0) LockSupport.parkNanos(delay);
                    p.setLong(1, ++value);
                    try (ResultSet r = p.executeQuery()) {
                        if (!r.next() || r.getLong(1) != value) throw new AssertionError("transport query result");
                    }
                }
                System.out.println("TRANSPORT_DONE value=" + value);
                System.out.flush();
            }
        }
    }
}
