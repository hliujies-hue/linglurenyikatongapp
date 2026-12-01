"""Run actual runtime photo-sync methods with deterministic SDK/network/storage doubles.
SQLite persistence/encryption is covered separately by the Android instrumented test.
"""
from pathlib import Path
import shutil, subprocess, tempfile
root=Path(__file__).resolve().parents[1]
source=(root/'overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalRuntime.java').read_text()
methods=source[source.index('    private String photoRevision('):source.index('    public boolean hasReview(')]
methods+=source[source.index('    private boolean syncWorkDue('):source.index('    private void heartbeat(')]
client_source=(root/'overlays/app/src/main/java/com/lingluren/yikatong/terminal/PlatformClient.java').read_text()
client_photo=client_source[client_source.index('    static boolean legacyPhotoSourceFailure('):client_source.index('    public static byte[] brandingImage(')]
client_photo=client_photo.replace('public byte[] photo(', 'public byte[] checkedPhoto(')
harness=r"""
package com.lingluren.yikatong.terminal;
import java.util.*;
import java.net.URI;
import javax.net.ssl.HttpsURLConnection;
public class PhotoRejectionTest {
 String mode="STANDARD";
 String syncMode(){return mode;}
 static class JSONObject {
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
 static class SystemClock {static long elapsedRealtime(){return 0;}}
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
  static void configure(HttpsURLConnection c){throw new AssertionError("must reject the wrong origin before any network request");}
  static byte[] read(java.io.InputStream in,int limit)throws java.io.IOException{throw new ResponseTooLargeException();}
  __CLIENT_PHOTO__
  JSONArray tasks=new JSONArray(),lastAcks;int downloads,ackCalls;boolean loseAck,networkFailure,permanentSource,checkPhotoOrigin,transferFailure;
  Set<Long> superseded=new HashSet<>();boolean wrongTaskId,unconfirmed;
  JSONObject request(String path,JSONObject body)throws Exception {
   if(!path.endsWith("ack-batch"))return new JSONObject().put("items",tasks);
   ackCalls++;lastAcks=body.getJSONArray("items");if(loseAck)throw new java.io.IOException("lost ack");
   JSONArray results=new JSONArray();
   for(JSONObject ack:lastAcks.rows){
    long taskId=ack.getLong("taskId");
    results.put(new JSONObject().put("taskId",wrongTaskId?taskId+99:taskId)
        .put("acknowledged",!unconfirmed).put("superseded",superseded.contains(taskId)));
   }
   return new JSONObject().put("items",results);
  }
  byte[] photo(String u)throws Exception{
   downloads++;
   if(checkPhotoOrigin)return checkedPhoto(u);
   if(transferFailure)throw new java.io.IOException("connection reset");
   if(networkFailure||permanentSource)throw new PhotoException("photo source",permanentSource);
   return new byte[0];
  }
 }
 Store store=new Store();PlatformClient client=new PlatformClient();Algorithms algorithms=new Algorithms();TerminalFaceEngine engine=new TerminalFaceEngine();
 JSONObject session=new JSONObject().put("origin","https://one.test");boolean ready=true,pendingPeople=true;long lastPersonnelAckMs,pausedSyncProbeAt;String lastPhotoIssue;
 void emit(String s){}String safe(Throwable e){return e.getMessage();}
 __METHODS__
 static JSONObject task(long id,String revision,String hash,String op){return new JSONObject().put("taskId",id).put("userId",7L).put("receipt","receipt").put("grantGeneration",id).put("targetHash",hash).put("photoRevision",revision).put("operation",op).put("photoUrl","photo");}
 void set(JSONObject...tasks){client.tasks=new JSONArray();for(JSONObject t:tasks)client.tasks.put(t);}
 void attempt()throws Exception{try{syncPeopleBatch(false);}catch(java.io.IOException expected){}}
 static void check(boolean c,String why){if(!c)throw new AssertionError(why);}
 public static void main(String[] args)throws Exception{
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
   r=new PhotoRejectionTest();r.engine.bad=false;r.engine.faces.add(7L);r.client.checkPhotoOrigin=true;
   r.set(task(1,"v1","h","UPSERT").put("photoUrl",invalid));r.attempt();
   check(r.store.rejected.isEmpty()&&r.engine.faces.contains(7L)&&!r.client.lastAcks.getJSONObject(0).optBoolean("photoRejected"),"source configuration was treated as corrupt photo data");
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
  r=new PhotoRejectionTest();r.set(task(1,"v1","photo","UPSERT"),task(2,"","delete","DELETE").put("userId",8L));
  r.syncPeopleBatch(true);
  check(r.client.downloads==0&&r.client.lastAcks.length()==1&&r.client.lastAcks.getJSONObject(0).getLong("taskId")==2,
    "cleanup mode must skip new photos and still process revocations on old platforms");
  System.out.println("PASS production sync: lost ACK, new grant/session, replacement, deletion, network retry, cleanup/save failure, batch fairness and permanent source");
 }
}
""".replace('__METHODS__',methods).replace('__CLIENT_PHOTO__',client_photo)
with tempfile.TemporaryDirectory(prefix='ykt-photo-') as directory:
 path=Path(directory)/'PhotoRejectionTest.java';path.write_text(harness)
 compiler=['javac'] if shutil.which('javac') else ['java','com.sun.tools.javac.Main']
 subprocess.run([*compiler,'-encoding','UTF-8','-d',directory,str(path),str(root/'overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalSyncSchedule.java')],check=True)
 subprocess.run(['java','-cp',directory,'com.lingluren.yikatong.terminal.PhotoRejectionTest'],check=True,timeout=20)
