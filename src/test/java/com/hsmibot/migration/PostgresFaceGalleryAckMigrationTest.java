package com.hsmibot.migration;

import com.hsmibot.support.PostgresMigrationCompatibility;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.sql.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/** Explicit disposable database only; retain schemas for inspection, never reset/repair/drop. */
@EnabledIfEnvironmentVariable(named="GALLERY_MIGRATION_TEST_URL",matches=".+")
class PostgresFaceGalleryAckMigrationTest {
    static String url(){return System.getenv("GALLERY_MIGRATION_TEST_URL");}
    static String user(){return System.getenv("GALLERY_MIGRATION_TEST_USERNAME");}
    static Connection connect() throws SQLException {return DriverManager.getConnection(url(),user(),"");}
    static Flyway flyway(String schema,String target){return Flyway.configure().dataSource(url(),user(),"")
        .schemas(schema).defaultSchema(schema).locations("filesystem:src/main/resources/db/migration")
        .target(target).cleanDisabled(true).load();}
    static String schema() throws Exception {
        try(var c=connect();var s=c.createStatement();var r=s.executeQuery("select current_database(),(select rolsuper from pg_roles where rolname=current_user)")){
            r.next();assertThat(r.getString(1)).matches("hsmibot_gallery_test_[a-z0-9_]+");assertThat(r.getBoolean(2)).isFalse();
        }
        String schema="gallery_"+UUID.randomUUID().toString().replace("-","");
        try(var c=connect();var s=c.createStatement()){s.execute("create schema "+schema);}
        PostgresMigrationCompatibility.prepare(url(),user(),"",schema);flyway(schema,"61").migrate();return schema;
    }
    static long number(Statement s,String sql)throws SQLException {try(var r=s.executeQuery(sql)){r.next();return r.getLong(1);}}
    static String state(Connection c,String schema)throws SQLException {try(var s=c.createStatement();var r=s.executeQuery("select state from "+schema+".face_gallery_sync_ack")){r.next();return r.getString(1);}}
    @Test void v62IsAdditiveAndAcknowledgementIsCommittedOnceAcrossConnections() throws Exception {
        String schema=schema();long robots;
        try(var c=connect();var s=c.createStatement()){robots=number(s,"select count(*) from "+schema+".robot");}
        var f=flyway(schema,"62");f.migrate();assertThat(f.validateWithResult().validationSuccessful).isTrue();
        try(var a=connect();var b=connect();var s=a.createStatement()) {
            assertThat(number(s,"select count(*) from "+schema+".robot")).isEqualTo(robots);
            long robot=number(s,"select robot_id from "+schema+".robot order by robot_id limit 1");
            long house=number(s,"select house_id from "+schema+".house order by house_id limit 1");
            s.execute("insert into "+schema+".face_gallery_sync_ack(robot_id,house_id,gallery_version,state,image_count,reported_at) values("
                +robot+","+house+",'"+"a".repeat(64)+"','IMAGES_READY',0,current_timestamp)");
            a.setAutoCommit(false);
            s.execute("update "+schema+".face_gallery_sync_ack set state='READY',model_fingerprint='"+"b".repeat(64)+"'");
            assertThat(state(b,schema)).isEqualTo("IMAGES_READY");a.commit();assertThat(state(b,schema)).isEqualTo("READY");
            s.execute("update "+schema+".face_gallery_sync_ack set state='ERROR'");a.rollback();
            assertThat(state(b,schema)).isEqualTo("READY");assertThat(number(s,"select count(*) from "+schema+".face_gallery_sync_ack")).isEqualTo(1);
        }
    }
    @Test void invalidReadyAndImageCountsAreRejectedByRealSchema() throws Exception {
        String schema=schema();flyway(schema,"62").migrate();
        try(var c=connect();var s=c.createStatement()) {
            long robot=number(s,"select robot_id from "+schema+".robot order by robot_id limit 1");
            long house=number(s,"select house_id from "+schema+".house order by house_id limit 1");
            String prefix="insert into "+schema+".face_gallery_sync_ack(robot_id,house_id,gallery_version,state,image_count,reported_at) values("
                +robot+","+house+",'"+"a".repeat(64)+"',";
            assertThatThrownBy(()->s.execute(prefix+"'READY',0,current_timestamp)")).isInstanceOf(SQLException.class).extracting(e->((SQLException)e).getSQLState()).isEqualTo("23514");
            assertThatThrownBy(()->s.execute(prefix+"'IMAGES_READY',-1,current_timestamp)")).isInstanceOf(SQLException.class).extracting(e->((SQLException)e).getSQLState()).isEqualTo("23514");
            assertThat(number(s,"select count(*) from "+schema+".face_gallery_sync_ack")).isZero();
        }
    }
}
