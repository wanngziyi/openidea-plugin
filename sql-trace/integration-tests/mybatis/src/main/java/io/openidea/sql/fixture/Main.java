package io.openidea.sql.fixture;

import org.apache.ibatis.annotations.*;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import javax.sql.DataSource;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

public final class Main {
    public interface ProbeMapper {
        @Insert("INSERT INTO sql_trace_probe(id,note,amount,enabled) VALUES(#{id},#{note,typeHandler=io.openidea.sql.fixture.Main$NoteHandler},#{amount},#{enabled})")
        int insert(Probe probe);
        @Select("SELECT id,note,amount,enabled FROM sql_trace_probe WHERE id=#{id}")
        @Results(id="probe",value={@Result(column="note",property="note",typeHandler=NoteHandler.class)})
        Probe select(@Param("id") Long id);
        @Select({"<script>SELECT id,note,amount,enabled FROM sql_trace_probe WHERE id IN",
            "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>",
            "<if test='enabled != null'>AND enabled=#{enabled}</if></script>"})
        @ResultMap("probe")
        List<Probe> dynamic(@Param("ids") List<Long> ids,@Param("enabled") Boolean enabled);
        @Update("UPDATE sql_trace_probe SET enabled=#{enabled} WHERE id=#{id}")
        int update(Probe probe);
        @Delete("DELETE FROM sql_trace_probe WHERE id=#{id}")
        int delete(@Param("id") Long id);
    }
    public static class NoteHandler extends BaseTypeHandler<String> {
        @Override public void setNonNullParameter(PreparedStatement p,int i,String value,JdbcType type) throws SQLException { p.setString(i,"ENC:"+value); }
        private String decode(String value) { return value!=null && value.startsWith("ENC:") ? value.substring(4) : value; }
        @Override public String getNullableResult(ResultSet r,String column) throws SQLException { return decode(r.getString(column)); }
        @Override public String getNullableResult(ResultSet r,int column) throws SQLException { return decode(r.getString(column)); }
        @Override public String getNullableResult(CallableStatement c,int column) throws SQLException { return decode(c.getString(column)); }
    }
    public static void main(String[] args) throws Exception {
        Support.ready(args);
        DataSource source=Support.dataSource(); Support.setup(source);
        Configuration configuration=new Configuration(new Environment("fixture",new JdbcTransactionFactory(),source));
        configuration.addMapper(ProbeMapper.class);
        SqlSessionFactory factory=new SqlSessionFactoryBuilder().build(configuration);
        try(SqlSession session=factory.openSession(true)) {
            ProbeMapper mapper=session.getMapper(ProbeMapper.class);
            Probe probe=Probe.fixture();
            if(mapper.insert(probe)!=1) throw new AssertionError("insert");
            Probe result=mapper.select(7L); Support.verify(result.getNote(),result.getAmount());
            if(mapper.select(7L)!=result) throw new AssertionError("first-level cache");
            if(mapper.dynamic(Arrays.asList(7L,8L),true).size()!=1) throw new AssertionError("dynamic foreach/if");
            probe.setEnabled(false);
            if(mapper.update(probe)!=1 || mapper.delete(7L)!=1) throw new AssertionError("update/delete");
        }
        Support.done();
    }
}
