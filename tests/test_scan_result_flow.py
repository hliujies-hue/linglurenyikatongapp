"""Exercise the production camera entry and per-round gate."""
from pathlib import Path
import subprocess
import tempfile

base = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
activity = (base / "TerminalEntryActivity.java").read_text(encoding="utf-8")
runtime = (base / "TerminalRuntime.java").read_text(encoding="utf-8")
result = activity[activity.index("private void renderResult("):activity.index("private void updateContinueVerification(")]
assert 'page("核验结果",false)' in result and '"人员不存在"' in result
assert 'pageActionPair("继续核验","返回首页"' in result and 'runtime.ready()&&!runtime.hasReview())showScan()' in result
assert 'addStaffNotice(root)' not in result, 'result must not attach a second notice'
shared_page = activity[activity.index('private LinearLayout page(String title,boolean navigation)'):activity.index('private void addSupport(')]
assert shared_page.index('resultPage=result') < shared_page.index('addStaffNotice(root)')
assert 'shell.addView(pageActions' in shared_page and 'root.addView(pageActions' not in shared_page
scan = activity[activity.index('private void showScan('):activity.index('private boolean syncPage')]
assert 'startScanning(true);' in scan and 'new ScrollView' not in scan
assert 'if(cameraAllowed())showScan();else requestCamera(true);' in activity
assert 'runtime.startCamera(newRound)' in activity
assert 'if(renderAfterReview)renderReviewedResult(review);' in activity
assert 'renderResult(description,"",false,type,review)' in activity
assert 'if(!resultPage)return;' in result
assert 'if("guidance".equals(type))' in activity and 'value.startsWith("已开始新一轮")' not in activity
accept = runtime[runtime.index("    private void acceptMatch("):runtime.index("    private static String guidance(")]
assert accept.index("store.eventForPresentation(") < accept.index("journaled=true")
assert accept.index("if(!journaled)rearmUnjournaledAttempt=true") < accept.rindex("frameQueued.set(false)")
assert 'showDecision(epoch,connection,event,' in accept
method = runtime[runtime.index("    public synchronized boolean startCamera("):runtime.index("    public void nextAttempt(")]

delivery = runtime[runtime.index("    private void showDecision("):runtime.index("    private volatile JSONObject latestOutcome")]

java = r"""
import com.lingluren.yikatong.terminal.TerminalAttemptGate;
class ScanResultFlowTest {
    static class SystemClock {static long now;static long elapsedRealtime(){return now;}}
    static final long LIVE_RESULT_WINDOW_MS=6000;
    final TerminalAttemptGate gate=new TerminalAttemptGate();
    boolean scanning,ready=true,review,newRoundPending;
    long viewEpoch;
    void refreshNetwork(){}
    boolean ready(){return ready;}
    boolean hasReview(){return review;}
    void pauseCamera(){scanning=false;viewEpoch++;}
    static class Queue {
        boolean accept=true,defer;
        final java.util.Queue<Runnable> waiting=new java.util.ArrayDeque<>();
        boolean offer(Runnable action){if(!accept)return false;if(defer)waiting.add(action);else action.run();return true;}
        void drain(){while(!waiting.isEmpty())waiting.remove().run();}
    }
    final Queue algorithms=new Queue();
    __START__
    record JSONObject(String sessionId,String eventId) {
        String optString(String key){return "eventId".equals(key)?eventId:sessionId;}
    }
    static class TerminalDecisionText {static String normalize(String text){return text;}}
    static class Store {
        String pending="original";
        void clearReview(String session,String event){
            if ("session".equals(session)&&pending.equals(event))pending="";
        }
    }
    final Store store=new Store();
    final java.util.Queue<Runnable> messages=new java.util.ArrayDeque<>();
    class Main {void post(Runnable action){messages.add(action);}}
    final Main main=new Main();
    class Actor {void execute(Runnable action){action.run();}}
    final Actor actor=new Actor();
    interface Listener {boolean result(String text,String speech,boolean open,String type);}
    int presentations;
    Listener listener=(text,speech,open,type)->{presentations++;return true;};
    String lastStatus="";
    void emit(String status){}
    void failure(Exception error){throw new AssertionError(error);}
    void refreshReview(){review=!store.pending.isEmpty();}
    boolean hasCurrentNetwork(long connection){return connection==1;}
    __DELIVERY__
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
        JSONObject event=new JSONObject("session","original");
        t.showDecision(t.viewEpoch,1,event,0,"人员不存在","",false,"noMatch");
        t.pauseCamera();
        t.messages.remove().run();
        check(t.presentations==0&&t.store.pending.equals("original"),"background must keep the denial for presentation");
        t.scanning=true;
        t.showDecision(t.viewEpoch,1,event,0,"人员不存在","",false,"noMatch");
        t.messages.remove().run();
        check(t.presentations==1&&t.store.pending.isEmpty(),"displayed denial did not release the result marker");
        t.store.pending="original";
        t.showDecision(t.viewEpoch,2,event,0,"核验通过","",true,"pass");
        t.messages.remove().run();
        check(t.presentations==1&&t.store.pending.equals("original"),"stale PASS must require review");
        t.listener=(text,speech,open,type)->{
            check(!open&&speech.isEmpty()&&"review".equals(type),"late PASS presented as live");
            t.presentations++;return true;
        };
        t.showDecision(t.viewEpoch,1,event,0,"核验通过","请放行",true,"pass");
        SystemClock.now=6000;
        t.messages.remove().run();
        check(t.presentations==2&&t.store.pending.equals("original"),"late PASS lost its review");
        t.pauseCamera();t.algorithms.accept=false;
        check(!t.startCamera(true)&&!t.scanning,"camera started without a queued gate reset");
        t.algorithms.accept=true;
        check(t.startCamera(false),"resume after temporarily full queue");
        check(!t.gate.decision(42,"",3300)&&t.gate.decision(42,"",3500),"queue rejection discarded the new round");

        t.pauseCamera();t.algorithms.defer=true;
        check(t.startCamera(true),"continue before camera interruption");
        t.pauseCamera();
        t.algorithms.drain();
        check(t.startCamera(false),"retry from the existing scan page");
        t.algorithms.drain();
        check(!t.gate.decision(42,"",3600)&&t.gate.decision(42,"",3800),"camera interruption inherited previous round gate");
        t.pauseCamera();
        check(t.startCamera(false),"resume same round without a new request");
        t.algorithms.drain();
        check(!t.gate.decision(42,"",3900)&&!t.gate.decision(42,"",4100),"ordinary pause must not bypass same-round protection");
        System.out.println("PASS: explicit continue, A-B-A, same visitor, delayed or rejected reset, and pending receipt protection");
    }
}
"""
with tempfile.TemporaryDirectory(prefix="ykt-scan-result-") as folder:
    test = Path(folder) / "ScanResultFlowTest.java"
    test.write_text(java.replace("__START__", method).replace("__DELIVERY__", delivery), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", folder, str(test), str(base / "TerminalAttemptGate.java")], check=True)
    subprocess.run(["java", "-cp", folder, "ScanResultFlowTest"], check=True)
