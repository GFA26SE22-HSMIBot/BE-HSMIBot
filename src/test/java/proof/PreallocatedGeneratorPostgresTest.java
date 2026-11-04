package proof;

import jakarta.persistence.*;
import org.hibernate.annotations.GenericGenerator;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.id.IdentifierGenerator;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.sql.DriverManager;
import java.util.concurrent.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** Test-only mapping; never registered as an application entity. */
@EnabledIfEnvironmentVariable(named="ISOLATED_SCHEMA_TEST_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/flyway_full_test")
class PreallocatedGeneratorPostgresTest {
    @Entity(name="PreallocatedMediaProof") @Table(name="media")
    public static class ProofMedia {
        @Id @GeneratedValue(generator="proof-id") @GenericGenerator(name="proof-id",type=AssignedGenerator.class)
        @Column(name="media_id") Long id;
        @Column(name="file_name") String name;
    }
    public static class AssignedGenerator implements IdentifierGenerator {
        @Override public boolean allowAssignedIdentifiers(){return true;}
        @Override public Object generate(SharedSessionContractImplementor session,Object object){
            Long id=((ProofMedia)object).id;
            if(id==null)throw new IllegalArgumentException("ID must be allocated before the transaction");
            return id;
        }
    }
    @Test void customGeneratorPersistsPreallocatedIdAndRollsBack() throws Exception {
        String url=System.getenv("ISOLATED_SCHEMA_TEST_URL");
        long id;
        try(var connection=DriverManager.getConnection(url,"lab","");var statement=connection.createStatement();var rs=statement.executeQuery("select nextval(pg_get_serial_sequence('media','media_id'))")){rs.next();id=rs.getLong(1);}
        var registry=new StandardServiceRegistryBuilder().applySetting("hibernate.connection.driver_class","org.postgresql.Driver")
            .applySetting("hibernate.connection.url",url).applySetting("hibernate.connection.username","lab")
            .applySetting("hibernate.connection.password","").applySetting("hibernate.hbm2ddl.auto","validate").build();
        try(var factory=new MetadataSources(registry).addAnnotatedClass(ProofMedia.class).buildMetadata().buildSessionFactory();var session=factory.openSession()){
            var tx=session.beginTransaction();var row=new ProofMedia();row.id=id;row.name="generator-proof";
            session.persist(row);session.flush();session.clear();
            assertThat(session.find(ProofMedia.class,id).name).isEqualTo("generator-proof");tx.rollback();
        }finally{StandardServiceRegistryBuilder.destroy(registry);}
        try(var connection=DriverManager.getConnection(url,"lab","");var statement=connection.prepareStatement("select count(*) from media where media_id=?")){statement.setLong(1,id);try(var rs=statement.executeQuery()){rs.next();assertThat(rs.getLong(1)).isZero();}}
    }
    @Test void concurrentNextvalAllocationsAreDistinct() throws Exception {
        String url=System.getenv("ISOLATED_SCHEMA_TEST_URL");var pool=Executors.newFixedThreadPool(4);
        try{
            var futures=new ArrayList<Future<List<Long>>>();
            for(int n=0;n<4;n++)futures.add(pool.submit(()->{var ids=new ArrayList<Long>();try(var c=DriverManager.getConnection(url,"lab","");var s=c.createStatement()){
                for(int i=0;i<20;i++)try(var rs=s.executeQuery("select nextval(pg_get_serial_sequence('media','media_id'))")){rs.next();ids.add(rs.getLong(1));}
            }return ids;}));
            var all=new ArrayList<Long>();for(var future:futures)all.addAll(future.get(20,TimeUnit.SECONDS));
            assertThat(all).hasSize(80).doesNotHaveDuplicates();
        }finally{pool.shutdownNow();}
    }
}
