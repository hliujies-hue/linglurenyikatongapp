"""Feed synthetic frames through the real camera gate and result UI callbacks.

Android views, the SDK and journal executor are stand-ins. The platform's
admission and recovery transactions are covered in terminal_verify_modes_test.go.
"""
from pathlib import Path
import subprocess
import tempfile

base = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
activity = (base / "TerminalEntryActivity.java").read_text(encoding="utf-8")
runtime = (base / "TerminalRuntime.java").read_text(encoding="utf-8")


def section(source, start, end):
    return source[source.index(start):source.index(end, source.index(start))]


indicator = section(activity, "    private void refreshScanIndicator()", "    private void updateRescanButton()")
assert "pendingPeople" not in indicator and "后台同步" not in indicator
assert "连续核验中 · 在线" in indicator and "等待平台确认" in indicator
startup = section(runtime, "boolean restoringLibrary=", "boolean requested=syncWorkDue")
assert startup.index("prepare()") < startup.index("heartbeat(true)") and "pendingEvents==0" in startup
assert "syncPeople(" not in startup

methods = "".join([
    section(runtime, "    public void frame(", "    private void recognitionTimedOut("),
    section(runtime, "    public boolean canRescan(", "    private void connect("),
    section(runtime, "    private static String guidance(", "    private void localFeedback("),
    section(activity, "    @Override public boolean canPromptRepeat(", "    private void refreshScanIndicator("),
    section(activity, "    private void showRepeatedScan(", "    private void voiceSample("),
    section(activity, "    private void updateRescanButton(", "    private boolean syncPage,"),
    section(activity, "    private void updateScanReadiness(", "    @Override public void communication("),
    section(activity, "    @Override public boolean result(", "    private void renderResult("),
]).replace("@Override ", "").replace("android.view.View.", "View.")

