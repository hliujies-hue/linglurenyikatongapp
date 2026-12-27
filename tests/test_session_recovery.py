"""Execute the production recovery methods with deterministic storage/network doubles.

This compiles methods copied directly from TerminalRuntime, not a reimplementation.
It does not certify Android lifecycle, SQLite encryption, HTTP or the face SDK.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source_file = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalRuntime.java"
source = source_file.read_text(encoding="utf-8")
methods = source[source.index("    private long renewAt;"):source.index('    private volatile String algorithmStallReason')]
harness = r'''
import java.util.*;
import java.util.concurrent.Executor;
import com.lingluren.yikatong.terminal.TerminalEndpointPolicy;
public class SessionRecoveryTest {
 static class SystemClock{static long elapsed;static long elapsedRealtime(){return elapsed;}}
 interface Done { void done(String error); }
 static class JSONObject {
  final Map<String,String> data=new HashMap<>();
  JSONObject reference;
  JSONObject put(String k,JSONObject value){check("originalSession".equals(k),"wrong reference key");reference=value;return this;}
  long getLong(String key){return Long.parseLong(getString(key));}
  long optLong(String key){return data.containsKey(key)?getLong(key):0;}
  JSONObject put(String k,String v){data.put(k,v);return this;}
  String optString(String k){return data.getOrDefault(k,"");}
  String getString(String k){if(!data.containsKey(k))throw new IllegalStateException(k);return data.get(k);}
 }
 static class TerminalProtocol {
  static JSONObject ref(JSONObject s){return new JSONObject().put("sessionId",s.getString("sessionId")).put("generation",s.getString("generation"));}
 }
 static class PlatformClient {
  static String verifiedId,verifiedGeneration;static int retired;
  static Exception failure; static String returnedUser="staff",returnedToken="new-token";static int requests;
  String credential="old-token";
  final String origin;
  PlatformClient(String origin){this.origin=TerminalEndpointPolicy.requestOrigin(origin);}
  static class ApiException extends Exception {int status;ApiException(int s){super("HTTP "+s);status=s;}}
  JSONObject request(String path,JSONObject body)throws Exception {
   requests++;if(failure!=null)throw failure;
   if("/api/terminal/login/renew".equals(path)){
    check(body.reference==null&&"original".equals(body.optString("sessionId"))&&body.optLong("generation")==3&&"proof".equals(body.optString("loginGrant")),"bound request");
    return new JSONObject().put("username",returnedUser).put("accessToken",returnedToken).put("seconds","3600")
      .put("verifiedSessionId",verifiedId).put("verifiedGeneration",verifiedGeneration);
   }
   check(body.reference!=null&&"original".equals(body.reference.getString("sessionId"))&&body.reference.getLong("generation")==3,"missing original reference");
   JSONObject reply=new JSONObject().put("username",returnedUser).put("accessToken",returnedToken);
   if(verifiedId!=null)reply.put("verifiedSessionId",verifiedId).put("verifiedGeneration",verifiedGeneration);
   return reply;
  }
  void token(String token){credential=token;}
  void logout(){credential="";retired++;}
 }
 static class Store {
  JSONObject current;boolean failSave;int writes;
  void updateAccessToken(String id,String token,String account){
   if(failSave)throw new IllegalStateException("disk failure");
   if(current==null||!id.equals(current.getString("sessionId")))throw new IllegalStateException("changed");
   writes++;current.put("accessToken",token).put("username",account);
  }
  void updateAccessToken(String id,String token,String account,String key){
   updateAccessToken(id,token,account);current.put("loginGrant",key);
  }
  JSONObject active(){return current;}
 }
 final ArrayDeque<Runnable> jobs=new ArrayDeque<>();final Executor actor=jobs::add;
 final Executor configWorker=jobs::add;
 final Store store=new Store();JSONObject session;PlatformClient client=new PlatformClient("https://example.test");
 boolean signingIn,ready,platformSynced,loginExpired,paused,restoringRecords;long nextTick=99;int syncFailures=3,ticks;
 String lastSyncError="expired",lastStatus="";String completion="not-called";boolean callbackBusy;
 SessionRecoveryTest(){session=new JSONObject().put("sessionId","original").put("generation","3").put("username","staff").put("origin","https://example.test").put("accessToken","old-token").put("state","ACTIVE").put("lastSequence","7");store.current=session;}
 void pauseCamera(){paused=true;}void emit(String s){lastStatus=s;}
 void complete(Done done,String error){if(done!=null)done.done(error);}
 String safe(Throwable e){return e.getMessage();}
 void tick(){if(signingIn||loginExpired)return;ticks++;}
 void finish(){while(!jobs.isEmpty())jobs.remove().run();}
 Done callback(){return e->{completion=e;callbackBusy=signingIn;};}
 // PRODUCTION METHODS
 __METHODS__
 static void check(boolean condition,String reason){if(!condition)throw new AssertionError(reason);}
 static SessionRecoveryTest fresh(){PlatformClient.failure=null;PlatformClient.requests=0;PlatformClient.returnedUser="staff";PlatformClient.returnedToken="new-token";PlatformClient.verifiedId="original";PlatformClient.verifiedGeneration="3";PlatformClient.retired=0;return new SessionRecoveryTest();}
 public static void main(String[] args)throws Exception {
  JSONObject key=new JSONObject().put("key","proof").put("seconds","3600");
  SessionRecoveryTest auto=fresh();
  auto.rememberLogin(key);auto.rememberLogin(key);
  auto.renewLoginIfNeeded();check(auto.store.writes==1&&PlatformClient.requests==0,"enroll once per login");
  SystemClock.elapsed=3300000L;
  auto.ready=true;auto.platformSynced=true;
  auto.renewLoginIfNeeded();
  check(PlatformClient.requests==1&&!auto.ready&&!auto.platformSynced&&PlatformClient.retired==0,"renew before expiry, heartbeat required");
  check("new-token".equals(auto.client.credential)&&auto.session.getLong("lastSequence")==7,"login rotated without touching records");
  auto.renewAt=0;auto.markLoginExpired(new PlatformClient.ApiException(401));
  check(!auto.loginExpired&&auto.renewalDue&&auto.paused,"cold expired login can recover while paused");
  PlatformClient.failure=new PlatformClient.ApiException(503);
  try{auto.renewLoginIfNeeded();throw new AssertionError("transient failure ignored");}catch(PlatformClient.ApiException expected){}
  check(auto.renewalDue&&!auto.loginExpired,"connection failure must not discard login");
  PlatformClient.failure=null;auto.renewLoginIfNeeded();
  check(!auto.renewalDue&&!auto.loginExpired&&PlatformClient.requests==3,"lost response retried");
  for(String blocked:new String[]{"revoked","generation","account","device"}){
   auto=fresh();auto.rememberLogin(key);auto.markLoginExpired(new PlatformClient.ApiException(401));
   if("revoked".equals(blocked))PlatformClient.failure=new PlatformClient.ApiException(401);
   if("generation".equals(blocked))PlatformClient.verifiedGeneration="4";
   if("account".equals(blocked))PlatformClient.returnedUser="other";
   if("device".equals(blocked))PlatformClient.verifiedId="other-session";
   auto.renewLoginIfNeeded();auto.renewLoginIfNeeded();
   check(auto.loginExpired&&auto.store.writes==1&&!auto.ready&&PlatformClient.requests==1,"invalid renewal must stop");
  }
  auto=fresh();auto.rememberLogin(key);auto.session.put("state","DRAINING");
  auto.markLoginExpired(new PlatformClient.ApiException(401));auto.renewLoginIfNeeded();
  check(auto.loginExpired&&PlatformClient.requests==0,"exit must never renew");
  SessionRecoveryTest restoring=fresh();restoring.restoringRecords=true;
  restoring.reauthenticate("original","password",restoring.callback());restoring.finish();
  check(restoring.completion.contains("恢复")&&!restoring.signingIn&&restoring.store.writes==0&&PlatformClient.requests==0,"reauthentication ran during merge");
  for(String state:new String[]{"ACTIVE","PAUSING","DRAINING"}){
   SessionRecoveryTest r=fresh();r.session.put("state",state);r.loginExpired=true;
   r.reauthenticate("original","password",r.callback());check(r.signingIn&&r.paused,"synchronous login gate");r.finish();
   check(r.completion==null&&!r.callbackBusy&&!r.signingIn,"completion sees released login gate");
   check(r.ticks==1&&!r.loginExpired&&!r.platformSynced&&!r.ready,"immediate sync, no premature admission");
   check(r.session.getString("state").equals(state)&&r.session.getString("lastSequence").equals("7"),"state and sequence unchanged");
   check(r.store.writes==1&&r.client.credential.equals("new-token"),"saved token installed");
  }
  SessionRecoveryTest legacy=fresh();legacy.session.put("username","STAFF");PlatformClient previous=legacy.client;
  legacy.reauthenticate("original","password",legacy.callback());legacy.finish();
  check(legacy.completion==null&&legacy.store.current.getString("username").equals("staff")&&previous.credential.isEmpty(),"normalize original account and retire only the old credential");
  SessionRecoveryTest migrated=fresh();
  migrated.session.put("origin","https://yktapi.qiliai.com").put("state","DRAINING");
  migrated.loginExpired=true;
  migrated.reauthenticate("original","password",migrated.callback());migrated.finish();
  check(migrated.completion==null&&TerminalEndpointPolicy.PRODUCTION_ORIGIN.equals(migrated.client.origin),"old draining session did not reauthenticate at the new host");
  check("https://yktapi.qiliai.com".equals(migrated.session.getString("origin"))&&"DRAINING".equals(migrated.session.getString("state"))
    &&"7".equals(migrated.session.getString("lastSequence")),"migration rewrote the original session fence");
  for(int status:new int[]{401,403,409,429,503}){
   SessionRecoveryTest r=fresh();r.loginExpired=true;PlatformClient.failure=new PlatformClient.ApiException(status);
   r.reauthenticate("original","wrong",r.callback());r.finish();
   check(r.completion!=null&&!r.callbackBusy&&r.loginExpired,"failed login stays expired");
   check(r.store.writes==0&&r.client.credential.equals("old-token")&&r.ticks==0,"failed login preserves credential");
  }
  for(int scenario=0;scenario<4;scenario++){
   SessionRecoveryTest r=fresh();r.loginExpired=true;
   if(scenario==0)PlatformClient.verifiedId=null;
   if(scenario==1)PlatformClient.verifiedId="different";
   if(scenario==2)PlatformClient.verifiedGeneration="4";
   if(scenario==3){PlatformClient.verifiedId=null;PlatformClient.returnedToken="old-token";}
   r.reauthenticate("original","password",r.callback());r.finish();
   check(r.store.writes==0&&r.client.credential.equals("old-token")&&r.ticks==0&&r.completion!=null&&r.loginExpired,"same name cannot replace original identity");
   check(PlatformClient.retired==(scenario==3?0:1),"only retire an unused new credential");
  }
  SessionRecoveryTest r=fresh();r.reauthenticate("original","one",r.callback());r.reauthenticate("original","two",e->check(e!=null,"parallel login rejected"));r.finish();check(PlatformClient.requests==1,"one network request");
  r=fresh();r.reauthenticate("original","password",r.callback());r.session=new JSONObject().put("sessionId","replacement");r.finish();check(PlatformClient.requests==0&&r.store.writes==0,"queued recovery cannot target replacement session");
  r=fresh();PlatformClient.returnedUser="other";r.reauthenticate("original","password",r.callback());r.finish();check(r.store.writes==0&&r.completion!=null,"mismatched account rejected");
  r=fresh();PlatformClient.returnedToken="";r.reauthenticate("original","password",r.callback());r.finish();check(r.store.writes==0&&r.completion!=null,"empty token rejected");
  r=fresh();r.store.failSave=true;r.reauthenticate("original","password",r.callback());r.finish();check(r.completion!=null&&r.client.credential.equals("old-token")&&r.ticks==0,"disk failure preserves old client");
  r=fresh();r.reauthenticate("original","",r.callback());check(!r.signingIn&&r.jobs.isEmpty()&&r.completion!=null,"empty password rejected");
  for(int status:new int[]{401,403,429,503}){r=fresh();r.ready=true;r.platformSynced=true;boolean marked=r.markLoginExpired(new PlatformClient.ApiException(status));check(marked==(status==401),"only 401 expires login");if(marked)check(!r.ready&&!r.platformSynced&&r.paused&&r.loginExpired,"expired state stops camera");}
  r=fresh();check(!r.markLoginExpired(new java.io.IOException("offline")),"network failure is not login expiry");
  System.out.println("PASS: production recovery methods: immediate sync, completion ordering, single-flight, session fence, account identity, credential save failure and HTTP classification (network/storage doubles)");
 }
}
'''.replace("__METHODS__", methods)
with tempfile.TemporaryDirectory(prefix="ykt-session-") as directory:
    path = Path(directory) / "SessionRecoveryTest.java"
    path.write_text(harness)
    compiler = ["javac"] if shutil.which("javac") else ["java", "com.sun.tools.javac.Main"]
    subprocess.run([*compiler, "-encoding", "UTF-8", "-d", directory, str(path), str(source_file.with_name("TerminalEndpointPolicy.java"))], check=True)
    subprocess.run(["java", "-cp", directory, "SessionRecoveryTest"], check=True, timeout=20)
