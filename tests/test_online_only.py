"""Exercise production connectivity and readiness with a fake Android network."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
path = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalRuntime.java"
source = path.read_text(encoding="utf-8")
methods = source[source.index("    private boolean hasNetwork("):source.index("    public String overview(")]
harness = r'''
import com.lingluren.yikatong.terminal.TerminalSdkContract;
public class OnlineOnlyTest {
    static class NetworkInfo {
        boolean connected;
        boolean isConnected(){return connected;}
    }
    static class Connectivity {
        final NetworkInfo info=new NetworkInfo();
        NetworkInfo getActiveNetworkInfo(){return info;}
    }
    static class Algorithms {boolean stalled(){return false;}}
    static class SystemClock {static long elapsedRealtime(){return 1000;}}
    final Connectivity connectivity=new Connectivity();
    final Algorithms algorithms=new Algorithms();
    boolean networkConnected,ready,loginExpired,platformSynced=true,settingsOpen,scanning;
    long networkEpoch,readyNetworkEpoch,pendingEvents,lastHeartbeat=999;
    int stops;
    void pauseCamera(){scanning=false;stops++;}
    String appBlockedReason(){return "";}
    void emit(String message){}
    __METHODS__
    static void check(boolean condition,String reason){if(!condition)throw new AssertionError(reason);}
    public static void main(String[] args) {
        OnlineOnlyTest r=new OnlineOnlyTest();
        r.connectivity.info.connected=true;r.refreshNetwork();
        check(!r.ready(),"online without an approved heartbeat");
        r.readyNetworkEpoch=r.networkEpoch;r.ready=true;r.scanning=true;
        check(r.ready(),"valid heartbeat should allow online admission");
        long oldEpoch=r.networkEpoch;
        r.connectivity.info.connected=false;r.refreshNetwork();
        check(!r.ready()&&!r.scanning&&r.stops==1,"disconnect did not stop scanning");
        r.connectivity.info.connected=true;r.refreshNetwork();
        r.readyNetworkEpoch=oldEpoch;r.ready=true;
        check(!r.ready()&&!r.scanning,"late pre-disconnect heartbeat restarted admission");
        r.readyNetworkEpoch=r.networkEpoch;
        check(r.ready()&&!r.scanning,"current heartbeat should allow manual restart only");
        r.pendingEvents=1;
        check(!r.ready(),"pending event must drain before next admission");
        System.out.println("PASS: disconnect pauses recognition, stale heartbeat is rejected, pending events remain fenced");
    }
}
'''
assert "if(!scanning||!authorized||!ready()||!libraryReady()" in source
accept = source[source.index("    private void acceptMatch("):source.index("    private static String guidance(")]
assert accept.index("if(!hasNetwork())") < accept.index("store.event(")
assert "connection==networkEpoch&&hasNetwork()" in accept

with tempfile.TemporaryDirectory() as work:
    java = Path(work) / "OnlineOnlyTest.java"
    java.write_text(harness.replace("__METHODS__", methods), encoding="utf-8")
    subprocess.run(
        ["javac", "-encoding", "UTF-8", "-d", work, str(java), str(path.with_name("TerminalSdkContract.java"))],
        check=True,
    )
    subprocess.run(["java", "-cp", work, "OnlineOnlyTest"], check=True)
