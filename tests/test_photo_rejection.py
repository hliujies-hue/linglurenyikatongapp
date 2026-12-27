"""Run actual runtime photo-sync methods with deterministic SDK/network/storage doubles.
SQLite persistence/encryption is covered separately by the Android instrumented test.
"""
from pathlib import Path
import shutil, subprocess, tempfile
root=Path(__file__).resolve().parents[1]
source=(root/'overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalRuntime.java').read_text(encoding='utf-8')
methods=source[source.index('    private boolean canSyncWhileVerifying('):source.index('    public boolean hasReview(')]
methods+=source[source.index('    private boolean syncWorkDue('):source.index('    private void heartbeat(')]
client_source=(root/'overlays/app/src/main/java/com/lingluren/yikatong/terminal/PlatformClient.java').read_text(encoding='utf-8')
client_photo=client_source[client_source.index('    static long retryAfterSeconds('):client_source.index('    public JSONObject request(')]
client_photo+=client_source[client_source.index('    static boolean legacyPhotoSourceFailure('):client_source.index('    public static byte[] brandingImage(')]
client_photo=client_photo.replace('public byte[] photo(', 'public byte[] checkedPhoto(')
engine_source=(root/'overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalFaceEngine.java').read_text(encoding='utf-8')
engine_delete=engine_source[engine_source.index('    public void delete('):engine_source.index('    public static final class Match')]
engine_update=engine_source[engine_source.index('    public boolean reuse('):engine_source.index('    public void upsert(')]
harness=r"""
package com.lingluren.yikatong.terminal;
import java.util.*;
import java.util.concurrent.*;
import java.net.URI;
import javax.net.ssl.HttpsURLConnection;
public class PhotoRejectionTest {
 String mode="STANDARD";
 String syncMode(){return mode;}
 static class JSONObject {
  JSONObject(){}
  JSONObject(String snapshot){put("origin","https://one.test");put("state","ACTIVE");}
  Map<String,Object> data=new HashMap<>();
  JSONObject put(String k,Object v){data.put(k,v);return this;}
  String getString(String k){if(!data.containsKey(k))throw new IllegalStateException(k);return data.get(k).toString();}
  String optString(String k){return optString(k,"");}String optString(String k,String fallback){return data.containsKey(k)?getString(k):fallback;}
  long getLong(String k){return ((Number)data.get(k)).longValue();}long optLong(String k){return data.containsKey(k)?getLong(k):0;}
  boolean optBoolean(String k){return Boolean.TRUE.equals(data.get(k));}
  JSONArray getJSONArray(String k){return (JSONArray)data.get(k);}
 }
 static class JSONArray {
  List<JSONObject> rows=new ArrayList<>();JSONArray put(JSONObject o){rows.add(o);return this;}
  int length(){return rows.size();}JSONObject getJSONObject(int i){return rows.get(i);}
 }
 static class SystemClock {static long now;static long elapsedRealtime(){return now;}}
 static class NativeUpdate implements TerminalIndexLedger.NativeIndex {
  static class TerminalStore {
   byte[] bytes=new byte[TerminalSdkContract.FEATURE_BYTES];String hash="old";
   int faceId(long user){return 7;}
   byte[] faceFeature(long user,String target){return hash.equals(target)?bytes:null;}
   int saveFace(long user,String target,byte[] template){hash=target;bytes=template;return 7;}
  }
  final TerminalIndexLedger indexLedger=new TerminalIndexLedger();
  final TerminalIndexLedger.NativeIndex nativeIndex=this;
  boolean ready=true;String fail="";byte[] indexed;
  void require(){if(!ready)throw new IllegalStateException("not ready");}
  void invalidateLibrary(){ready=false;}
  void check(int code,String operation){if(code!=0)throw new IllegalStateException(operation);}
  int fault(String operation){
   if(fail.equals(operation+"-exception"))throw new IllegalArgumentException("native exception");
   if(fail.equals(operation+"-linkage"))throw new UnsatisfiedLinkError("missing native symbol");
   return fail.equals(operation+"-code")?-1:0;
  }
  public int delete(int id){int code=fault("delete");if(code==0)indexed=null;return code;}
  public int push(int id,byte[] bytes){int code=fault("push");if(code==0)indexed=bytes;return code;}
  __ENGINE_UPDATE__
  void test(String fault){
   TerminalStore store=new TerminalStore();
   if(!reuse(store,1,"old"))throw new AssertionError("initial template missing");
   byte[] replacement=new byte[TerminalSdkContract.FEATURE_BYTES];replacement[0]=1;
   fail=fault;
   try{saveTemplate(store,1,"new",replacement);throw new AssertionError("failed replacement acknowledged");}
   catch(RuntimeException|LinkageError expected){}
   if(ready||store.bytes!=replacement||indexed==replacement)throw new AssertionError("failed replacement not isolated");
   try{reuse(store,1,"new");throw new AssertionError("old native ID acknowledged new hash before rebuild");}
   catch(IllegalStateException expected){}
   fail="";indexed=null;indexLedger.clear();
   if(indexLedger.restore(nativeIndex,7,store.bytes)!=0)throw new AssertionError("rebuild failed");
   ready=true;
   if(!reuse(store,1,"new")||indexed!=replacement)throw new AssertionError("rebuild did not restore current version");
  }
 }
 static class NativeDelete {
  static class TerminalStore {
   int id=1;
   int faceId(long user){return id;}
   void deleteFace(long user){id=0;}
  }
  boolean ready=true;
  final NativeDelete indexLedger=this,nativeIndex=this;
  void require(){if(!ready)throw new IllegalStateException("not ready");}
  void invalidateLibrary(){ready=false;}
  int remove(NativeDelete index,int id){throw new IllegalArgumentException("native error");}
  void check(int code,String operation){if(code!=0)throw new IllegalStateException(operation);}
  __ENGINE_DELETE__
  void test(){
   TerminalStore store=new TerminalStore();
   try{delete(store,1);throw new AssertionError("native failure acknowledged");}catch(IllegalArgumentException expected){}
   if(ready||store.id!=0)throw new AssertionError("stale native index remained usable");
   try{delete(store,1);throw new AssertionError("absence from database confirmed stale native deletion");}catch(IllegalStateException expected){}
   ready=true;delete(store,1);
  }
 }
 static class PhotoConnection extends HttpsURLConnection {
  static int status=200,requests;
  static String retry,proof;
  static java.io.IOException outage;
  PhotoConnection(java.net.URL url){super(url);requests++;}
  public int getResponseCode()throws java.io.IOException{
   if(outage!=null){SystemClock.now+=10000;throw outage;}
   return url.getPath().endsWith("/healthy")?200:status;
  }
  public String getHeaderField(String key){return "Retry-After".equals(key)?retry:("X-YKT-Photo-Failure".equals(key)?proof:null);}
  public java.io.InputStream getInputStream(){return new java.io.ByteArrayInputStream(new byte[]{1});}
  public String getCipherSuite(){return "";}
  public java.security.cert.Certificate[] getLocalCertificates(){return null;}
  public java.security.cert.Certificate[] getServerCertificates(){return null;}
  public void connect(){}public void disconnect(){}public boolean usingProxy(){return false;}
 }
 static class TerminalProtocol {static JSONObject ref(JSONObject s){return new JSONObject();}}
 static class Store {
  Map<String,String> rejected=new HashMap<>();boolean failSave;
  String key(String o,long u,String r){return o+":"+u+":"+r;}
  String rejectedPhoto(String o,long u,String r){return rejected.getOrDefault(key(o,u,r),"");}
  void rejectPhoto(String o,long u,String r,String reason){if(failSave)throw new IllegalStateException("disk");rejected.put(key(o,u,r),reason);}
  int faces(){return 0;}
 }
 interface Work<T>{T run()throws Exception;}
 static class Algorithms {<T>T call(Work<T>w)throws Exception{return w.run();}boolean stalled(){return false;}}
 static class TerminalFaceEngine {
  static class PhotoRejectedException extends Exception {PhotoRejectedException(){super("no face");}}
  int extracts,deletes;boolean bad=true,failDelete;Set<Long> faces=new HashSet<>();
  boolean reuse(Store s,long u,String h){return false;}
  void upsert(Store s,long u,String h,byte[] p)throws Exception{extracts++;if(bad)throw new PhotoRejectedException();faces.add(u);}
  void delete(Store s,long u)throws Exception{deletes++;if(failDelete)throw new IllegalStateException("cleanup");faces.remove(u);}
  boolean ready(){return true;}
 }
 static class PlatformClient {
  static class ApiException extends java.io.IOException {final int status;ApiException(int value){status=value;}}
  static class PhotoException extends java.io.IOException {final boolean rejected;PhotoException(String message,boolean r){super(message);rejected=r;}}
  static class ResponseTooLargeException extends java.io.IOException {}
  final String origin="https://one.test";
  static int port(URI uri){return uri.getPort()==-1?443:uri.getPort();}
  static void configure(HttpsURLConnection c){}
  static byte[] read(java.io.InputStream in,int limit)throws java.io.IOException{return new byte[]{(byte)in.read()};}
  __CLIENT_PHOTO__
  JSONArray tasks=new JSONArray(),lastAcks;int downloads,ackCalls;boolean loseAck,networkFailure,permanentSource,checkPhotoOrigin,transferFailure;
  CountDownLatch downloading,release;
  int pages;
  Set<Long> superseded=new HashSet<>();boolean wrongTaskId,unconfirmed;
  JSONObject request(String path,JSONObject body)throws Exception {
   if(!path.endsWith("ack-batch")){pages++;return new JSONObject().put("items",tasks);}
   ackCalls++;lastAcks=body.getJSONArray("items");if(loseAck)throw new java.io.IOException("lost ack");
   JSONArray results=new JSONArray();
   for(JSONObject ack:lastAcks.rows){
    long taskId=ack.getLong("taskId");
    boolean file=!ack.optString("photoFailureProof").isEmpty();
    results.put(new JSONObject().put("taskId",wrongTaskId?taskId+99:taskId)
        .put("acknowledged",!unconfirmed&&!file).put("superseded",superseded.contains(taskId))
        .put("photoFailureRecorded",file&&!unconfirmed).put("retryRequired",file));
   }
   return new JSONObject().put("items",results);
  }
  byte[] photo(String u)throws Exception{
   downloads++;
   if(downloading!=null){downloading.countDown();if(!release.await(5,TimeUnit.SECONDS))throw new AssertionError("actor did not make progress");}
   if(checkPhotoOrigin)return checkedPhoto(u);
   if(transferFailure)throw new java.io.IOException("connection reset");
   if(networkFailure||permanentSource)throw new PhotoException("photo source",permanentSource);
   return new byte[0];
  }
 }
 static class Gate {void memberUpdated(long id){}}
 Gate gate=new Gate();
 Store store=new Store();PlatformClient client=new PlatformClient();Algorithms algorithms=new Algorithms();TerminalFaceEngine engine=new TerminalFaceEngine();
 JSONObject session=new JSONObject().put("origin","https://one.test");boolean ready=true,pendingPeople=true;long lastPersonnelAckMs,pausedSyncProbeAt;String lastPhotoIssue;
 long lastPeopleConfirmedAt,deferredProbeAt;
 boolean emptyCleanupPage;
 final JSONObject uiProfile=new JSONObject();
 final Random jitter=new Random(42);
 final ExecutorService actor=Executors.newSingleThreadExecutor(),personnel=Executors.newSingleThreadExecutor();
 boolean signingIn,changingLicense,personnelInFlight;
 volatile boolean matchPending;
 long networkEpoch,lastPersonnelBatchMs,personnelRetryAt;
 int personnelFailures;
 String lastSyncError="";
 boolean markLoginExpired(Throwable e){return false;}
 boolean ready(){return ready;}
 boolean libraryReady(){return engine.ready();}
 boolean exitingSession(){return !"ACTIVE".equals(session.optString("state"));}
 boolean hasCurrentNetwork(long epoch){return networkEpoch==epoch;}
 void emit(String s){}String safe(Throwable e){return e.getMessage();}
 __METHODS__
 static JSONObject task(long id,String revision,String hash,String op){return new JSONObject().put("taskId",id).put("userId",7L).put("receipt","receipt").put("grantGeneration",id).put("targetHash",hash).put("photoRevision",revision).put("operation",op).put("photoUrl","photo");}
 void set(JSONObject...tasks){client.tasks=new JSONArray();for(JSONObject t:tasks)client.tasks.put(t);}
 void attempt()throws Exception{try{syncPeopleBatch(false);}catch(java.io.IOException expected){}}
 static void check(boolean c,String why){if(!c)throw new AssertionError(why);}
 static JSONObject photoTask(long id,String file){
  return task(id,"v1","h","UPSERT").put("userId",id).put("photoUrl","https://one.test/api/device/photos/"+file);
 }
 void expectDeferral()throws Exception{
  try{syncPeopleBatch(false);throw new AssertionError("download outage must trigger retry");}
  catch(PlatformClient.PhotoDeferredException expected){}
 }
 static void testConfirmedFileFailure()throws Exception{
  PhotoRejectionTest r=new PhotoRejectionTest();r.client.checkPhotoOrigin=true;r.engine.bad=false;
  r.engine.faces.add(1L);r.engine.faces.add(3L);
  PhotoConnection.status=503;PhotoConnection.proof=String.join("",Collections.nCopies(64,"b"));
  r.set(photoTask(1,"file"),photoTask(2,"healthy"),task(3,"","revoked","DELETE").put("userId",3L));
  r.syncPeopleBatch(false);
  JSONObject failed=r.client.lastAcks.getJSONObject(0);
  check(!r.ready&&r.pendingPeople&&r.client.lastAcks.length()==3&&failed.getLong("taskId")==1
    &&PhotoConnection.proof.equals(failed.getString("photoFailureProof"))&&!failed.optBoolean("applied")
    &&!failed.optBoolean("localFaceRemoved")&&!failed.optBoolean("photoRejected")
    &&r.store.rejected.isEmpty()&&r.engine.faces.equals(new HashSet<>(Arrays.asList(1L,2L))),
    "file failure was treated as success, removal or quality rejection, or blocked other tasks");
  r.set(photoTask(1,"file"));r.client.unconfirmed=true;
  try{r.syncPeopleBatch(false);throw new AssertionError("unrecorded file failure was ignored");}catch(IllegalStateException expected){}
  r.client.unconfirmed=false;r.client.wrongTaskId=true;
  try{r.syncPeopleBatch(false);throw new AssertionError("foreign file failure was trusted");}catch(IllegalStateException expected){}
  r.client.wrongTaskId=false;r.client.loseAck=true;r.attempt();
  check(r.engine.faces.contains(1L)&&!r.ready,"lost failure receipt removed local face or marked ready");
  r.client.loseAck=false;
  r.set(task(1,"","h","DELETE").put("userId",1L).put("receipt","cleanup").put("cleanupOnly",true));
  r.engine.failDelete=true;
  try{r.syncPeopleBatch(false);throw new AssertionError("failed cleanup was ignored");}catch(IllegalStateException expected){}
  check(!r.client.lastAcks.getJSONObject(0).optBoolean("applied")&&r.engine.faces.contains(1L),"failed delete acknowledged");
  r.engine.failDelete=false;r.syncPeopleBatch(false);
  JSONObject cleanup=r.client.lastAcks.getJSONObject(0);
  check(cleanup.getString("receipt").equals("cleanup")&&cleanup.optBoolean("applied")&&!r.engine.faces.contains(1L)
    &&r.engine.faces.contains(2L)&&r.store.rejected.isEmpty()&&!r.ready,"cleanup did not wait for actual DELETE");
  PhotoConnection.status=200;PhotoConnection.proof=null;
  r.set(photoTask(1,"file").put("taskId",4L));r.syncPeopleBatch(false);
  check(r.engine.faces.contains(1L)&&r.client.lastAcks.getJSONObject(0).optBoolean("applied"),"restored photo was permanently rejected");
 }
 static void testOutage(int status,java.io.IOException outage)throws Exception{
  PhotoRejectionTest r=new PhotoRejectionTest();r.client.checkPhotoOrigin=true;r.engine.bad=false;
  r.engine.faces.add(1L);r.engine.faces.add(3L);r.engine.faces.add(4L);
  PhotoConnection.requests=0;PhotoConnection.status=status;PhotoConnection.retry="60";PhotoConnection.outage=outage;
  r.set(task(4,"","old","DELETE").put("userId",4L),photoTask(1,"file"),photoTask(2,"healthy"),
        task(3,"","old","DELETE").put("userId",3L),task(5,"","stale","DISCARD"));
  r.expectDeferral();
  check(!r.ready&&r.pendingPeople&&r.engine.faces.equals(Collections.singleton(1L))&&r.store.rejected.isEmpty(),
        "outage lost a face, skipped revocation or enabled admission");
  check(PhotoConnection.requests==1&&r.client.lastAcks.length()==3,"continued downloads or charged a failed photo");
  int i=0;
  for(long id:new long[]{4L,3L,5L}){
   JSONObject ack=r.client.lastAcks.getJSONObject(i++);
   check(ack.getLong("taskId")==id&&ack.optBoolean("applied"),"wrong receipt after interrupted batch");
  }
  r.set(photoTask(1,"file"),photoTask(2,"healthy"));
  PhotoConnection.status=200;PhotoConnection.retry=null;PhotoConnection.outage=null;
  if(outage==null){
   check(r.client.photoRetryUntilNanos-System.nanoTime()>50000000000L,"ignored server retry window");
   r.expectDeferral();
   check(PhotoConnection.requests==1&&r.client.ackCalls==1,"cooldown retried the wire or spent an attempt");
   r.client.photoRetryUntilNanos=System.nanoTime()-1;
  }
  r.syncPeopleBatch(false);
  check(PhotoConnection.requests==3&&r.engine.faces.contains(2L)&&r.client.lastAcks.length()==2&&r.client.ackCalls==2,
        "photo work did not resume after recovery");
  SystemClock.now=0;
 }
 void concurrentSync(String mode)throws Exception{
  session.put("state","ACTIVE");
  uiProfile.put("verificationDuringSync",true);
  engine.bad=false;
  client.downloading=new CountDownLatch(1);client.release=new CountDownLatch(1);
  client.transferFailure="failed-photo".equals(mode);
  set(photoTask(1,"first"),photoTask(2,"second"));
  try{
   actor.submit(()->{syncPeople(false);return null;}).get(2,TimeUnit.SECONDS);
   check(client.downloading.await(2,TimeUnit.SECONDS),"background download did not start");
   actor.submit(()->{
    check(ready&&personnelInFlight,"concurrent verification disabled");
    syncPeople(false);
    if("match".equals(mode))matchPending=true;
    if("network".equals(mode)){networkEpoch++;ready=false;}
    if("logout".equals(mode)){session=new JSONObject().put("state","PAUSING");ready=false;}
    if("revoked".equals(mode))uiProfile.put("verificationDuringSync",false);
    return null;
   }).get(2,TimeUnit.SECONDS);
   client.release.countDown();
   personnel.submit(()->{}).get(3,TimeUnit.SECONDS);
   actor.submit(()->{}).get(2,TimeUnit.SECONDS);
   check(!personnelInFlight&&client.pages==1,"overlapping personnel batches");
   if("match".equals(mode)){
    check(ready&&engine.faces.equals(Collections.singleton(1L))&&client.ackCalls==1&&client.downloads==1,"match should yield after the active photo");
   }else if("failed-photo".equals(mode)){
    check(ready&&personnelRetryAt>0&&client.ackCalls==1&&engine.faces.isEmpty(),"one bad photo blocked unrelated verification");
   }else if("bulk".equals(mode)){
    check(ready&&engine.faces.size()==2&&client.ackCalls==1&&client.downloads==2,"unnecessary single-item network pages");
   }else{
    check(engine.faces.isEmpty()&&client.ackCalls==0,"expired owner mutated local faces or submitted a failure");
   }
  }finally{client.release.countDown();actor.shutdownNow();personnel.shutdownNow();}
 }
 public static void main(String[] args)throws Exception{
  for(String mode:new String[]{"match","bulk","network","logout","revoked","failed-photo"})new PhotoRejectionTest().concurrentSync(mode);
  new NativeDelete().test();
  for(String operation:new String[]{"delete","push"})for(String failure:new String[]{"code","exception","linkage"})
   new NativeUpdate().test(operation+"-"+failure);
  java.net.URL.setURLStreamHandlerFactory(protocol->"https".equals(protocol)?new java.net.URLStreamHandler(){
   protected java.net.URLConnection openConnection(java.net.URL url){return new PhotoConnection(url);}
  }:null);
  PhotoConnection.proof=String.join("",Collections.nCopies(64,"a"));
  for(int status:new int[]{429,500,502,503,504})testOutage(status,null);
  PhotoConnection.proof=null;
  for(java.io.IOException outage:new java.io.IOException[]{new java.net.SocketTimeoutException(),new java.net.UnknownHostException(),
      new java.net.NoRouteToHostException(),new java.net.SocketException("reset"),new java.io.EOFException(),
      new javax.net.ssl.SSLHandshakeException("handshake"),new java.io.IOException("broken stream")})testOutage(0,outage);
  PhotoRejectionTest file=new PhotoRejectionTest();file.client.checkPhotoOrigin=true;file.engine.bad=false;
  PhotoConnection.status=503;file.set(photoTask(1,"file"),photoTask(2,"healthy"));file.expectDeferral();
  check(file.client.lastAcks.length()==1&&file.client.lastAcks.getJSONObject(0).getLong("taskId")==2&&file.engine.faces.contains(2L),
        "one missing source blocked a healthy photo or cost a failed attempt");
  PhotoConnection.proof="invalid";file.set(photoTask(1,"file"));file.expectDeferral();
  check(file.client.ackCalls==1&&file.store.rejected.isEmpty(),"malformed proof charged a failure");
  testConfirmedFileFailure();
  PhotoConnection.status=410;file.set(photoTask(1,"file"));file.syncPeopleBatch(false);
  check(file.client.lastAcks.getJSONObject(0).optBoolean("photoRejected"),"real 410 rejection was lost");
  PhotoConnection.status=200;
  PhotoRejectionTest r=new PhotoRejectionTest();r.engine.faces.add(7L);r.set(task(1,"v1","hash1","UPSERT"));r.client.loseAck=true;r.attempt();
  check(r.client.downloads==1&&r.engine.extracts==1&&!r.engine.faces.contains(7L),"reject removes old face");
  r.attempt();check(r.client.downloads==1&&r.engine.extracts==1&&r.client.ackCalls==2,"lost ACK only resends receipt");
  r.client.loseAck=false;r.set(task(2,"v1","changed-grant","UPSERT"));r.attempt();
  check(r.client.downloads==1&&r.client.lastAcks.getJSONObject(0).optBoolean("photoRejected"),"same photo new generation remains rejected");
  PhotoRejectionTest restarted=new PhotoRejectionTest();restarted.store=r.store;restarted.set(task(3,"v1","new-session","UPSERT"));restarted.attempt();check(restarted.client.downloads==0,"new runtime retains persisted rejection");
  r.engine.bad=false;r.set(task(4,"v2","hash2","UPSERT"));r.attempt();check(r.client.downloads==2&&r.engine.faces.contains(7L)&&r.client.lastAcks.getJSONObject(0).optBoolean("applied"),"replacement resumes");
  r.set(task(5,"v1","delete","DELETE"));r.attempt();check(!r.engine.faces.contains(7L)&&r.client.lastAcks.getJSONObject(0).optBoolean("applied"),"revocation bypasses photo guard");
  r=new PhotoRejectionTest();r.client.networkFailure=true;r.set(task(1,"v1","h","UPSERT"));r.attempt();r.attempt();check(r.client.downloads==2&&r.store.rejected.isEmpty(),"transient failures retry");
  r=new PhotoRejectionTest();r.client.transferFailure=true;r.client.superseded.add(1L);r.engine.faces.add(8L);
  r.set(task(1,"v1","old","UPSERT"),task(2,"","revoked","DELETE").put("userId",8L));
  r.syncPeopleBatch(false);
  check(!r.engine.faces.contains(8L)&&r.client.lastAcks.length()==2,"confirmed superseded transfer should not back off or starve a deletion");
  r.set(task(1,"v1","old","UPSERT"),task(3,"v2","current","UPSERT"));
  try{r.syncPeopleBatch(false);throw new AssertionError("current transfer failure must still retry");}catch(java.io.IOException expected){}
  r.set(task(1,"v1","old","UPSERT"));r.client.wrongTaskId=true;
  try{r.syncPeopleBatch(false);throw new AssertionError("unmatched superseded receipt cannot clear failure");}catch(IllegalStateException expected){}
  r.client.wrongTaskId=false;r.client.unconfirmed=true;
  try{r.syncPeopleBatch(false);throw new AssertionError("unconfirmed superseded receipt cannot clear failure");}catch(IllegalStateException expected){}
  r=new PhotoRejectionTest();r.engine.failDelete=true;r.set(task(1,"v1","h","UPSERT"));try{r.syncPeopleBatch(false);}catch(IllegalStateException expected){}
  check(r.client.ackCalls==1&&!r.client.lastAcks.getJSONObject(0).optBoolean("photoRejected"),"cleanup failure not falsely acknowledged");
  r.engine.failDelete=false;r.attempt();check(r.client.downloads==1&&r.engine.extracts==1&&r.client.lastAcks.getJSONObject(0).optBoolean("localFaceRemoved"),"cleanup retries without photo");
  r=new PhotoRejectionTest();r.set(task(1,"v1","h","UPSERT"),task(2,"","delete","DELETE").put("userId",8L));r.attempt();check(r.client.lastAcks.length()==2,"bad photo does not starve following task");
  r=new PhotoRejectionTest();r.client.permanentSource=true;r.set(task(1,"v1","h","UPSERT"));r.attempt();r.attempt();check(r.client.downloads==1,"permanent source rejection cached");
  for(String invalid:new String[]{"https://other.test/api/device/photos/fixture","https://invalid host/api/device/photos/fixture"}){
   int requests=PhotoConnection.requests;
   r=new PhotoRejectionTest();r.engine.bad=false;r.engine.faces.add(7L);r.client.checkPhotoOrigin=true;
   r.set(task(1,"v1","h","UPSERT").put("photoUrl",invalid));r.attempt();
   check(PhotoConnection.requests==requests&&r.store.rejected.isEmpty()&&r.engine.faces.contains(7L)&&!r.client.lastAcks.getJSONObject(0).optBoolean("photoRejected"),"source configuration was treated as corrupt photo data or contacted");
   r.client.checkPhotoOrigin=false;r.attempt();
   check(r.client.downloads==2&&r.client.lastAcks.getJSONObject(0).optBoolean("applied"),"corrected address did not recover the same photograph");
  }
  for(String oldReason:new String[]{"人员照片地址格式无效，请管理员检查照片记录","人员照片地址不属于当前平台，请管理员检查照片记录","人员照片超过终端2MiB下载上限，请后台压缩或重新上传"}){
   r=new PhotoRejectionTest();r.engine.bad=false;r.set(task(2,"v1","h","UPSERT"));
   r.store.rejectPhoto("https://one.test",7L,"photo:v1",oldReason);r.attempt();
   check(r.client.downloads==1&&r.client.lastAcks.getJSONObject(0).optBoolean("applied"),"legacy source rejection still blocks the original photo");
  }
  r=new PhotoRejectionTest();r.store.failSave=true;r.set(task(1,"v1","h","UPSERT"));try{r.syncPeopleBatch(false);}catch(IllegalStateException expected){}check(!r.client.lastAcks.getJSONObject(0).optBoolean("photoRejected"),"failed persistence not acknowledged as final rejection");
  r=new PhotoRejectionTest();r.mode="PAUSE_NEW";r.session.put("state","ACTIVE");r.set();r.syncPeopleBatch(false);
  check(r.pendingPeople&&!r.syncWorkDue(2000)&&r.syncWorkDue(15000),"paused work wakes too quickly or lost backlog");
  r.mode="STANDARD";check(r.syncWorkDue(3000),"resuming must not wait for paused deadline");
  r.mode="PAUSE_NEW";r.session.put("state","DRAINING");check(r.syncWorkDue(3000),"drain must bypass paused deadline");
  r=new PhotoRejectionTest();r.session.put("state","ACTIVE");r.uiProfile.put("deferredSync",true);r.set();
  long probe=SystemClock.elapsedRealtime();
  r.syncPeopleBatch(false);
  check(r.pendingPeople&&!r.syncWorkDue(probe+999)&&r.syncWorkDue(probe+1000),
    "an empty page of shared hints must neither spin nor sleep until an idle heartbeat");
  r.mode="LOW_BANDWIDTH";r.syncPeopleBatch(false);
  check(!r.syncWorkDue(probe+1999)&&r.syncWorkDue(probe+2250),"empty hints bypassed low-bandwidth pacing");
  r.mode="STANDARD";
  r.uiProfile.put("deferredSync",false);r.syncPeopleBatch(false);
  check(!r.pendingPeople&&!r.syncWorkDue(probe+20000),"caught-up shared feed kept polling");
  r.syncPeopleBatch(true);
  check(r.emptyCleanupPage,"empty cleanup did not signal manual-review backoff");
  r.set(task(1,"","delete","DELETE"));r.syncPeopleBatch(true);
  check(!r.emptyCleanupPage,"a real revocation kept the empty-page backoff");
  r=new PhotoRejectionTest();r.set(task(1,"v1","photo","UPSERT"),task(2,"","delete","DELETE").put("userId",8L));
  r.syncPeopleBatch(true);
  check(r.client.downloads==0&&r.client.lastAcks.length()==1&&r.client.lastAcks.getJSONObject(0).getLong("taskId")==2,
    "cleanup mode must skip new photos and still process revocations on old platforms");
  System.out.println("PASS production sync: signed file failure, separate cleanup, same-file recovery, Retry-After, deferral, revocations, lost ACK and quality rejection");
 }
}
""".replace('__METHODS__',methods).replace('__CLIENT_PHOTO__',client_photo).replace('__ENGINE_DELETE__',engine_delete).replace('__ENGINE_UPDATE__',engine_update)
with tempfile.TemporaryDirectory(prefix='ykt-photo-') as directory:
 path=Path(directory)/'PhotoRejectionTest.java';path.write_text(harness,encoding='utf-8')
 compiler=['javac'] if shutil.which('javac') else ['java','com.sun.tools.javac.Main']
 terminal=root/'overlays/app/src/main/java/com/lingluren/yikatong/terminal'
 subprocess.run([*compiler,'-encoding','UTF-8','-d',directory,str(path),*[str(terminal/name) for name in ('TerminalSyncSchedule.java','TerminalSdkContract.java','TerminalIndexLedger.java')]],check=True)
 subprocess.run(['java','-cp',directory,'com.lingluren.yikatong.terminal.PhotoRejectionTest'],check=True,timeout=20)
