package io.openidea.sql.fixture;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.Map;

public final class Main {
    public static void main(String[] args) throws Exception {
        Support.ready(args);
        DataSource source=Support.dataSource();
        Support.setup(source);
        JdbcTemplate jdbc=new JdbcTemplate(source);
        if(jdbc.update("INSERT INTO sql_trace_probe(id,note,amount,enabled) VALUES(?,?,?,?)",7L,Support.NOTE,Support.AMOUNT,true)!=1) throw new AssertionError("insert");
        Map<String,Object> row=jdbc.queryForMap("SELECT note,amount FROM sql_trace_probe WHERE id=?",7L);
        Support.verify((String)row.get("note"),(BigDecimal)row.get("amount"));
        if(jdbc.update("UPDATE sql_trace_probe SET enabled=? WHERE id=?",false,7L)!=1) throw new AssertionError("update");
        if(jdbc.update("DELETE FROM sql_trace_probe WHERE id=?",7L)!=1) throw new AssertionError("delete");
        int[] counts=jdbc.batchUpdate("INSERT INTO sql_trace_probe(id,note) VALUES(?,?)",new BatchPreparedStatementSetter(){
            @Override public void setValues(java.sql.PreparedStatement p,int i)throws java.sql.SQLException { p.setLong(1,8+i);p.setString(2,"jdbc template batch "+i); }
            @Override public int getBatchSize(){return 2;}
        });
        if(counts.length!=2)throw new AssertionError("jdbc template batch");
        jdbc.update("DELETE FROM sql_trace_probe");
        Support.done();
    }
}
