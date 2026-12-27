"""Exercise the real precheck gate and queue with delayed camera/SDK callbacks."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = (root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalRuntime.java").read_text(encoding="utf8")

def section(start, end):
    offset = source.index(start)
    return source[offset:source.index(end, offset)]

frame = section("    public void frame(", "    private volatile long nextPrecheckFrame;")
assert frame.index("precheckFrame(bytes,width,height,rotation);return;") < frame.index("engine.identify(")
assert "if(!scanning||!ready()||epoch!=viewEpoch||!engine.ready())return;" in frame
methods = section("    private volatile JSONObject preparingOwner;", "    public synchronized void beginSettings(")
methods += section("    private volatile long nextPrecheckFrame;", "    private void recognitionTimedOut(")
methods += section("    private static String guidance(", "    private void localFeedback(")
methods += section("    private JSONObject restoreBinding;", "        JSONObject binding=client.request(")
methods += '        throw new AssertionError("unexpected rebind");\n    }\n'
main = r"""
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
class PrecheckRuntimeTest {
    static class SystemClock {static long now=25000;static long elapsedRealtime(){return now;}}
    static class JSONObject extends HashMap<String,Object>{
        String optString(String key){return (String)getOrDefault(key,"");}
        boolean optBoolean(String key){return Boolean.TRUE.equals(get(key));}
    }
    static class TerminalEndpointPolicy {static boolean samePlatform(String a,String b){return a.equals(b);}}
    static class Store {
        int reads;
        String id="local";
        String metadata(String key,String ignored){reads++;return key.equals("library_id")?id:"platform";}
    }
    static class Engine {
        boolean loading=true;int checks;
        boolean loading(){return loading;}boolean ready(){return !loading;}
        byte[] seen;
        String precheck(byte[] bytes,int w,int h,int rotation){
            checks++;seen=bytes;return "PRECHECK_OK";
        }
    }
    static class Queue {
        Runnable queued;
        boolean accept=true;
        boolean offer(Runnable task,long ms,Runnable timeout){
            if(!accept)return false;
            if(queued!=null||ms!=15000)throw new AssertionError();
            queued=task;return true;
        }
        void run(){Runnable task=queued;queued=null;task.run();}
    }
    static class Main {Runnable task;void post(Runnable r){task=r;}}
    static class Listener {int hints;void diagnostics(String s){hints++;}}
    boolean hasSession=true,authorized=true,platformSynced=true,scanning=true;
    boolean ready,failed,review,libraryResetPending,signingIn,loginExpired,changingLicense,
        restoringRecords,settingsOpen,blocked,wrongNetwork;
    long viewEpoch=12,networkEpoch=5,readyNetworkEpoch=5,lastHeartbeat=24000,pendingEvents;
    long loadTotal=1282,loadedFaces=563;
    Object networkIdentity=new Object();int activeMode;
    final Engine engine=new Engine();final Store store=new Store();final Queue algorithms=new Queue();
    final Listener listener=new Listener();final Main main=new Main();
    final AtomicBoolean frameQueued=new AtomicBoolean();
    JSONObject session=new JSONObject(),uiProfile=new JSONObject();
    boolean ready(){return ready;}
    boolean hasReview(){return review;}
    boolean libraryFailed(){return failed;}
    boolean canValidateRecognitionNetwork(){return true;}
    String appBlockedReason(){return blocked?"stop":"";}
    boolean hasCurrentNetwork(long generation){return !wrongNetwork&&generation==networkEpoch;}
    void refreshNetwork(){scanning=false;}
    void recognitionTimedOut(){throw new AssertionError();}
    PrecheckRuntimeTest verifyModes(){return this;}
    boolean allows(int mode){return mode==0;}
    __METHODS__
    PrecheckRuntimeTest(){
        session.put("state","ACTIVE");session.put("resetDone",true);
        session.put("libraryMode","SHARED");session.put("libraryId","local");session.put("origin","platform");
        uiProfile.put("precheckAllowed",true);preparingOwner=session;lastRestoreProgress=24999;
    }
    void take(){precheckFrame(new byte[]{42},1,1,0);}
    public static void main(String[] args)throws Exception{
        PrecheckRuntimeTest t=new PrecheckRuntimeTest();
        assert t.canStartScan()&&!t.ready()&&t.preparingScan();
        t.ensureSharedLibrary();t.ensureSharedLibrary();assert t.store.reads==2;
        SystemClock.now+=1000;t.ensureSharedLibrary();assert t.store.reads==4;
        t.engine.loading=false;t.store.id="wrong";
        try{t.ensureSharedLibrary();throw new AssertionError("changed library accepted");}
        catch(IllegalStateException expected){}
        t=new PrecheckRuntimeTest();t.take();t.take();t.algorithms.run();t.main.task.run();
        assert t.listener.hints==1&&t.engine.checks==1&&t.engine.seen[0]==0&&!t.frameQueued.get();
        t.take();assert t.algorithms.queued==null;
        SystemClock.now+=300;t.take();t.engine.loading=false;
        assert t.preparingScan() : "no gap between last row and platform approval";
        t.ready=true;t.preparingOwner=null;t.algorithms.run();
        assert t.engine.checks==1&&!t.frameQueued.get() : "queued precheck promoted";
        t=new PrecheckRuntimeTest();t.take();t.algorithms.run();t.viewEpoch++;t.main.task.run();
        assert t.listener.hints==0 : "old camera callback was shown";
        t=new PrecheckRuntimeTest();t.wrongNetwork=true;t.take();t.algorithms.run();t.main.task.run();
        assert !t.scanning&&t.engine.checks==0;
        t=new PrecheckRuntimeTest();t.algorithms.accept=false;t.take();assert !t.frameQueued.get();
        for(int i=0;i<21;i++){
            t=new PrecheckRuntimeTest();
            switch(i){
             case 0:t.authorized=false;break;case 1:t.session=new JSONObject();break;
             case 2:t.pendingEvents=1;break;case 3:t.review=true;break;
             case 4:t.loginExpired=true;break;case 5:t.failed=true;break;
             case 6:t.changingLicense=true;break;case 7:t.libraryResetPending=true;break;
             case 8:t.settingsOpen=true;break;case 9:t.networkEpoch++;break;
             case 10:t.platformSynced=false;break;case 11:t.blocked=true;break;
             case 12:t.uiProfile.clear();break;case 13:t.networkIdentity=null;break;
             case 14:t.restoringRecords=true;break;case 15:t.loadTotal=0;break;
             case 16:t.session.put("state","DRAINING");break;case 17:t.session.put("resetDone",false);break;
             case 18:t.lastRestoreProgress=SystemClock.now-15000;break;
             case 19:t.lastHeartbeat=SystemClock.now-30000;break;case 20:t.signingIn=true;
            }
            t.take();assert !t.canStartScan()&&t.algorithms.queued==null : i;
        }
        System.out.println("PASS 563/1282 at 24s, fresh progress, 21 barriers, binding, queue handoff, stale frame and UI callbacks");
    }
}
"""
with tempfile.TemporaryDirectory() as folder:
    java = Path(folder) / "PrecheckRuntimeTest.java"
    java.write_text(main.replace("__METHODS__", methods), encoding="utf8")
    subprocess.run(["javac","-encoding","UTF-8","-d",folder,str(java)],check=True)
    subprocess.run(["java","-ea","-cp",folder,"PrecheckRuntimeTest"],check=True)
