package io.openidea.sql.fixture;

import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import tk.mybatis.mapper.mapperhelper.MapperHelper;
import tk.mybatis.mapper.entity.Example;
import javax.persistence.Id;
import javax.persistence.Table;
import javax.sql.DataSource;
import java.math.BigDecimal;

public final class Main {
    @Table(name="sql_trace_probe")
    public static class Model {
        @Id private Long id;
        private String note; private BigDecimal amount; private Boolean enabled;
        public Long getId(){return id;} public void setId(Long value){id=value;}
        public String getNote(){return note;} public void setNote(String value){note=value;}
        public BigDecimal getAmount(){return amount;} public void setAmount(BigDecimal value){amount=value;}
        public Boolean getEnabled(){return enabled;} public void setEnabled(Boolean value){enabled=value;}
    }
    public interface ProbeMapper extends tk.mybatis.mapper.common.Mapper<Model> { }

    public static void main(String[] args) throws Exception {
        Support.ready(args);
        DataSource source=Support.dataSource(); Support.setup(source);
        Configuration configuration=new Configuration(new Environment("fixture",new JdbcTransactionFactory(),source));
        MapperHelper helper=new MapperHelper();
        helper.registerMapper(tk.mybatis.mapper.common.Mapper.class);
        configuration.addMapper(ProbeMapper.class);
        helper.processConfiguration(configuration);
        SqlSessionFactory factory=new SqlSessionFactoryBuilder().build(configuration);
        try(SqlSession session=factory.openSession(true)) {
            ProbeMapper mapper=session.getMapper(ProbeMapper.class);
            Model model=new Model(); model.id=7L; model.note=Support.NOTE; model.amount=Support.AMOUNT; model.enabled=true;
            if(mapper.insert(model)!=1) throw new AssertionError("insert");
            Model selected=mapper.selectByPrimaryKey(7L); Support.verify(selected.note,selected.amount);
            Example example=new Example(Model.class);
            example.createCriteria().andEqualTo("id",7L);
            if(mapper.selectByExample(example).size()!=1) throw new AssertionError("dynamic example");
            model.enabled=false;
            if(mapper.updateByPrimaryKey(model)!=1 || mapper.deleteByPrimaryKey(7L)!=1) throw new AssertionError("update/delete");
        }
        Support.done();
    }
}
