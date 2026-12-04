package io.openidea.sql.fixture;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import javax.sql.DataSource;
import java.math.BigDecimal;

public final class Main {
    @Entity @Table(name="sql_trace_probe")
    public static class Model {
        @Id public Long id;
        public String note;
        @Column(precision=30,scale=5) public BigDecimal amount;
        public Boolean enabled;
    }
    public static void main(String[] args) throws Exception {
        Support.ready(args);
        DataSource source=Support.dataSource(); Support.setup(source);
        Configuration configuration=new Configuration().addAnnotatedClass(Model.class);
        configuration.getProperties().put("hibernate.connection.datasource",source);
        configuration.setProperty("hibernate.hbm2ddl.auto","none");
        configuration.setProperty("hibernate.show_sql","false");
        configuration.setProperty("hibernate.jdbc.batch_size","10");
        try(SessionFactory factory=configuration.buildSessionFactory()) {
            try(Session session=factory.openSession()) {
                session.beginTransaction();
                Model model=new Model(); model.id=7L; model.note=Support.NOTE; model.amount=Support.AMOUNT; model.enabled=true;
                session.persist(model); session.getTransaction().commit();
            }
            try(Session session=factory.openSession()) {
                Model model=session.get(Model.class,7L);
                Support.verify(model.note,model.amount);
                if(session.get(Model.class,7L)!=model) throw new AssertionError("first-level cache");
            }
            try(Session session=factory.openSession()) {
                session.beginTransaction(); Model model=session.get(Model.class,7L); model.enabled=false; session.getTransaction().commit();
            }
            try(Session session=factory.openSession()) {
                session.beginTransaction(); session.remove(session.get(Model.class,7L)); session.getTransaction().commit();
            }
        }
        Support.done();
    }
}
