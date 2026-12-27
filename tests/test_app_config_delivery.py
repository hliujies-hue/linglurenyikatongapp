"""Exercise the production heartbeat and policy merge with simulated platform responses."""
from pathlib import Path
import subprocess, tempfile
base=Path(__file__).resolve().parents[1]/Path("overlays/app/src/main/java/com/lingluren/yikatong/terminal")
runtime=(base/"TerminalRuntime.java").read_text(encoding="utf8")
def section(source,start,end):
    return source[source.index(start):source.index(end)]
heartbeat = section(runtime,"    private volatile TerminalAppPolicy.VerifyMode activeMode", "    private String syncMode(") + section(runtime,"    private synchronized void acceptAppConfig(", "    private volatile boolean ready,") + section(runtime,"    private void heartbeat(", "    public boolean exitingSession(")
heartbeat += section(runtime, "    public boolean exitingSession(", "    private String exitProbeOwner=") + section(runtime, "    private void pauseForExit(", "    public void exit(")
harness = r"""
import java.util.*;
import java.io.*;
import com.lingluren.yikatong.terminal.TerminalAppPolicy;
import com.lingluren.yikatong.terminal.TerminalSyncSchedule;
class PolicyDeliveryTest {
    static class JSONObject extends HashMap<String,Object> {
        JSONObject(){}
        JSONObject(String data){}
        public JSONObject put(String k,Object v){super.put(k,v);return this;}
        boolean has(String k){return containsKey(k);}
        String optString(String k){return optString(k,"");}
        String optString(String k,String fallback){return (String)getOrDefault(k,fallback);}
        boolean optBoolean(String k){return Boolean.TRUE.equals(get(k));}
        boolean optBoolean(String k,boolean fallback){return containsKey(k)?optBoolean(k):fallback;}
        long optLong(String k){return optLong(k,0);}
        long optLong(String k,long fallback){return ((Number)getOrDefault(k,fallback)).longValue();}
        long getLong(String k){return optLong(k);}
        JSONObject getJSONObject(String k){return optJSONObject(k);}
        JSONObject optJSONObject(String k){return (JSONObject)get(k);}
        String getString(String k){return optString(k);}
    }
    static class TerminalProtocol {
        static final String VERSION="0.7.34-field-recovery";
        static JSONObject ref(JSONObject s){return new JSONObject();}
    }
    class Store {
        int transitions;
        void state(String id,String value){
            if(!"s".equals(id)||!"PAUSING".equals(value))throw new AssertionError("incorrect session");
            transitions++;
            session.put("state",value);
        }
        JSONObject active(){return session;}
        boolean failFeedbackCache;
        int faces(){return 2;}
        long pendingCount(String s){return 0;}
        void metadata(String a,String b,boolean c){if(failFeedbackCache&&a.equals("feedback"))throw new IllegalStateException("cache unavailable");}
    }
    static class Engine {boolean ready(){return true;}}
    static class Algorithms {boolean stalled(){return false;}}
    static class SystemClock {static long elapsedRealtime(){return 1000;}}
    static class TerminalPlatformClock {
        static TerminalPlatformClock fromHeartbeat(String value,long elapsed){return new TerminalPlatformClock();}
    }
    static class Context {
        static final int MODE_PRIVATE=0;
        Context getSharedPreferences(String name,int mode){return this;}
        Context edit(){return this;}
        Context putString(String key,String value){return this;}
        void apply(){}
    }
    static class Handler {void post(Runnable action){action.run();}}
    static class Platform {
        long deletes,receipts;
        boolean allow,background,exit,cleanup,blockedAccount;
        String owner="";
        String sdkStatus="";
        String origin(){return "https://fixture.test";}
        JSONObject request(String endpoint,JSONObject body){
            if(!endpoint.equals("/api/terminal/heartbeat"))throw new AssertionError("fixture only offers heartbeat");
            sdkStatus=body.optString("sdkStatus");
            return new JSONObject().put("profile",new JSONObject().put("scenicId",7).put("deviceId",4).put("scenicName","Test").put("accountName","staff"))
                .put("exitRequested",exit).put("exitSessionId",owner)
                .put("state","ACTIVE").put("cleanupPending",cleanup).put("accountRequiresExit",blockedAccount)
                .put("feedback",new JSONObject()).put("rosterReady",true).put("productionReady",allow)
                .put("verificationDuringSync",background).put("pendingSync",deletes+receipts)
                .put("syncOperations",new JSONObject().put("delete",deletes)).put("pendingReceipts",receipts)
                .put("appBlockedReason",allow?"":"此设备需要更新至 0.7.35").put("appConfig",new JSONObject().put("revision",2).put("forcedUpdateVersion","0.7.35"));
        }
    }
    final Store store=new Store();
    final Platform client=new Platform();
    JSONObject preparingOwner;
    long restoreFinished,verificationAvailable;
    JSONObject session=new JSONObject().put("sessionId","s").put("deviceId",4).put("username","staff").put("state","ACTIVE");
    final Engine engine=new Engine();final Algorithms algorithms=new Algorithms();final Handler main=new Handler();
    JSONObject uiProfile=new JSONObject(),feedback=new JSONObject(),appConfig=new JSONObject().put("revision",1);
    final Context context=new Context();
    final String configOrigin="https://fixture.test";
    boolean pendingPeople,platformSynced,rosterReady,ready=true,hasSession=true,authorized=true,restoringRecords;
    int pauses,retries;
    long personnelRetryAt,nextTick;
    boolean changingLicense;
    boolean scanning;
    void pauseCamera(){pauses++;scanning=false;}
    void retry(){retries++;}
    void rememberLogin(JSONObject grant){}
    long renewAt,pendingEvents,lastSyncRequestMs,lastHeartbeat,lastHeartbeatWall,networkEpoch,readyNetworkEpoch,pausedSyncProbeAt,deferredProbeAt;
    TerminalPlatformClock platformClock;
    String overview="",lastStatus="";
    boolean hasCurrentNetwork(long epoch){return true;}
    boolean canValidateRecognitionNetwork(){return true;}
    String recognitionNetworkBlock(){return "";}
    boolean loading;
    boolean libraryReady(){return authorized&&!loading;}
    boolean libraryFailed(){return false;}
    void refreshNetwork(){}
    void syncStep(String step){}
    boolean ready(){return ready;}
    String syncMode(){return "STANDARD";}
    void emit(String stage){lastStatus=stage;}
    __HEARTBEAT__
    public static void main(String[] args)throws Exception{
        PolicyDeliveryTest warm=new PolicyDeliveryTest();
        warm.client.allow=true;warm.loading=true;warm.preparingOwner=warm.session;
        warm.heartbeat(false);
        if(!warm.client.sdkStatus.equals("MODEL_LOADING")||warm.ready||!warm.uiProfile.optBoolean("precheckAllowed")||warm.preparingOwner==null)
            throw new AssertionError("partial library must remain MODEL_LOADING, guidance only");
        warm.client.cleanup=true;warm.heartbeat(false);
        if(warm.uiProfile.optBoolean("precheckAllowed"))throw new AssertionError("cleanup pending");
        warm.client.cleanup=false;warm.client.blockedAccount=true;warm.heartbeat(false);
        if(warm.uiProfile.optBoolean("precheckAllowed"))throw new AssertionError("account change");
        warm.client.blockedAccount=false;warm.loading=false;warm.client.allow=false;warm.heartbeat(true);
        if(warm.ready||warm.preparingOwner!=null||warm.uiProfile.optBoolean("precheckAllowed"))
            throw new AssertionError("completed but denied heartbeat cannot remain in guidance");
        warm.client.allow=true;warm.heartbeat(true);
        if(!warm.ready||!warm.client.sdkStatus.equals("READY"))throw new AssertionError("fresh ready response");
        PolicyDeliveryTest command=new PolicyDeliveryTest();
        command.scanning=true;command.client.allow=true;command.client.background=true;
        command.client.deletes=10;command.client.receipts=8;
        command.acceptAppConfig(command.configOrigin,new JSONObject().put("revision",3)
            .put("exitRequested",true).put("exitSessionId","s"),true);
        command.client.owner="s";command.heartbeat(true);
        command.client.exit=true;command.client.owner="other";command.heartbeat(true);
        command.client.owner="";command.heartbeat(true);
        if(!command.ready||!command.scanning||command.store.transitions!=0)throw new AssertionError("stale or public logout");
        command.client.owner="s";command.heartbeat(true);
        if(command.ready||command.scanning||!command.exitingSession()||command.store.transitions!=1)
            throw new AssertionError("active scan did not enter persisted PAUSING");
        command.heartbeat(true);
        if(command.store.transitions!=1)throw new AssertionError("duplicate command repeated session update");
        PolicyDeliveryTest modes=new PolicyDeliveryTest();
        if(modes.verifyModes()!=TerminalAppPolicy.VerifyMode.SINGLE)throw new AssertionError("legacy mode");
        modes.scanning=true;
        modes.acceptAppConfig(modes.configOrigin,new JSONObject().put("revision",2).put("continuousVerifyEnabled",true),true);
        if(!modes.scanning||modes.verifyModes()!=TerminalAppPolicy.VerifyMode.CHOOSE)throw new AssertionError("adding mode interrupted current shift");
        modes.activeMode=TerminalAppPolicy.VerifyMode.CONTINUOUS;
        modes.acceptAppConfig(modes.configOrigin,new JSONObject().put("revision",3).put("continuousVerifyEnabled",false),false);
        if(modes.scanning||modes.pauses!=1||!modes.ready)throw new AssertionError("heartbeat must stop only the revoked camera");
        modes.scanning=true;modes.activeMode=TerminalAppPolicy.VerifyMode.SINGLE;
        modes.acceptAppConfig(modes.configOrigin,new JSONObject().put("revision",4).put("singleVerifyEnabled",false).put("continuousVerifyEnabled",true),true);
        modes.acceptAppConfig(modes.configOrigin,new JSONObject().put("revision",3),false);
        if(modes.scanning||modes.pauses!=2||modes.verifyModes()!=TerminalAppPolicy.VerifyMode.CONTINUOUS)throw new AssertionError("public policy or late heartbeat");
        PolicyDeliveryTest restoring=new PolicyDeliveryTest();
        restoring.appConfig=new JSONObject().put("revision",3);restoring.client.allow=true;
        restoring.restoringRecords=true;restoring.heartbeat(true);
        if(restoring.ready)throw new AssertionError("late ready heartbeat bypassed restore");
        restoring.restoringRecords=false;restoring.heartbeat(true);
        if(!restoring.ready)throw new AssertionError("fresh heartbeat after restore did not enable admission");
        PolicyDeliveryTest r=new PolicyDeliveryTest();r.heartbeat(true);
        PolicyDeliveryTest unlicensed=new PolicyDeliveryTest();unlicensed.authorized=false;unlicensed.heartbeat(true);
        if(unlicensed.ready||!unlicensed.platformSynced||!unlicensed.client.sdkStatus.equals("UNAUTHORIZED")||!unlicensed.uiProfile.optBoolean("platformSynced"))
            throw new AssertionError("unlicensed terminal lost business heartbeat or opened recognition");
        if(r.ready||!r.requiredUpdateVersion().equals("0.7.35")||r.appConfig.optLong("revision")!=2||r.pauses!=1)
            throw new AssertionError("heartbeat did not gate admission and enable the required update action");
        r.acceptAppConfig(r.configOrigin,new JSONObject().put("revision",1),true);
        r.acceptAppConfig("https://other.test",new JSONObject().put("revision",4),true);
        if(!r.requiredUpdateVersion().equals("0.7.35"))throw new AssertionError("stale response or different platform cleared the gate");
        r.acceptAppConfig(r.configOrigin,new JSONObject().put("revision",3),true);
        r.heartbeat(true);
        if(!r.requiredUpdateVersion().isEmpty()||r.appConfig.optLong("revision")!=3||r.retries!=1)
            throw new AssertionError("stale heartbeat policy replaced the current public revision");
        r.pausedSyncProbeAt=15000;r.deferredProbeAt=2000;r.client.deletes=1;r.heartbeat(true);
        if(r.pausedSyncProbeAt!=0||r.deferredProbeAt!=0)throw new AssertionError("new revocation did not wake paused or deferred sync");
        r.pausedSyncProbeAt=15000;r.heartbeat(true);
        if(r.pausedSyncProbeAt!=15000)throw new AssertionError("unchanged backlog woke paused sync again");
        r.client.receipts=1;r.heartbeat(true);
        if(r.pausedSyncProbeAt!=0)throw new AssertionError("new receipt did not wake paused sync");
        r.client.allow=true;r.heartbeat(true);
        if(r.ready)throw new AssertionError("old platform must not grant verification with unfinished work");
        r.client.background=true;r.heartbeat(true);
        if(!r.ready||!r.pendingPeople||!r.uiProfile.optBoolean("verificationDuringSync")||!r.lastStatus.contains("已同步人员可联网核验"))
            throw new AssertionError("capable platform did not retain live verification");
        r.client.allow=false;r.heartbeat(true);
        if(r.ready||r.uiProfile.optBoolean("verificationDuringSync"))throw new AssertionError("productionReady must always be required");
        r.client.receipts=0;r.client.deletes=0;r.client.background=false;
        r.acceptAppConfig(r.configOrigin,new JSONObject().put("configGeneration",9).put("revision",1),true);
        r.acceptAppConfig(r.configOrigin,new JSONObject().put("configGeneration",8).put("revision",20).put("forcedUpdateVersion","0.7.35"),true);
        if(r.appConfig.optLong("configGeneration")!=9||r.appConfig.optLong("revision")!=1||!r.requiredUpdateVersion().isEmpty())
            throw new AssertionError("server recovery did not replace the prior generation or accepted an old response");
        r.store.failFeedbackCache=true;r.lastHeartbeat=0;r.heartbeat(true);
        if(r.lastHeartbeat!=1000||!r.platformSynced)throw new AssertionError("cache write failure must not invalidate a successful platform heartbeat");
        System.out.println("PASS: heartbeat update and revision fencing, new revocations and receipts wake paused sync");
    }
}
"""
with tempfile.TemporaryDirectory(prefix="ykt-config-") as t:
    java=Path(t)/"PolicyDeliveryTest.java"
    java.write_text(harness.replace("__HEARTBEAT__",heartbeat),encoding="utf8")
    versions=[str(base/p) for p in ("TerminalAppPolicy.java","TerminalSyncSchedule.java")]
    subprocess.run(["javac","-encoding","UTF-8","-d",t,str(java),*versions],check=True)
    subprocess.run(["java","-cp",t,"PolicyDeliveryTest"],check=True,timeout=15)