harness = r"""
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import com.lingluren.yikatong.terminal.*;
import com.lingluren.yikatong.terminal.TerminalAppPolicy.VerifyMode;
class ContinuousTest {
    static final class View {
        static final int VISIBLE=0,INVISIBLE=4,GONE=8;
        int visibility=GONE; String text=""; boolean enabled;
        void setVisibility(int v){visibility=v;}
        void setText(String t){text=t;}
        void setTextColor(int color){}
        void setEnabled(boolean value){enabled=value;}
        void setBackgroundColor(int color){}
        void setSymbol(String icon,int color){}
        void stop(){}
    }
    static final class Color { static final int WHITE=-1; }
    static final class JSONObject {
        String optString(String key){return "";}
        String optString(String key,String fallback){return fallback;}
    }
    static final class TerminalMessages {static String friendly(String v){return v;}}
    static final class SystemClock {static long now;static long elapsedRealtime(){return now;}}
    static final class TerminalFaceEngine {
        static class Match {boolean present;long user;String failure;}
        boolean ready(){return true;}
        Match identify(Object store,byte[] bytes,int w,int h,int rotation){
            Match m=new Match();m.present=bytes[0]!=0;m.user=Math.max(0,bytes[0]);
            m.failure=bytes[0]==-1?"NO_MATCH":bytes[0]==-2?"GUIDE_SINGLE_FACE":"";return m;
        }
    }
    final TerminalFaceEngine engine=new TerminalFaceEngine();
    final Object store=new Object();
    final TerminalAttemptGate gate=new TerminalAttemptGate();
    final AtomicBoolean frameQueued=new AtomicBoolean();
    static class Algorithms {
        boolean offer(Runnable r,Object... ignored){r.run();return true;}
        boolean offer(Runnable r,int timeout,Runnable slow){r.run();return true;}
    }
    static class Handler {
        Runnable timer,queued;
        void post(Runnable r){r.run();}
        void execute(Runnable r){queued=r;}
        void postDelayed(Runnable r,long delay){timer=r;}
        void removeCallbacks(Runnable r){if(timer==r)timer=null;}
    }
    enum ScanState {STARTING,RUNNING,UNAVAILABLE,PAUSED}
    ScanState scanState=ScanState.RUNNING;
    final Handler main=new Handler(),actor=new Handler();
    final Algorithms algorithms=new Algorithms();
    final ContinuousTest runtime=this;
    interface Listener {void diagnostics(String s); boolean canPromptRepeat();}
    final Listener listener=new Listener(){
        public void diagnostics(String s){ContinuousTest.this.diagnostics(s);}
        public boolean canPromptRepeat(){return ContinuousTest.this.canPromptRepeat();}
    };
    final View resultView=new View(),diagnosticView=new View(),startButton=new View(),rescanButton=new View(),
        liveIcon=new View(),liveTitle=new View(),liveBanner=new View(),camera=new View(),cameraPreview=new View();
    boolean repeatVisible;
    Runnable clearLiveResult;
    VerifyMode activeMode=VerifyMode.CONTINUOUS,scanMode=activeMode,allowed=VerifyMode.CHOOSE;
    long lastDiagnostics,readyNetworkEpoch,viewEpoch;
    String lastFrameHint="";
    String speechUtterance="";
    boolean ackInFlight;
    int repeatCount;
    boolean waitingForLiveReceipt,matchPending,review,destroyed,rearmUnjournaledAttempt;
    boolean foreground=true,scanPage=true,scanning=true,authorized=true,ready=true;
    int pageResults,speeches;
    final List<Long> journal=new ArrayList<>();
    boolean ready(){return ready;}
    boolean hasReview(){return review;}
    boolean libraryReady(){return true;}
    boolean hasCurrentNetwork(long connection){return true;}
    boolean loginExpired(){return false;}
    boolean waitingForDecision(){return ackInFlight;}
    boolean localVoice(){return true;}
    boolean voiceAllowed(){return true;}
    void speakResult(String text){if(text.equals("人员重复扫描"))repeatCount++;else speeches++;}
    void stopSpeech(){}
    void updateStaffNotice(){}
    void refreshScanIndicator(){}
    JSONObject feedbackMessage(String key){check(key.equals("repeat"),"wrong repeat feedback");return null;}
    void setScanState(ScanState s){scanState=s;clearContinuousFeedback();}
    VerifyMode verifyModes(){return allowed;}
    JSONObject outcome(){return new JSONObject();}
    void renderResult(String v,String voice,boolean open,String type,JSONObject r){pageResults++;}
    void showResult(long epoch,String v,String voice,boolean open,String type){result(v,voice,open,type);}
    void recognitionTimedOut(){throw new AssertionError();}
    void refreshNetwork(){throw new AssertionError();}
    void failure(Throwable e){throw new AssertionError(e);}
    void acceptMatch(long epoch,long now,TerminalFaceEngine.Match match){
        journal.add(match.user);review=true;
        boolean pass=match.user>0;
        result(pass?"核验通过":"人员不存在","播报",pass,pass?"pass":"noMatch");
        matchPending=false;frameQueued.set(false);
    }
    void sample(int id,long t){SystemClock.now=t;frame(new byte[]{(byte)id},1,1,0);}
    void deliver(){Runnable r=actor.queued;actor.queued=null;r.run();}
    void ack(){review=false;updateScanReadiness("",true);}
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    __METHODS__
    void run(){
        sample(1,1000);sample(-2,1200);sample(1,1400);
        check(actor.queued==null,"multi-face must interrupt stability");
        sample(1,1600);
        check(!rescanButton.enabled,"rescan available while waiting for actor");
        rescanCurrent();deliver();
        check(pageResults==0&&speeches==1&&liveBanner.visibility==0&&liveTitle.text.equals("核验通过"),"inline pass");
        ready=false;ackInFlight=true;review=false;
        updateScanReadiness("记录等待确认",false);
        main.timer.run();sample(2,2200);sample(2,2600);rescanCurrent();
        check(scanState==ScanState.RUNNING&&journal.size()==1,"saved ACK paused the camera or started another event");
        check(waitingForLiveReceipt&&!rescanButton.enabled&&actor.queued==null,"early second verification");
        ready=true;ackInFlight=false;
        ack();
        check(!waitingForLiveReceipt&&resultView.text.contains("下一位")&&rescanButton.enabled,"slow ACK did not restore UI");
        speechUtterance="previous";sample(1,3000);sample(1,3300);sample(1,3600);
        check(repeatCount==0,"interrupted previous speech");
        speechUtterance="";sample(1,3650);sample(1,3700);
        check(actor.queued==null&&repeatCount==1,"timer reset gate or repeat was not announced exactly once");
        sample(2,3800);sample(2,4000);deliver();ack();
        Runnable last=main.timer;
        sample(1,4300);sample(1,4500);
        check(liveBanner.visibility==View.GONE,"previous pass still displayed for next decision");
        deliver();ack();last.run();
        check(liveBanner.visibility==View.VISIBLE&&journal.equals(List.of(1L,2L,1L)),"stale timer, A-B-A");
        rescanCurrent();sample(1,5000);sample(1,5200);deliver();ack();
        check(journal.equals(List.of(1L,2L,1L,1L)),"manual same-person recheck");
        main.timer.run();sample(1,5500);sample(1,5800);sample(1,6100);sample(1,6400);
        check(repeatCount==2&&actor.queued==null,"manual rescan did not re-enable repeat reminder");
        sample(-1,6500);
        check(diagnosticView.text.contains("照片同步")&&actor.queued==null,"unknown guidance delayed");
        sample(-1,6800);sample(-1,7100);deliver();ack();
        check(liveTitle.text.equals("未匹配到会员")&&pageResults==0,"no-match inline");
        main.timer.run();sample(-1,8000);sample(-1,8400);sample(-1,8900);
        check(actor.queued==null&&journal.size()==5,"unknown duplicated");
        sample(1,8910);sample(1,9120);sample(1,9510);
        check(actor.queued==null&&repeatCount==2,"A-unknown-A created a new event or announcement");
        ready=false;updateScanReadiness("离线",false);sample(3,9700);sample(3,10000);
        check(actor.queued==null&&scanState==ScanState.UNAVAILABLE&&!rescanButton.enabled,"offline");
        ready=true;updateScanReadiness("",true);
        check(scanState==ScanState.PAUSED,"reconnect auto-opened camera");
        scanState=ScanState.RUNNING;result("请核对","",false,"review");
        check(pageResults==1,"missing result must stop for review");
        allowed=VerifyMode.SINGLE;
        check(!result("通过","",true,"pass")&&pageResults==1&&speeches==5,"revoked mode delivered result");
        scanMode=VerifyMode.SINGLE;result("人员不存在","",false,"noMatch");
        check(pageResults==2,"single must still use the result page");
        System.out.println("PASS: continuous frames, inline decisions, delayed ACK, no stale pass, repeat, policy stop and single result");
    }
    public static void main(String[] args){new ContinuousTest().run();}
}
"""
with tempfile.TemporaryDirectory(prefix="ykt-continuous-") as work:
    path = Path(work) / "ContinuousTest.java"
    path.write_text(harness.replace("__METHODS__", methods), encoding="utf-8")
    files = ["TerminalAppPolicy", "TerminalAttemptGate", "TerminalResultType", "TerminalDecisionText"]
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", work, str(path),
                    *(str(base / (name + ".java")) for name in files)], check=True)
    subprocess.run(["java", "-cp", work, "ContinuousTest"], check=True, timeout=20)
