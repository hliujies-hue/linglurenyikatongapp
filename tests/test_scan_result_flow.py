"""Exercise the production camera entry and per-round gate."""
from pathlib import Path
import subprocess
import tempfile

base = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
activity = (base / "TerminalEntryActivity.java").read_text(encoding="utf-8")
runtime = (base / "TerminalRuntime.java").read_text(encoding="utf-8")
result = activity[activity.index("public boolean result("):activity.index("private void updateContinueVerification(")]
assert 'page("核验结果",false)' in result and '"人员不存在"' in result
assert 'action(root,"继续核验"' in result and 'runtime.ready()&&!runtime.hasReview())showScan()' in result
assert 'setContentView(shell);startScanning(true)' in activity
assert 'if(cameraAllowed())showScan();else requestCamera(true);' in activity
assert 'runtime.startCamera(newRound)' in activity
method = runtime[runtime.index("    public boolean startCamera("):runtime.index("    public void nextAttempt(")]

java = r"""
import com.lingluren.yikatong.terminal.TerminalAttemptGate;
class ScanResultFlowTest {
    final TerminalAttemptGate gate=new TerminalAttemptGate();
    boolean scanning,ready=true,review;
    long viewEpoch;
    void refreshNetwork(){}
    boolean ready(){return ready;}
    boolean hasReview(){return review;}
    void pauseCamera(){scanning=false;viewEpoch++;}
    static class Queue {
        boolean accept=true;
        boolean offer(Runnable action){if(!accept)return false;action.run();return true;}
    }
    final Queue algorithms=new Queue();
    __START__
    static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    void unknown(long at){
        check(!gate.decision(0,"NO_MATCH",at),"early no-match");
        check(!gate.decision(0,"NO_MATCH",at+300),"unstable no-match");
        check(gate.decision(0,"NO_MATCH",at+600),"fresh turn failed to report missing person");
        check(!gate.decision(0,"NO_MATCH",at+700),"same presentation submitted twice");
    }
    public static void main(String[] args){
        ScanResultFlowTest t=new ScanResultFlowTest();
        check(t.startCamera(true),"initial start");
        t.unknown(0);
        t.pauseCamera();
        t.review=true;
        check(!t.startCamera(true),"prior receipt barrier bypassed");
        t.review=false;
        check(t.startCamera(true),"continue for B");
        t.unknown(900);t.pauseCamera();
        check(t.startCamera(true),"continue when A returns");
        t.unknown(1800);t.pauseCamera();
        check(t.startCamera(true),"start enrolled round");
        check(!t.gate.decision(42,"",2700)&&t.gate.decision(42,"",2900),"first match");
        t.pauseCamera();
        check(t.startCamera(true),"continue with same enrolled visitor");
        check(!t.gate.decision(42,"",3000)&&t.gate.decision(42,"",3200),"same visitor blocked across explicit rounds");
        t.pauseCamera();t.algorithms.accept=false;
        check(!t.startCamera(true)&&!t.scanning,"camera started without a queued gate reset");
        System.out.println("PASS: separate result, explicit continue, unregistered A-B-A, same enrolled visitor, pending receipt protection");
    }
}
"""
with tempfile.TemporaryDirectory(prefix="ykt-scan-result-") as folder:
    test = Path(folder) / "ScanResultFlowTest.java"
    test.write_text(java.replace("__START__", method), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", folder, str(test), str(base / "TerminalAttemptGate.java")], check=True)
    subprocess.run(["java", "-cp", folder, "ScanResultFlowTest"], check=True)
