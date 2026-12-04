package io.openidea.sql.fixture;

import com.alibaba.druid.pool.DruidDataSource;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.sql.*;
import java.util.Arrays;

public final class Main {
    public static void main(String[] args) throws Exception {
        Support.ready(args);
        if (args.length > 1 && args[1].equals("benchmark")) {
            Benchmark.run(Integer.parseInt(args[2]), Integer.parseInt(args[3]));
            return;
        }
        DataSource source = Support.dataSource();
        Support.setup(source);
        try (Connection c = source.getConnection()) {
            try (PreparedStatement p = c.prepareStatement("INSERT INTO sql_trace_probe(id,note,amount,enabled) VALUES(?,?,?,?)")) {
                p.setLong(1,7); p.setString(2,Support.NOTE); p.setBigDecimal(3,Support.AMOUNT); p.setBoolean(4,true);
                if (p.executeUpdate()!=1) throw new AssertionError("insert count");
            }
            try (PreparedStatement p = c.prepareStatement("SELECT note,amount FROM sql_trace_probe WHERE id=?")) {
                p.setLong(1,7);
                for (int i=0;i<2;i++) try (ResultSet r=p.executeQuery()) {
                    if (!r.next()) throw new AssertionError("missing row");
                    Support.verify(r.getString(1),r.getBigDecimal(2));
                }
                p.clearParameters();
                p.setLong(1,7);
                try (ResultSet r=p.executeQuery()) { if(!r.next()) throw new AssertionError("clear/rebind"); }
            }
            try (PreparedStatement p=c.prepareStatement("UPDATE sql_trace_probe SET enabled=? WHERE id=?")) {
                p.setBoolean(1,false); p.setLong(2,7);
                if(p.executeLargeUpdate()!=1) throw new AssertionError("large update");
            }
            try (PreparedStatement p=c.prepareStatement("INSERT INTO sql_trace_probe(id,note) VALUES(?,?)")) {
                p.setLong(1,8); p.setString(2,"batch-one"); p.addBatch();
                p.setLong(1,9); p.setString(2,"batch-two"); p.addBatch();
                if(p.executeBatch().length!=2) throw new AssertionError("batch count");
                p.clearBatch();
                p.setLong(1,10); p.setNull(2,Types.VARCHAR); p.addBatch();
                if(p.executeLargeBatch().length!=1) throw new AssertionError("large batch");
            }
            try (PreparedStatement p=c.prepareStatement("INSERT INTO sql_trace_probe(id,note) VALUES(?,?)")) {
                p.setLong(1,8); p.setString(2,"duplicate"); p.addBatch();
                try { p.executeBatch(); throw new AssertionError("expected batch failure"); }
                catch(BatchUpdateException expected) { }
            }
            try (PreparedStatement p=c.prepareStatement("SELECT '?' AS literal, ? AS bound /* ? */")) {
                p.setString(1,"quote ' 中文 \\ path");
                try(ResultSet r=p.executeQuery()) { if(!r.next() || !r.getString(2).equals("quote ' 中文 \\ path")) throw new AssertionError("quote result"); }
            }
            CountingStream stream=new CountingStream(new byte[]{1,2,3,4});
            try(PreparedStatement p=c.prepareStatement("SELECT ?")) {
                p.setBinaryStream(1,stream);
                try(ResultSet r=p.executeQuery()) { if(!r.next() || !Arrays.equals(r.getBytes(1),new byte[]{1,2,3,4})) throw new AssertionError("stream result"); }
            }
            System.out.println("FIXTURE_STREAM_BYTES="+stream.count);
            try(Statement s=c.createStatement()) {
                try { s.executeQuery("SELECT invalid_column FROM sql_trace_probe"); throw new AssertionError("expected query error"); }
                catch(SQLException expected) { }
                if(s.executeUpdate("DELETE FROM sql_trace_probe")!=4) throw new AssertionError("delete count");
            }
        }
        HikariConfig config=new HikariConfig();
        config.setJdbcUrl(Support.url()); config.setUsername(Support.user()); config.setPassword(""); config.setMaximumPoolSize(2);
        try(HikariDataSource pool=new HikariDataSource(config)) { poolQuery(pool); }
        try(DruidDataSource pool=new DruidDataSource()) {
            pool.setUrl(Support.url()); pool.setUsername(Support.user()); pool.setPassword(""); pool.setMaxActive(2);
            poolQuery(pool);
        }
        Support.done();
    }

    private static void poolQuery(DataSource source) throws Exception {
        try(Connection c=source.getConnection();PreparedStatement p=c.prepareStatement("SELECT ? AS pool_probe")) {
            p.setInt(1,73);
            try(ResultSet r=p.executeQuery()) { if(!r.next()||r.getInt(1)!=73) throw new AssertionError("pool query"); }
        }
    }

    private static final class CountingStream extends ByteArrayInputStream {
        int count;
        CountingStream(byte[] bytes) { super(bytes); }
        @Override public synchronized int read(byte[] b,int off,int len) { int n=super.read(b,off,len); if(n>0)count+=n; return n; }
        @Override public synchronized int read() { int n=super.read(); if(n>=0)count++; return n; }
    }
}
