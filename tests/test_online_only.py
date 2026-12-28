"""Exercise production connectivity and readiness with a fake Android network."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
path = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalRuntime.java"
source = path.read_text(encoding="utf-8")
methods = source[source.index("    private Object activeNetwork("):source.index("    public String overview(")]
methods += source[source.index("    public String communicationStatus()"):source.index("    boolean connectionChecking()")]
harness = r'''
import com.lingluren.yikatong.terminal.TerminalSdkContract;
public class OnlineOnlyTest {
    static class Build {static class VERSION {static int SDK_INT=34;}}
    static class NetworkInfo {
        boolean connected;
        boolean isConnected(){return connected;}
        int getType(){return 1;}
    }
    static class Network {}
    static class NetworkCapabilities {
        static final int NET_CAPABILITY_VALIDATED=16;
        boolean validated=true;
        boolean hasCapability(int capability){return validated&&capability==NET_CAPABILITY_VALIDATED;}
    }
    static class Connectivity {
        final NetworkInfo info=new NetworkInfo();
        Network active;
        final NetworkCapabilities caps=new NetworkCapabilities();
        Network getActiveNetwork(){return active;}
        NetworkCapabilities getNetworkCapabilities(Network network){return network==active?caps:null;}
        NetworkInfo getActiveNetworkInfo(){return info;}
    }
    static class Algorithms {boolean stalled(){return false;}}
    static class SystemClock {static long elapsedRealtime(){return 1000;}}
    final Connectivity connectivity=new Connectivity();
    final Algorithms algorithms=new Algorithms();
    Object networkIdentity;
    boolean ready,loginExpired,platformSynced=true,settingsOpen,scanning,restoringRecords;
    long networkEpoch,readyNetworkEpoch,pendingEvents,lastHeartbeat=999;
    int stops;
    interface Listener { void communication(String value); }
    String message="";
    Listener listener=value->message=value;
    static class Handler {void post(Runnable task){task.run();}}
    final Handler main=new Handler();
    boolean syncConnected(){return networkIdentity!=null;}
    static class Presence { String status(){return "平台通信：在线";} }
    final Presence presence=new Presence();
    static class TerminalLicenseManager{
        static TerminalLicenseManager get(OnlineOnlyTest self){return self.watch;}
        void networkAvailable(){calls++;}
        int calls;
    }
    final OnlineOnlyTest context=this;
    final TerminalLicenseManager watch=new TerminalLicenseManager();
    boolean hasSession,library=true;
    boolean libraryReady(){return library;}
    String platformReachability="",sessionRestoreBlock="";int refreshes;
    void retryConnection(){refreshes++;}
    void retry(){}
    void pauseCamera(){scanning=false;stops++;}
    String appBlockedReason(){return "";}
    void emit(String message){}
    __METHODS__
    static void check(boolean condition,String reason){if(!condition)throw new AssertionError(reason);}
    public static void main(String[] args) {
        OnlineOnlyTest r=new OnlineOnlyTest();
        r.connectivity.active=new Network();r.refreshNetwork();
        check(!r.ready(),"online without an approved heartbeat");
        r.readyNetworkEpoch=r.networkEpoch;r.ready=true;r.scanning=true;
        check(r.ready(),"valid heartbeat should allow online admission");
        r.restoringRecords=true;
        check(!r.ready(),"old ready heartbeat allowed admission during recovery");
        r.restoringRecords=false;
        r.library=false;check(!r.ready(),"an unlicensed SDK could open recognition with an old ready heartbeat");r.library=true;
        long oldEpoch=r.networkEpoch;
        r.connectivity.active=null;r.refreshNetwork();
        check(!r.ready()&&!r.scanning&&r.stops==2,"disconnect did not stop scanning");
        check(r.message.contains("网络断开")&&!r.message.contains("在线"),"maintenance still shows an outdated heartbeat");
        r.connectivity.active=new Network();r.refreshNetwork();
        r.readyNetworkEpoch=oldEpoch;r.ready=true;
        check(!r.ready()&&!r.scanning,"late pre-disconnect heartbeat restarted admission");
        r.readyNetworkEpoch=r.networkEpoch;
        check(r.ready()&&!r.scanning,"current heartbeat should allow manual restart only");
        long wifi=r.networkEpoch;
        r.scanning=true;r.connectivity.active=new Network();
        check(!r.hasCurrentNetwork(wifi),"changed route must be seen before the Android callback");
        r.refreshNetwork();
        check(!r.ready()&&!r.scanning&&r.networkEpoch!=wifi,"connected-to-connected handover failed to pause");
        check(!r.hasCurrentNetwork(wifi),"stale verify response retained its grant");
        r.readyNetworkEpoch=r.networkEpoch;r.ready=true;
        check(r.ready()&&r.hasCurrentNetwork(r.readyNetworkEpoch)&&!r.scanning,"new route requires manual restart after approval");
        r.scanning=true;r.connectivity.caps.validated=false;
        check(!r.hasCurrentNetwork(r.networkEpoch),"route without Internet validation remained usable");
        r.refreshNetwork();
        check(!r.ready()&&!r.scanning,"validation loss on the same Wi-Fi route did not pause admission");
        r.connectivity.caps.validated=true;r.refreshNetwork();
        check(!r.ready(),"Wi-Fi validation recovery bypassed the platform heartbeat");
        r.readyNetworkEpoch=r.networkEpoch;r.ready=true;
        r.pendingEvents=1;
        check(!r.ready(),"pending event must drain before next admission");
        for(int legacyApi:new int[]{21,22}){
            Build.VERSION.SDK_INT=legacyApi;
            OnlineOnlyTest legacy=new OnlineOnlyTest();
            legacy.connectivity.info.connected=true;legacy.refreshNetwork();
            legacy.readyNetworkEpoch=legacy.networkEpoch;legacy.ready=true;
            check(legacy.networkIdentity!=null,"older Android must still detect a connection for synchronization");
            check(!legacy.ready()&&!legacy.hasCurrentNetwork(legacy.readyNetworkEpoch)
                &&legacy.recognitionNetworkBlock().contains("Android 6.0"),"legacy Wi-Fi attachment cannot authorize recognition");
        }
        System.out.println("PASS: disconnect pauses recognition, handover rejects stale heartbeat and PASS, pending events remain fenced");
    }
}
'''
assert "if(!scanning||!authorized||!ready()||!libraryReady()" in source
assert 'if(match.failure.startsWith("GUIDE_")){gate.observing();return;}' in source
accept = source[source.index("    private void acceptMatch("):source.index("    private static String guidance(")]
assert accept.index("if(!hasCurrentNetwork(connection))") < accept.index("store.eventForPresentation(")
assert "boolean currentConnection=hasCurrentNetwork(connection);" in accept

with tempfile.TemporaryDirectory() as work:
    java = Path(work) / "OnlineOnlyTest.java"
    java.write_text(harness.replace("__METHODS__", methods), encoding="utf-8")
    subprocess.run(
        ["javac", "-encoding", "UTF-8", "-d", work, str(java), str(path.with_name("TerminalSdkContract.java"))],
        check=True,
    )
    subprocess.run(["java", "-cp", work, "OnlineOnlyTest"], check=True)
