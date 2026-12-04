package io.openidea.sql.fixture;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.injector.DefaultSqlInjector;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import javax.sql.DataSource;
import java.math.BigDecimal;

public final class Main {
    @TableName("sql_trace_probe")
    public static class Model {
        @TableId(type=IdType.INPUT) private Long id;
        private String note; private BigDecimal amount; private Boolean enabled;
        public Long getId(){return id;} public void setId(Long value){id=value;}
        public String getNote(){return note;} public void setNote(String value){note=value;}
        public BigDecimal getAmount(){return amount;} public void setAmount(BigDecimal value){amount=value;}
        public Boolean getEnabled(){return enabled;} public void setEnabled(Boolean value){enabled=value;}
    }
    public interface ProbeMapper extends BaseMapper<Model> { }

    public static void main(String[] args) throws Exception {
        Support.ready(args);
        DataSource source=Support.dataSource(); Support.setup(source);
        MybatisConfiguration configuration=new MybatisConfiguration();
        configuration.setEnvironment(new Environment("fixture",new JdbcTransactionFactory(),source));
        GlobalConfig global=new GlobalConfig().setSqlInjector(new DefaultSqlInjector()).setDbConfig(new GlobalConfig.DbConfig().setIdType(IdType.INPUT));
        GlobalConfigUtils.setGlobalConfig(configuration,global);
        MybatisPlusInterceptor pagination=new MybatisPlusInterceptor();
        pagination.addInnerInterceptor(new PaginationInnerInterceptor(Support.database.equals("mysql") ? DbType.MYSQL : DbType.POSTGRE_SQL));
        configuration.addInterceptor(pagination);
        configuration.addMapper(ProbeMapper.class);
        SqlSessionFactory factory=new MybatisSqlSessionFactoryBuilder().build(configuration);
        try(SqlSession session=factory.openSession(true)) {
            ProbeMapper mapper=session.getMapper(ProbeMapper.class);
            Model model=new Model(); model.id=7L; model.note=Support.NOTE; model.amount=Support.AMOUNT; model.enabled=true;
            if(mapper.insert(model)!=1) throw new AssertionError("insert");
            Model selected=mapper.selectById(7L); Support.verify(selected.note,selected.amount);
            if(mapper.selectPage(new Page<Model>(1,1),new QueryWrapper<Model>().eq("id",7L)).getRecords().size()!=1) throw new AssertionError("pagination");
            model.enabled=false;
            if(mapper.updateById(model)!=1 || mapper.deleteById(7L)!=1) throw new AssertionError("update/delete");
        }
        Support.done();
    }
}
