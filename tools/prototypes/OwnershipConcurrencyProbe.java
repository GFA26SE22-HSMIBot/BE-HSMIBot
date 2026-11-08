// Disposable prototype only. Connects exclusively to a freshly initialized local test cluster.
import java.sql.*;
import java.util.concurrent.*;

public class OwnershipConcurrencyProbe {
  static final String URL="jdbc:postgresql://127.0.0.1:57984/prototype_only";
  static Connection connect() throws SQLException {var c=DriverManager.getConnection(URL,"lab","");c.setAutoCommit(false);return c;}
  static void exec(Connection c,String sql) throws SQLException {try(var s=c.createStatement()){s.execute(sql);}}
  static String value(Connection c,String sql) throws SQLException {try(var s=c.createStatement();var r=s.executeQuery(sql)){r.next();return r.getString(1);}}
  static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
  static void blocked(Future<?> f) throws Exception {try{f.get(300,TimeUnit.MILLISECONDS);throw new AssertionError("expected waiting transaction");}catch(TimeoutException expected){}}
  public static void main(String[] args) throws Exception {
    var pool=Executors.newFixedThreadPool(2);
    try(var admin=connect()){
      check("prototype_only".equals(value(admin,"select current_database()")),"wrong database");
      exec(admin,"insert into proto.event(id,robot_id) values (3,30),(4,40),(5,50),(6,60),(7,70),(8,80),(9,90)");
      exec(admin,"insert into proto.media values (3,3),(4,4),(5,5),(6,6),(7,7),(8,8),(9,9)");
      exec(admin,"insert into proto.quota values(2,10000,0),(3,10000,0)");admin.commit();
      // Admission holds the shared transaction lock; writer cannot inspect the ledger until commit.
      try(var a=connect();var b=connect()){
        exec(a,"set role proto_runtime");exec(b,"set role proto_runtime");
        check("t".equals(value(a,"select proto.admit(3,30,1003)")),"admission failed");
        var started=new CountDownLatch(1);
        var writer=pool.submit(()->{started.countDown();String v=value(b,"select proto.set_robot(3,31)");b.commit();return v;});
        check(started.await(5,TimeUnit.SECONDS),"writer not started");blocked(writer);a.commit();
        check("f".equals(writer.get(5,TimeUnit.SECONDS)),"writer should reject");
      }
      check("30:1:1".equals(value(admin,"select (select robot_id from proto.event where id=3)||':'||(select count(*) from proto.operation where media_id=3)||':'||(select count(*) from proto.reservation where operation_id=1003)")),"bad admission-first state");admin.commit();
      try(var runtime=connect()){
        exec(runtime,"set role proto_runtime");
        try{exec(runtime,"update proto.event set robot_id=99 where id=3");throw new AssertionError("direct UPDATE succeeded");}
        catch(SQLException e){check("42501".equals(e.getSQLState()),"unexpected permission SQLSTATE "+e.getSQLState());runtime.rollback();}
      }
      // Writer holds first; admission reads new ownership after waiting.
      try(var a=connect();var b=connect()){
        exec(a,"set role proto_runtime");exec(b,"set role proto_runtime");
        check("t".equals(value(a,"select proto.set_robot(4,41)")),"writer failed");
        var started=new CountDownLatch(1);
        var admission=pool.submit(()->{started.countDown();String v=value(b,"select proto.admit(4,40,1004)");b.commit();return v;});
        check(started.await(5,TimeUnit.SECONDS),"admission not started");blocked(admission);a.commit();
        check("f".equals(admission.get(5,TimeUnit.SECONDS)),"stale admission accepted");
      }
      check("41:0:0".equals(value(admin,"select (select robot_id from proto.event where id=4)||':'||(select count(*) from proto.operation where media_id=4)||':'||(select count(*) from proto.reservation where operation_id=1004)")),"bad writer-first state");admin.commit();
      // A lock timeout must roll back and a bounded retry after release must apply once.
      try(var a=connect();var b=connect()){
        exec(a,"select pg_advisory_xact_lock(874231001)");exec(b,"set role proto_runtime");exec(b,"set local lock_timeout='200ms'");
        try{value(b,"select proto.admit(5,50,1005)");throw new AssertionError("expected timeout");}
        catch(SQLException e){check("55P03".equals(e.getSQLState()),"unexpected SQLSTATE "+e.getSQLState());b.rollback();}
        a.commit();exec(b,"set role proto_runtime");check("t".equals(value(b,"select proto.admit(5,50,1005)")),"retry failed");b.commit();
      }
      check("1:1:100".equals(value(admin,"select (select count(*) from proto.operation where media_id=5)||':'||(select count(*) from proto.reservation where operation_id=1005)||':'||(select coalesce(sum(bytes),0) from proto.reservation where operation_id=1005)")),"bad retry accounting");admin.commit();
      check("300:300".equals(value(admin,"select reserved_bytes||':'||(select sum(bytes) from proto.reservation) from proto.quota where id=1")),"quota counter mismatch");admin.commit();
      var startWriters=new CountDownLatch(1);
      Callable<String> writer1=()->writeEvent(startWriters,6,61);
      Callable<String> writer2=()->writeEvent(startWriters,7,71);
      var w1=pool.submit(writer1);var w2=pool.submit(writer2);startWriters.countDown();
      check("t".equals(w1.get(5,TimeUnit.SECONDS)) && "t".equals(w2.get(5,TimeUnit.SECONDS)),"same-house writer failed");
      check("61:71:1:1".equals(value(admin,"select (select robot_id from proto.event where id=6)||':'||(select robot_id from proto.event where id=7)||':'||(select house_id from proto.event where id=6)||':'||(select house_id from proto.event where id=7)")),"same-house writer state mismatch");admin.commit();
      var startPairs=new CountDownLatch(1);
      var pair1=pool.submit(()->writePair(startPairs,6,7,111));var pair2=pool.submit(()->writePair(startPairs,7,6,222));startPairs.countDown();
      check("t".equals(pair1.get(5,TimeUnit.SECONDS)) && "t".equals(pair2.get(5,TimeUnit.SECONDS)),"overlapping pair writer failed");
      String pair=value(admin,"select (select robot_id from proto.event where id=6)||':'||(select robot_id from proto.event where id=7)");
      check("111:111".equals(pair)||"222:222".equals(pair),"partial pair mutation: "+pair);admin.commit();
      // Construct an unrelated two-key cycle to verify SQLSTATE/rollback, not the production lock graph.
      exec(admin,"create table proto.deadlock_probe(id integer primary key)");admin.commit();
      var ready=new CountDownLatch(2);var proceed=new CountDownLatch(1);
      Callable<String> left=()->deadlock(ready,proceed,8101,8102,1);
      Callable<String> right=()->deadlock(ready,proceed,8102,8101,2);
      var l=pool.submit(left);var r=pool.submit(right);check(ready.await(5,TimeUnit.SECONDS),"deadlock setup timeout");proceed.countDown();
      String lo=l.get(10,TimeUnit.SECONDS),ro=r.get(10,TimeUnit.SECONDS);var outcomes=java.util.Set.of(lo,ro);
      check(outcomes.equals(java.util.Set.of("40P01","COMMITTED")),"unexpected deadlock outcomes "+outcomes);
      check("1".equals(value(admin,"select count(*) from proto.deadlock_probe")),"deadlock victim side effect persisted");admin.commit();
      int victim="40P01".equals(lo)?1:2;
      check("0:0:0".equals(value(admin,"select (select count(*) from proto.operation where id="+(2000+victim)+")||':'||(select count(*) from proto.reservation where operation_id="+(2000+victim)+")||':'||(select reserved_bytes from proto.quota where id="+(1+victim)+")")),"victim ledger survived rollback");admin.commit();
      try(var retry=connect()){applyLedger(retry,victim);exec(retry,"insert into proto.deadlock_probe values ("+victim+")");retry.commit();}
      check("2".equals(value(admin,"select count(*) from proto.deadlock_probe")),"bounded retry duplicated or lost effect");
      check("300:300".equals(value(admin,"select reserved_bytes||':'||(select sum(bytes) from proto.reservation where account_id=1) from proto.quota where id=1")),"quota changed during deadlock probe");
      check("2:2:200:200".equals(value(admin,"select (select count(*) from proto.operation where id in (2001,2002))||':'||(select count(*) from proto.reservation where operation_id in (2001,2002))||':'||(select sum(reserved_bytes) from proto.quota where id in (2,3))||':'||(select sum(bytes) from proto.reservation where account_id in (2,3))")),"deadlock retry ledger mismatch");admin.commit();
      // Synthetic deferred constraint trigger locks House only when pending row changes commit.
      exec(admin,"create table proto.trigger_probe(id integer primary key, house_id bigint references proto.house(id), marker integer)");
      exec(admin,"insert into proto.trigger_probe values(1,1,0)");
      exec(admin,"create function proto.test_deferred_house() returns trigger language plpgsql as $$ begin perform 1 from proto.house where id=new.house_id for update; return null; end $$");
      exec(admin,"create constraint trigger test_deferred_house after update on proto.trigger_probe deferrable initially deferred for each row execute function proto.test_deferred_house()");admin.commit();
      try(var holder=connect();var updater=connect()){
        exec(holder,"select id from proto.house where id=1 for update");
        exec(updater,"set local lock_timeout='200ms'");exec(updater,"update proto.trigger_probe set marker=1 where id=1");
        try{updater.commit();throw new AssertionError("expected deferred trigger timeout");}
        catch(SQLException e){check("55P03".equals(e.getSQLState()),"unexpected deferred SQLSTATE "+e.getSQLState());updater.rollback();}
        holder.commit();
      }
      check("0".equals(value(admin,"select marker from proto.trigger_probe where id=1")),"deferred-trigger rollback failed");admin.commit();
      filesystemProbe(admin);
      System.out.println("PASS: two-order admission, same-house writers, quota, 42501, 55P03 and 40P01 retry (synthetic schema)");
    } finally {pool.shutdownNow();}
  }
  static void filesystemProbe(Connection db) throws Exception {
    var root=java.nio.file.Files.createTempDirectory("hsmibot-prototype-");
    var staging=root.resolve("staging.part");var object=root.resolve("object");
    try {
      byte[] bytes=new byte[]{1,2,3};java.nio.file.Files.write(staging,bytes);
      java.nio.file.Files.createLink(object,staging);
      exec(db,"insert into proto.deadlock_probe values (3)");db.rollback();
      check(java.util.Arrays.equals(bytes,java.nio.file.Files.readAllBytes(staging)),"rollback lost staging");
      check(java.util.Arrays.equals(bytes,java.nio.file.Files.readAllBytes(object)),"rollback lost canonical");
      try{java.nio.file.Files.createLink(object,staging);throw new AssertionError("overwrite allowed");}
      catch(java.nio.file.FileAlreadyExistsException expected){}
      exec(db,"insert into proto.deadlock_probe values (3)");db.commit();
      java.nio.file.Files.delete(staging);
      check(java.util.Arrays.equals(bytes,java.nio.file.Files.readAllBytes(object)),"cleanup removed canonical");
    }finally{java.nio.file.Files.deleteIfExists(staging);java.nio.file.Files.deleteIfExists(object);java.nio.file.Files.deleteIfExists(root);}
  }
  static String writeEvent(CountDownLatch start,long event,long robot) throws Exception {
    try(var c=connect()){exec(c,"set role proto_runtime");if(!start.await(5,TimeUnit.SECONDS))throw new IllegalStateException("start timeout");
      String result=value(c,"select proto.set_robot("+event+","+robot+")");c.commit();return result;}
  }
  static String writePair(CountDownLatch start,long a,long b,long robot) throws Exception {
    try(var c=connect()){exec(c,"set role proto_runtime");if(!start.await(5,TimeUnit.SECONDS))throw new IllegalStateException("start timeout");
      String result=value(c,"select proto.set_pair("+a+","+b+","+robot+")");c.commit();return result;}
  }
  static String deadlock(CountDownLatch ready,CountDownLatch proceed,long first,long second,int id) throws Exception {
    try(var c=connect()){
      try {
        exec(c,"set local deadlock_timeout='100ms'");exec(c,"select pg_advisory_xact_lock("+first+")");
        exec(c,"insert into proto.deadlock_probe values ("+id+")");applyLedger(c,id);ready.countDown();
        if(!proceed.await(5,TimeUnit.SECONDS))throw new IllegalStateException("barrier timeout");
        exec(c,"select pg_advisory_xact_lock("+second+")");c.commit();return "COMMITTED";
      } catch(SQLException e){c.rollback();return e.getSQLState();}
    }
  }
  static void applyLedger(Connection c,int id) throws SQLException {
    exec(c,"update proto.quota set reserved_bytes=reserved_bytes+100 where id="+(1+id));
    exec(c,"insert into proto.operation values("+(2000+id)+","+(7+id)+",'RECEIVING')");
    exec(c,"insert into proto.reservation(operation_id,bytes,account_id) values("+(2000+id)+",100,"+(1+id)+")");
  }
}
