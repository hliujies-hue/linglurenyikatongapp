"""Runs the real license manager with fake Android storage/vendor callbacks.
This checks persistence and callback fencing, not a real hardware activation.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile

SOURCES = {
"android/content/ContextWrapper.java": '''package android.content;
public class ContextWrapper extends Context {public ContextWrapper(Context base){}}
''',
"com/example/datalibrary/utils/LogUtils.java": '''package com.example.datalibrary.utils;
public class LogUtils {public static void setIsDebug(boolean debug){if(debug)throw new AssertionError();}}
''',
"com/baidu/vis/facecollect/license/BDLicenseAuthInfo.java": '''package com.baidu.vis.facecollect.license;
public class BDLicenseAuthInfo {public int algorithmId=3; public String licenseKey;}
''',
"com/example/authlibrary/data/SituationData.java": '''package com.example.authlibrary.data;
public class SituationData {public String key;public int getCode(){return 0;}
 public String getKey(){return key;}public String[] getValue(){return new String[]{"vendor","fixture"};}}
''',
"com/example/authlibrary/util/BdFileUtils.java": '''package com.example.authlibrary.util;
import com.example.authlibrary.data.SituationData;
public class BdFileUtils {
 public static SituationData readAuthFile(android.content.Context c,java.io.File key,java.io.File ini){
  try{SituationData d=new SituationData();d.key=new String(java.nio.file.Files.readAllBytes(key.toPath()));return d;}
  catch(Exception error){return null;}
 }
}''',
"android/content/Context.java": '''package android.content;
import java.util.*;
import java.io.File;
public class Context {
 public static final int MODE_PRIVATE=0;public boolean failCommit,failAfterMemory;
 private static int next;
 private final File files=new File(System.getProperty("ykt.test.storage"),"sdk-"+(++next));
 private final Map<String,SharedPreferences> stores=new HashMap<>();
 public Context getApplicationContext(){return this;}
 public SharedPreferences getSharedPreferences(String n,int mode){return stores.computeIfAbsent(n,k->new SharedPreferences(this));}
 public File getFilesDir(){return files;}
 public File getCacheDir(){return new File(files,"cache");}
 public String getPackageName(){return "com.lingluren.yikatong.terminal";}
}''',
"android/content/SharedPreferences.java": '''package android.content;
import java.util.*;
public class SharedPreferences {
 final Context context;final Map<String,String> values=new HashMap<>();
 SharedPreferences(Context c){context=c;} public synchronized String getString(String k,String d){return values.getOrDefault(k,d);}
 public Editor edit(){return new Editor();} public class Editor {
  final Map<String,String> pending=new HashMap<>();public Editor putString(String k,String v){pending.put(k,v);return this;}
  public boolean commit(){if(context.failCommit)return false;synchronized(SharedPreferences.this){values.putAll(pending);}return !context.failAfterMemory;}
 }
}''',
"android/os/Looper.java": "package android.os; public class Looper { public static Looper getMainLooper(){return new Looper();} }",
"android/os/SystemClock.java": """package android.os; public final class SystemClock {
 public static volatile long now=100000;
 public static long elapsedRealtime(){return now;}
 public static void advance(long ms){now+=ms;Handler.fire();}
}""",
"android/os/Handler.java": "package android.os; public class Handler { public Handler(Looper l){} public void post(Runnable r){r.run();} static final java.util.Map<Runnable,Long> tasks=new java.util.concurrent.ConcurrentHashMap<>();public void postDelayed(Runnable r,long ms){ tasks.put(r,SystemClock.now+ms); } public static void fire(){tasks.forEach((r,t)->{if(t<=SystemClock.now&&tasks.remove(r,t))r.run();});}public static void clear(){tasks.clear();} }",
"android/os/Environment.java": '''package android.os;
import java.io.File;
public class Environment {
 public static final String MEDIA_MOUNTED="mounted";
 public static String getExternalStorageState(){return MEDIA_MOUNTED;}
 public static File getExternalStorageDirectory(){return new File(System.getProperty("ykt.test.storage"),"external");}
}''',
"com/baidu/idl/main/facesdk/utils/PreferencesUtil.java": '''package com.baidu.idl.main.facesdk.utils;
import android.content.Context;
public class PreferencesUtil {
 public static String value="",batch="";
 public static void initPrefs(Context c){}
 public static String getString(String k,String d){return k.equals("activate_online_key")?value:k.equals("activate_batch_key")?batch:d;}
 public static void putString(String k,String v){if(k.equals("activate_online_key"))value=v;}
}''',
"com/baidu/idl/main/facesdk/callback/Callback.java": '''package com.baidu.idl.main.facesdk.callback;
public interface Callback {void onResponse(int error,String message);}''',
"com/baidu/idl/main/facesdk/FaceAuth.java": '''package com.baidu.idl.main.facesdk;
import android.content.Context;
import com.baidu.idl.main.facesdk.license.BDFaceLicenseAuthInfo;
public class FaceAuth {
 public static BDFaceLicenseAuthInfo info=new BDFaceLicenseAuthInfo();
 public static volatile int created;
 public BDFaceLicenseAuthInfo getAuthInfo(Context c){return info;}
 public int createInstance(){created++;return 0;}
}''',
"com/baidu/idl/main/facesdk/license/BDFaceLicenseAuthInfo.java": '''package com.baidu.idl.main.facesdk.license;
public class BDFaceLicenseAuthInfo {public String deviceId="",packageName="",licenseKey="";}''',
"com/baidu/vis/facecollect/license/AndroidLicenser.java": '''package com.baidu.vis.facecollect.license;
public class AndroidLicenser {
 public enum ErrorCode {SUCCESS, LICENSE_NOT_INIT_ERROR}
 private static final AndroidLicenser instance=new AndroidLicenser();
 public static volatile ErrorCode status=ErrorCode.LICENSE_NOT_INIT_ERROR;
 public static AndroidLicenser getInstance(){return instance;}
 public static volatile String actual="";
 public static volatile boolean reject;
 public BDLicenseAuthInfo authGetAuthInfo(android.content.Context c,int id){BDLicenseAuthInfo b=new BDLicenseAuthInfo();b.licenseKey=actual;return b;}
 public ErrorCode authFromMemory(android.content.Context c,String code,String[] pair,String name,int id){
  if(reject)return ErrorCode.LICENSE_NOT_INIT_ERROR;
  actual=code;return status=ErrorCode.SUCCESS;
 }
 public ErrorCode getAuthStatus(int algorithm){if(algorithm!=3)throw new AssertionError("wrong algorithm");return status;}
}''',
"com/example/authlibrary/BdFaceAuth.java": '''package com.example.authlibrary;
import android.content.Context;
import com.baidu.idl.main.facesdk.callback.Callback;
public class BdFaceAuth {public static volatile Callback callback;public static volatile String submitted,mode;
public static volatile int fingerprintReads;
public static volatile String id="real-vendor-interface-test-double";
public String getDeviceId(Context c){fingerprintReads++;return id;}
public static volatile Context onlineContext;public static volatile int calls;
public void initLicenseOnLine(Context c,String code,Callback cb){calls++;onlineContext=c;mode="online";submitted=code;callback=cb;}
public void initLicenseBatchLine(Context c,String code,Callback cb){mode="batch";submitted=code;callback=cb;}
public void initLicenseOffLine(Context c,Callback cb){mode="offline";submitted="";callback=cb;}
public void initLicenseOffLine(Context c,String path,String pref,Callback cb){mode="private-offline";submitted=path;callback=cb;}}
''',
"com/lingluren/yikatong/terminal/TerminalRuntime.java": '''package com.lingluren.yikatong.terminal;
import android.content.Context;
public class TerminalRuntime {public static final TerminalRuntime instance=new TerminalRuntime();public volatile int authorized;public volatile String backedUp="";
public static TerminalRuntime get(Context c){return instance;}public void sdkAuthorization(String status,String code){if(code!=null&&!code.isEmpty()){if(!status.equals("AUTHORIZED"))throw new AssertionError("unverified code uploaded");backedUp=code;}}
public void sdkAuthorization(String status){}
 public volatile boolean connected=true;
 public boolean syncConnected(){return connected;}
public void authorize(){authorized++;}
volatile String fingerprintSummary="";
void reportHardwareFingerprintSummary(String summary){fingerprintSummary=summary;}
volatile String owner="",locator="",envelope="",checksum="";
volatile int archives,finds;volatile boolean corrupt,switchOwner,conflict;
String licenseOwner(){return owner;}
volatile boolean denied,lost,paused;volatile int prechecks,replaced;
String licenseScope(){return owner.isEmpty()?"":"original-device";}
boolean beginLicenseChange(String who){if(!owner.equals(who))return false;return paused=true;}
void endLicenseChange(boolean ok){paused=false;}
TerminalLicensePacket.Reply replaceLicense(String who,String old,String code,String sum,String loc,String box,String proof,boolean check)throws Exception{
 if(!proof.equals("a".repeat(64)))throw new AssertionError("proof not retained for retry");
 if(who.isEmpty()||!who.equals(owner)||old.equals(sum)||!sum.equals(TerminalLicensePacket.checksum(code)))throw new AssertionError("bad replacement");
 if(check){prechecks++;if(denied)throw new IllegalArgumentException("原码不一致");return new TerminalLicensePacket.Reply("ELIGIBLE","","","");}
 if(!owner.equals("session-rotate"))throw new AssertionError("wrong account");
 replaced++;
 if(lost)throw new java.io.IOException("receipt lost");
 return new TerminalLicensePacket.Reply("READY","SQ00000002",corrupt?"":box,sum);
}
TerminalLicensePacket.Reply licenseExchange(String user,String sum,String loc,String box){
 if(user.isEmpty()||!user.equals(owner))throw new AssertionError("wrong owner");
 if(!sum.isEmpty()){
   if(++archives==1)return new TerminalLicensePacket.Reply("WAITING","","","");
   if(box.length()!=94||loc.length()!=64||sum.length()!=64||box.contains(backedUp)||loc.contains(com.example.authlibrary.BdFaceAuth.id))throw new AssertionError("invalid backup");
   if(envelope.isEmpty()){locator=loc;envelope=box;checksum=sum;}
 }else{
   finds++;
   if(!locator.equals(loc))return new TerminalLicensePacket.Reply("NOT_FOUND","","","");
   if(switchOwner)owner="switched";
   if(conflict)return new TerminalLicensePacket.Reply("CHECK","","","");
 }
 return new TerminalLicensePacket.Reply("READY","SQ00000001",corrupt?(envelope.charAt(0)=='0'?"a":"0")+envelope.substring(1):envelope,checksum);
}}
''',
"com/lingluren/yikatong/terminal/LicensePersistenceTest.java": '''package com.lingluren.yikatong.terminal;
import android.content.Context;import com.example.authlibrary.BdFaceAuth;import com.baidu.idl.main.facesdk.utils.PreferencesUtil;import com.baidu.idl.main.facesdk.callback.Callback;
import com.baidu.idl.main.facesdk.FaceAuth;
import com.baidu.vis.facecollect.license.AndroidLicenser;
import java.lang.reflect.*;import java.util.*;import java.util.concurrent.*;import java.util.function.BooleanSupplier;
public class LicensePersistenceTest {
 static final List<TerminalLicenseManager> managers=new ArrayList<>();
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
 static void waitFor(BooleanSupplier condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(4);while(!condition.getAsBoolean()){if(System.nanoTime()>end)throw new AssertionError("callback timed out");Thread.sleep(2);}}
 static TerminalLicenseManager fresh(Context c)throws Exception{Constructor<TerminalLicenseManager> k=TerminalLicenseManager.class.getDeclaredConstructor(Context.class);k.setAccessible(true);TerminalLicenseManager m=k.newInstance(c);managers.add(m);return m;}
 static String saved(Context c){return c.getSharedPreferences("terminal_license",0).getString("successful_code","");}
 static Callback begin(TerminalLicenseManager m,String code)throws Exception{BdFaceAuth.callback=null;check(code==null?m.tryAutomatic():m.start(code),"activation started");waitFor(()->BdFaceAuth.callback!=null);return BdFaceAuth.callback;}
 static void candidate(String code)throws Exception{
  java.io.File dir=BdFaceAuth.onlineContext.getFilesDir();
  java.nio.file.Files.write(new java.io.File(dir,"license.key").toPath(),code.getBytes());
  java.nio.file.Files.write(new java.io.File(dir,"license.ini").toPath(),new byte[]{1});
 }
 static void rotation(String prior)throws Exception{
  String next="NEW1-NEW2-NEW3-NEW5";
  TerminalRuntime rt=TerminalRuntime.instance;rt.owner="";rt.corrupt=false;rt.conflict=false;rt.switchOwner=false;
  Context app=new Context();TerminalLicenseManager m=fresh(app);
  begin(m,prior).onResponse(0,"");waitFor(()->m.state().authorized()&&saved(app).equals(prior));
  AndroidLicenser.status=AndroidLicenser.ErrorCode.SUCCESS;AndroidLicenser.actual=prior;
  rt.owner="session-rotate";rt.denied=true;
  int calls=BdFaceAuth.calls;
  check(m.replace(next,"a".repeat(64)),"preflight started");waitFor(()->!m.replacing());
  check(m.state().authorized()&&saved(app).equals(prior)&&BdFaceAuth.calls==calls,"failed preflight consumed a code");
  rt.denied=false;
  BdFaceAuth.callback=null;check(m.replace(next,"a".repeat(64))&&!m.replace(next,"a".repeat(64)),"single flight");
  waitFor(()->BdFaceAuth.callback!=null);
  check(rt.paused&&BdFaceAuth.onlineContext.getFilesDir().getParentFile().equals(app.getFilesDir()),"old license files at risk");
  Callback stale=BdFaceAuth.callback;stale.onResponse(290002,"");waitFor(()->!m.replacing());
  check(m.state().authorized()&&!rt.paused&&rt.replaced==0&&saved(app).equals(prior),"invalid serial damaged old license");
  BdFaceAuth.callback=null;check(m.replace(next,"a".repeat(64)),"retry correctly");waitFor(()->BdFaceAuth.callback!=null);
  candidate(next);AndroidLicenser.reject=true;stale.onResponse(0,"");BdFaceAuth.callback.onResponse(0,"");
  waitFor(()->!m.replacing());check(m.state().authorized()&&rt.replaced==0&&saved(app).equals(prior),"native status for old code accepted");
  AndroidLicenser.reject=false;rt.lost=true;BdFaceAuth.callback=null;
  check(m.replace(next,"a".repeat(64)),"replace before expiration");waitFor(()->BdFaceAuth.callback!=null);
  candidate(next);AndroidLicenser.actual=next;app.failAfterMemory=true;
  BdFaceAuth.callback.onResponse(0,"");BdFaceAuth.callback.onResponse(290002,"");
  waitFor(()->!m.replacing());
  calls=BdFaceAuth.calls;
  check(!rt.paused&&!m.state().authorized()&&m.replacementPending()&&!m.canReplace()
        &&saved(app).equals(prior)&&rt.replaced==0,"commit failure leaked candidate");
  check(m.tryAutomatic(),"retry verification at low storage");
  waitFor(()->!m.state().busy());
  check(m.replacementPending()&&saved(app).equals(prior)&&rt.replaced==0,"lost journal on disk retry");
  app.failAfterMemory=false;check(m.tryAutomatic(),"retry verification after freeing storage");
  waitFor(()->m.replacementPending()&&m.canRetryBackup()&&rt.replaced==1);
  check(BdFaceAuth.calls==calls,"disk retry repeated activation");
  check(saved(app).equals(next)&&m.state().authorized()&&!m.canReplace()&&!rt.backedUp.equals(next),"pending receipt overwritten");
  calls=BdFaceAuth.calls;
  rt.lost=false;rt.corrupt=true;m.retryBackup();waitFor(()->rt.replaced==2&&m.canRetryBackup());
  check(m.replacementPending()&&BdFaceAuth.calls==calls,"bad backup response accepted");
  rt.corrupt=false;TerminalLicenseManager boot=fresh(app);
  check(boot.tryAutomatic(),"restart pending");
  waitFor(()->boot.backupStatus().contains("SQ00000002"));
  check(boot.state().authorized()&&!boot.replacementPending()&&BdFaceAuth.calls==calls&&rt.replaced==3,"restart repeated activation");
  // A stale native flag must not cause the old serial to win after a reboot.
  AndroidLicenser.actual=prior;rt.owner="";
  TerminalLicenseManager reopened=fresh(app);reopened.tryAutomatic();
  waitFor(()->reopened.state().authorized());
  check(AndroidLicenser.actual.equals(next)&&BdFaceAuth.calls==calls,"restart did not verify the selected license");
  // Already expired. Use the previous confirmed serial, never the generic first activation path.
  Context expired=new Context();rt.owner="";
  expired.getSharedPreferences("terminal_license",0).edit().putString("successful_code",prior)
      .putString("verified_single_v1",TerminalLicensePacket.checksum(prior)).commit();
  AndroidLicenser.status=AndroidLicenser.ErrorCode.LICENSE_NOT_INIT_ERROR;
  TerminalLicenseManager gone=fresh(expired);begin(gone,null).onResponse(11,"");waitFor(()->!gone.state().busy());
  check(gone.canReplace()&&!gone.state().authorized(),"expired serial cannot be replaced");
  rt.owner="session-rotate";BdFaceAuth.callback=null;check(gone.replace(next,"a".repeat(64)),"replace expired");
  waitFor(()->BdFaceAuth.callback!=null);candidate(next);calls=BdFaceAuth.calls;
  TerminalLicenseManager recovered=fresh(expired);
  check(recovered.tryAutomatic(),"interrupted callback recovery");
  waitFor(()->recovered.backupStatus().contains("SQ00000002"));
  check(recovered.state().authorized()&&BdFaceAuth.calls==calls&&saved(expired).equals(next),"recovery consumed extra activation");
  // A delayed vendor callback may be lost even though the candidate files
  // and SDK have already converged. Neither is sufficient on its own.
  android.os.Handler.clear();
  Context delayed=new Context();
  rt.owner="";AndroidLicenser.status=AndroidLicenser.ErrorCode.LICENSE_NOT_INIT_ERROR;
  AndroidLicenser.actual="";
  TerminalLicenseManager changing=fresh(delayed);
  begin(changing,prior).onResponse(0,"");waitFor(()->changing.state().authorized()&&saved(delayed).equals(prior));
  rt.owner="session-rotate"; AndroidLicenser.status=AndroidLicenser.ErrorCode.SUCCESS;
  AndroidLicenser.actual=prior;
  BdFaceAuth.callback=null;check(changing.replace(next,"a".repeat(64)),"delayed replacement");
  waitFor(()->BdFaceAuth.callback!=null);candidate(next);calls=BdFaceAuth.calls;
  Callback lost=BdFaceAuth.callback;
  android.os.SystemClock.advance(TerminalActivationGate.ONLINE_MS);
  waitFor(()->"SLOW".equals(changing.state().phase));Thread.sleep(20);
  check(rt.paused&&!changing.state().authorized()&&saved(delayed).equals(prior),"old native status confirmed replacement");
  AndroidLicenser.actual=next;
  android.os.SystemClock.advance(16_000);
  waitFor(()->changing.backupStatus().contains("SQ00000002"));
  lost.onResponse(290002,"");Thread.sleep(20);
  check(!rt.paused&&changing.state().authorized()&&saved(delayed).equals(next)&&calls==BdFaceAuth.calls,"late error changed verified replacement");
  System.out.println("PASS: existing and expired serial, denied preflight, duplicate tap, vendor rejection, old active key, interrupted write, lost receipt, backup replay on restart");
 }
 static void recovery(String good)throws Exception{
  android.os.Handler.clear();
  TerminalRuntime.instance.owner="";
  AndroidLicenser.status=AndroidLicenser.ErrorCode.LICENSE_NOT_INIT_ERROR;
  AndroidLicenser.actual="";
  PreferencesUtil.value=good;
  Context c=new Context();
  check(c.getFilesDir().mkdirs(),"storage");
  new java.io.File(c.getFilesDir(),"license.key").createNewFile();
  new java.io.File(c.getFilesDir(),"license.ini").createNewFile();
  TerminalLicenseManager m=fresh(c);
  int calls=BdFaceAuth.calls;
  Callback lost=begin(m,null);
  android.os.SystemClock.advance(TerminalActivationGate.LOCAL_MS-1);
  check(m.state().busy(),"early timeout");
  android.os.SystemClock.advance(1);
  check(!m.state().busy()&&m.state().error==TerminalActivationGate.LOCAL_TIMEOUT,"missing file callback");
  android.os.SystemClock.advance(TerminalActivationGate.retryDelay(0));
  waitFor(()->BdFaceAuth.callback!=lost);
  Callback current=BdFaceAuth.callback;
  lost.onResponse(0,"");
  Thread.sleep(30);
  check(!m.state().authorized()&&m.state().busy()&&calls==BdFaceAuth.calls,"old offline reply leaked across attempts");
  current.onResponse(0,"");
  waitFor(()->m.state().authorized());
  android.os.Handler.clear();
  Context clean=new Context();
  final TerminalLicenseManager online=fresh(clean);
  Callback late=begin(online,null);
  check(BdFaceAuth.calls==++calls,"one online method");
  android.os.SystemClock.now+=TerminalActivationGate.ONLINE_MS+4000;
  online.refreshConfirmedAuthorization(); // suspended timer, wake before handler fires
  waitFor(()->!online.state().busy()&&online.state().generation>=2);
  for(int i=0;i<20;i++)online.networkAvailable();
  check(!online.start(good)&&calls==BdFaceAuth.calls&&!online.state().authorized(),"no resubmission");
  late.onResponse(0,"");
  Thread.sleep(30);
  check(!online.state().authorized()&&saved(clean).isEmpty(),"late success must not save or authorize");
  AndroidLicenser.status=AndroidLicenser.ErrorCode.SUCCESS;
  android.os.SystemClock.now+=3000;
  online.networkAvailable();
  waitFor(()->online.state().authorized());
  check(calls==BdFaceAuth.calls&&saved(clean).isEmpty(),"only genuine native recovery");
  late.onResponse(290002,"");
  android.os.SystemClock.advance(100000);
  check(online.state().authorized(),"stale callback or timer replaced newer result");
  android.os.Handler.clear();
  AndroidLicenser.status=AndroidLicenser.ErrorCode.LICENSE_NOT_INIT_ERROR;
  PreferencesUtil.value=good;
  TerminalLicenseManager transientFailure=fresh(new Context());
  Callback offline=begin(transientFailure,null);
  offline.onResponse(1009,"");
  waitFor(()->!transientFailure.state().busy());Thread.sleep(20);
  transientFailure.networkAvailable();
  waitFor(()->BdFaceAuth.callback!=offline);
  check(BdFaceAuth.calls==calls+2,"transport retry not coalesced");
  Callback permanent=BdFaceAuth.callback;
  permanent.onResponse(290002,"");
  waitFor(()->!transientFailure.state().busy());
  transientFailure.networkAvailable();android.os.SystemClock.advance(120000);
  check(transientFailure.state().error==290002&&BdFaceAuth.calls==calls+2,"invalid license retried");
  android.os.Handler.clear();
  TerminalRuntime.instance.connected=false;
  int beforeOffline=BdFaceAuth.calls;
  TerminalLicenseManager disconnected=fresh(new Context());
  check(disconnected.tryAutomatic(),"offline start");
  waitFor(()->!disconnected.state().busy());
  check(disconnected.state().error==TerminalActivationGate.LOOKUP_TIMEOUT&&BdFaceAuth.calls==beforeOffline,"offline submitted an activation");
  TerminalRuntime.instance.connected=true;
  Thread.sleep(20);
  disconnected.networkAvailable();
  waitFor(()->BdFaceAuth.calls==beforeOffline+1);
  Callback timeout=BdFaceAuth.callback;
  android.os.SystemClock.advance(TerminalActivationGate.ONLINE_MS);
  disconnected.networkAvailable();
  waitFor(()->!disconnected.state().busy());
  check(BdFaceAuth.calls==beforeOffline+1&&!disconnected.state().authorized(),"uncertain activation repeated");
  timeout.onResponse(1009,"");waitFor(()->!disconnected.waitingForOnline());
  android.os.SystemClock.now+=3000;
  disconnected.networkAvailable();
  waitFor(()->BdFaceAuth.calls==beforeOffline+2);
  check(!disconnected.state().authorized(),"transport error counted as success");
  // A weak route must not spin. Local checks continue while a new route
  // can recover a previously confirmed transport failure.
  for(int attempt=1;attempt<=4;attempt++){
    int n=BdFaceAuth.calls;
    BdFaceAuth.callback.onResponse(1011,"");
    waitFor(()->!disconnected.state().busy());Thread.sleep(20);
    android.os.SystemClock.advance(62000);
    if(attempt<4)waitFor(()->BdFaceAuth.calls==n+1);
    else {Thread.sleep(30);check(BdFaceAuth.calls==n,"transport attempts not bounded");}
  }
  check(!disconnected.state().authorized(),"transport failure authorized");
  int bounded=BdFaceAuth.calls;
  android.os.SystemClock.now+=3000;
  disconnected.networkAvailable();
  waitFor(()->BdFaceAuth.calls==bounded+1);
  BdFaceAuth.callback.onResponse(0,"");
  waitFor(()->disconnected.state().authorized());
  check(BdFaceAuth.calls==bounded+1,"network retry duplicated");
  System.out.println("PASS: local and online deadline, sleep/resume, route change, stale callback, native confirmation and permanent failure");
 }
 public static void main(String[] args)throws Exception{try{
  String good="ABCD-EF12-GH34-JK56",bad="WRNG-WRNG-WRNG-WRNG";
  Context c=new Context();PreferencesUtil.value=good;TerminalLicenseManager m=fresh(c);
  Callback legacy=begin(m,null);
  check(BdFaceAuth.mode.equals("online")&&BdFaceAuth.submitted.equals(good),"upgrade reuses legacy local SDK key");
  legacy.onResponse(1009,"");waitFor(()->!m.state().busy());
  Callback failed=begin(m,bad);failed.onResponse(290004,"");waitFor(()->!m.state().busy());
  check(PreferencesUtil.value.equals(good)&&TerminalRuntime.instance.backedUp.isEmpty(),"failed candidate cannot replace or upload saved code");
  Callback accepted=begin(m,good);failed.onResponse(0,"");Thread.sleep(20);check(!m.state().authorized(),"old callback cannot authorize new request");
  accepted.onResponse(0,"");waitFor(()->TerminalRuntime.instance.authorized==1);
  check(saved(c).equals(good)&&TerminalRuntime.instance.backedUp.equals(good),"successful code committed before backup and authorize");
  accepted.onResponse(290002,"");Thread.sleep(20);check(m.state().authorized(),"duplicate failure cannot revoke success");
  PreferencesUtil.value="";TerminalLicenseManager restarted=fresh(c);
  Callback retry=begin(restarted,null);check(BdFaceAuth.submitted.equals(good),"process restart reuses committed code even without vendor prefs");retry.onResponse(1009,"");waitFor(()->!restarted.state().busy());
  check(saved(c).equals(good),"network failure preserves saved key");
  c.failCommit=true;Callback disk=begin(restarted,good);disk.onResponse(0,"");
  waitFor(()->TerminalRuntime.instance.authorized==2);
  check(restarted.state().authorized()&&restarted.persistenceWarning().contains("-2003"),"bookkeeping failure must not revoke actual SDK authorization");
  PreferencesUtil.value="";
  Context clean=new Context();TerminalLicenseManager reinstall=fresh(clean);
  BdFaceAuth.callback=null;check(reinstall.tryAutomatic(),"SDK status and files check");
  waitFor(()->!reinstall.state().busy());
  check(BdFaceAuth.callback==null&&reinstall.hardwareFingerprintSummary().isEmpty(),"no authorization materials must not start a blocked fingerprint call");
  check(!reinstall.state().authorized()&&saved(clean).isEmpty()&&reinstall.state().error==1005,"empty summary or missing SDK cache was accepted");
  check(TerminalActivationGate.describe(1005).contains("没有可读取的算法授权文件"),"1005 must explain the actual cause");
  reinstall.refreshHardwareFingerprint();
  waitFor(()->!reinstall.hardwareFingerprintSummary().isEmpty());
  waitFor(()->reinstall.hardwareFingerprintSummary().equals(TerminalRuntime.instance.fingerprintSummary));
  check(!reinstall.state().authorized()&&BdFaceAuth.callback==null&&TerminalRuntime.instance.backedUp.equals(good),
    "reading the diagnostic identity must not activate or replace a reported code");
  Callback restored=begin(reinstall,good);restored.onResponse(0,"");waitFor(()->TerminalRuntime.instance.authorized==3);
  check(saved(clean).equals(good),"explicit first code requires actual algorithm callback");
  PreferencesUtil.value="";PreferencesUtil.batch="BATCH-ENTITLEMENT";
  TerminalRuntime.instance.backedUp="";
  TerminalLicenseManager batched=fresh(new Context());Callback batch=begin(batched,null);
  check(BdFaceAuth.mode.equals("batch")&&BdFaceAuth.submitted.equals(PreferencesUtil.batch),"retained SDK batch entitlement was ignored");
  batch.onResponse(0,"");waitFor(()->TerminalRuntime.instance.authorized==4);
  check(TerminalRuntime.instance.backedUp.isEmpty(),"batch entitlement was reported as a per-device code");
  PreferencesUtil.batch="";
  Context privateStorage=new Context();
  check(privateStorage.getFilesDir().mkdirs(),"fixture directory");
  check(new java.io.File(privateStorage.getFilesDir(),"license.key").createNewFile(),"local key fixture");
  check(new java.io.File(privateStorage.getFilesDir(),"license.ini").createNewFile(),"local info fixture");
  PreferencesUtil.value=good;
  int previousReads=BdFaceAuth.fingerprintReads;
  TerminalLicenseManager privateFiles=fresh(privateStorage);Callback local=begin(privateFiles,null);
  check(BdFaceAuth.mode.equals("private-offline")&&BdFaceAuth.fingerprintReads==previousReads,"startup must verify its private license before online or separate fingerprint checks");
  local.onResponse(0,"");waitFor(()->TerminalRuntime.instance.authorized==5);
  check(saved(privateStorage).equals(good)&&privateFiles.authorizationSource().equals("本机授权文件"),"verified SDK-local code was not retained");
  TerminalLicenseManager rejectedStored=fresh(privateStorage);
  Callback localFailure=begin(rejectedStored,null);
  localFailure.onResponse(4,"");waitFor(()->BdFaceAuth.callback!=localFailure);
  check(BdFaceAuth.mode.equals("online")&&BdFaceAuth.submitted.equals(good),"rejected file should fall back once to the saved code");
  localFailure.onResponse(0,"");Thread.sleep(20);
  check(!rejectedStored.state().authorized(),"late file callback authorized another route");
  BdFaceAuth.callback.onResponse(1009,"");waitFor(()->!rejectedStored.state().busy());
  PreferencesUtil.value="";TerminalRuntime.instance.backedUp="";
  FaceAuth.info.deviceId="real-vendor-interface-test-double";FaceAuth.info.packageName="different.app";FaceAuth.info.licenseKey=good;
  TerminalLicenseManager otherPackage=fresh(new Context());BdFaceAuth.callback=null;
  check(otherPackage.tryAutomatic(),"foreign package check");waitFor(()->!otherPackage.state().busy());
  check(BdFaceAuth.callback==null&&otherPackage.state().error==1005,"native authorization from another package was submitted");
  Context sdkReported=new Context();FaceAuth.info.packageName=sdkReported.getPackageName();
  TerminalLicenseManager nativeInfo=fresh(sdkReported);Callback candidate=begin(nativeInfo,null);
  check(BdFaceAuth.mode.equals("online")&&BdFaceAuth.submitted.equals(good),"verified candidate was not given to the SDK");
  check(!nativeInfo.state().authorized()&&TerminalRuntime.instance.backedUp.isEmpty(),"native metadata alone authorized or reported a code");
  candidate.onResponse(0,"");waitFor(()->TerminalRuntime.instance.authorized==6);
  check(saved(sdkReported).equals(good)&&TerminalRuntime.instance.backedUp.equals(good),"native candidate requires callback before inventory reporting");
  TerminalRuntime.instance.backedUp="";
  AndroidLicenser.status=AndroidLicenser.ErrorCode.SUCCESS;
  TerminalLicenseManager alreadyLicensed=fresh(new Context());BdFaceAuth.callback=null;
  check(alreadyLicensed.tryAutomatic(),"native status check started");
  waitFor(()->TerminalRuntime.instance.authorized==7);
  check(alreadyLicensed.state().authorized()&&BdFaceAuth.callback==null&&TerminalRuntime.instance.backedUp.isEmpty()&&FaceAuth.created==1,"native licensed state must start the engine without a new activation callback or reporting an unverified serial");
  AndroidLicenser.status=AndroidLicenser.ErrorCode.LICENSE_NOT_INIT_ERROR;
  PreferencesUtil.value="";FaceAuth.info.licenseKey="";
  TerminalLicenseManager nativeDuringCallback=fresh(new Context());Callback pending=begin(nativeDuringCallback,good);
  AndroidLicenser.status=AndroidLicenser.ErrorCode.SUCCESS;pending.onResponse(1005,"");
  waitFor(()->TerminalRuntime.instance.authorized==8);
  check(nativeDuringCallback.state().authorized(),"callback error incorrectly overrode actual SDK success");
  AndroidLicenser.status=AndroidLicenser.ErrorCode.LICENSE_NOT_INIT_ERROR;
  TerminalLicenseManager nativeAfterResume=fresh(new Context());
  check(nativeAfterResume.tryAutomatic(),"start without files");waitFor(()->!nativeAfterResume.state().busy());
  AndroidLicenser.status=AndroidLicenser.ErrorCode.SUCCESS;nativeAfterResume.refreshConfirmedAuthorization();
  waitFor(()->TerminalRuntime.instance.authorized==9);
  check(nativeAfterResume.state().authorized(),"foreground check ignored SDK success");
  AndroidLicenser.status=AndroidLicenser.ErrorCode.LICENSE_NOT_INIT_ERROR;
  PreferencesUtil.value="";FaceAuth.info.licenseKey="";
  TerminalRuntime rt=TerminalRuntime.instance;rt.owner="current";rt.backedUp="";
  TerminalLicenseManager brandNew=fresh(new Context());BdFaceAuth.callback=null;
  check(brandNew.tryAutomatic(),"fresh login");waitFor(()->!brandNew.state().busy());
  check(BdFaceAuth.callback==null&&rt.finds==1&&brandNew.recoveryMessage().contains("首次使用"),"first activation shouldn't borrow another phone's license");
  Callback entered=begin(brandNew,good);check(rt.archives==0,"unverified key archived");
  entered.onResponse(0,"");waitFor(()->brandNew.backupStatus().contains("可自动找回"));
  check(rt.archives==2&&brandNew.backupStatus().contains("SQ00000001")&&!brandNew.backupStatus().contains(good),"lost receipt or wrong number");
  TerminalLicensePacket packet=new TerminalLicensePacket(clean.getPackageName(),BdFaceAuth.id);
  check(packet.open(rt.envelope,rt.checksum).equals(good),"sealed box");
  check(!rt.envelope.equals(packet.seal(good)),"reused encryption nonce");
  try{new TerminalLicensePacket(clean.getPackageName(),"different-device-id").open(rt.envelope,rt.checksum);throw new AssertionError("foreign device decrypted");}catch(java.security.GeneralSecurityException expected){}
  try{packet.open(rt.envelope,TerminalLicensePacket.checksum(bad));throw new AssertionError("bad checksum");}catch(java.security.GeneralSecurityException expected){}
  rt.owner="new-registration";PreferencesUtil.value="";rt.backedUp="";
  TerminalLicenseManager recovered=fresh(new Context());Callback again=begin(recovered,null);
  check(!recovered.state().authorized()&&rt.backedUp.isEmpty()&&BdFaceAuth.submitted.equals(good)&&BdFaceAuth.mode.equals("online"),"recovery bypassed SDK");
  again.onResponse(1009,"");waitFor(()->!recovered.state().busy());
  check(!recovered.state().authorized()&&rt.backedUp.isEmpty()&&rt.archives==2,"remote backup authorized a rejected callback");
  BdFaceAuth.callback=null;check(recovered.findOriginal(),"find retry");waitFor(()->BdFaceAuth.callback!=null);
  BdFaceAuth.callback.onResponse(0,"");waitFor(()->recovered.backupStatus().contains("可自动找回"));
  check(rt.archives==3&&recovered.state().authorized()&&recovered.authorizationSource().equals("找回原授权")&&recovered.backupStatus().contains("SQ00000001"),"new registration didn't retain original");
  PreferencesUtil.value="";rt.backedUp="";
  AndroidLicenser.status=AndroidLicenser.ErrorCode.SUCCESS;
  TerminalLicenseManager retained=fresh(new Context());BdFaceAuth.callback=null;
  check(retained.tryAutomatic(),"native check");
  waitFor(()->retained.backupStatus().contains("已核对原机备份"));
  check(retained.state().authorized()&&rt.archives==3&&rt.backedUp.isEmpty()&&BdFaceAuth.callback==null,"existing license should not reactivate or report a candidate");
  AndroidLicenser.status=AndroidLicenser.ErrorCode.LICENSE_NOT_INIT_ERROR;
  TerminalLicenseManager interrupted=fresh(new Context());
  Callback interruptedCallback=begin(interrupted,good);
  rt.owner="replacement-session";
  interruptedCallback.onResponse(0,"");waitFor(()->interrupted.backupStatus().contains("账号已变更"));
  check(rt.archives==3&&rt.backedUp.isEmpty(),"late callback shared the activation with another account");
  PreferencesUtil.value="";
  for(int scenario=0;scenario<4;scenario++){
    rt.owner="other-"+scenario;rt.corrupt=scenario==0;rt.switchOwner=scenario==1;rt.conflict=scenario==2;
    if(scenario==3)BdFaceAuth.id="another-id-on-the-same-model";
    TerminalLicenseManager rejected=fresh(new Context());BdFaceAuth.callback=null;
    check(rejected.tryAutomatic(),"guard starts");waitFor(()->!rejected.state().busy());
    check(!rejected.state().authorized()&&BdFaceAuth.callback==null&&rt.backedUp.isEmpty()&&!rejected.recoveryMessage().isEmpty(),"identity, tamper or ownership guard failed "+scenario);
  }
  System.out.println("PASS: first backup, delayed receipt, same-device reinstall, original serial, real callback gate, wrong-device and tamper rejection");
  rotation(good);
  recovery(good);
  for(int error:new int[]{1005,1007,1006,1009,1011,1010,290004,290009,290002,290003,290008,11,290006,7,8,9,14,12,13,-2001,-2002,-2003,999}){
   String text=TerminalActivationGate.describe(error);check(!text.contains("百度")&&!text.contains("SDK"),"product terms in errors");}
  System.out.println("PASS: SDK-local automatic modes, first-time input, code retention, stale callbacks, save failure and per-device-only reporting");
 }finally{for(TerminalLicenseManager m:managers){Field f=TerminalLicenseManager.class.getDeclaredField("worker");f.setAccessible(true);((ScheduledExecutorService)f.get(m)).shutdownNow();}}}
}''',
}

with tempfile.TemporaryDirectory(prefix="ykt-license-") as directory:
    root = Path(directory)
    files = []
    for name, source in SOURCES.items():
        path = root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(source, encoding="utf-8")
        files.append(str(path))
    production = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
    compiler = ["javac"] if shutil.which("javac") else ["java", "com.sun.tools.javac.Main"]
    subprocess.run([*compiler, "-encoding", "UTF-8", "-d", str(root), *files,
                    str(production / "TerminalActivationGate.java"), str(production / "TerminalLicensePacket.java"), str(production / "TerminalLicenseChange.java"), str(production / "TerminalLicenseManager.java")], check=True)
    subprocess.run(["java", f"-Dykt.test.storage={root / 'storage'}", "-cp", str(root),
                    "com.lingluren.yikatong.terminal.LicensePersistenceTest"], check=True, timeout=20)
