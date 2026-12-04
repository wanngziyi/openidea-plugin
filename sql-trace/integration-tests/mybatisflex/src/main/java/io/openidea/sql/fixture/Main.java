package io.openidea.sql.fixture;

import com.mybatisflex.core.BaseMapper;
import com.mybatisflex.core.MybatisFlexBootstrap;
import com.mybatisflex.core.query.QueryWrapper;
import java.util.Arrays;
import javax.sql.DataSource;

public final class Main {
    public interface ProbeMapper extends BaseMapper<Model> { }

    public static void main(String[] args) throws Exception {
        Support.ready(args);
        DataSource source=Support.dataSource(); Support.setup(source);
        MybatisFlexBootstrap bootstrap=MybatisFlexBootstrap.getInstance().setDataSource(source).addMapper(ProbeMapper.class).start();
        ProbeMapper mapper=bootstrap.getMapper(ProbeMapper.class);
        Model model=new Model(); model.setId(7L); model.setNote(Support.NOTE); model.setAmount(Support.AMOUNT); model.setEnabled(true);
        if(mapper.insert(model)!=1) throw new AssertionError("insert");
        Model selected=mapper.selectOneById(7L); Support.verify(selected.getNote(),selected.getAmount());
        if(mapper.paginate(1,1,QueryWrapper.create().where("id = ?",7L)).getRecords().size()!=1) throw new AssertionError("pagination/query wrapper");
        model.setEnabled(false);
        if(mapper.update(model)!=1 || mapper.deleteById(7L)!=1) throw new AssertionError("update/delete");
        Model first=new Model(); first.setId(8L); first.setNote("flex batch one");
        Model second=new Model(); second.setId(9L); second.setNote("flex batch two");
        if(mapper.insertBatch(Arrays.asList(first,second))!=2) throw new AssertionError("flex batch");
        mapper.deleteById(8L); mapper.deleteById(9L);
        Support.done();
    }
}
