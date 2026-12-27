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
    section(runtime, "    public void frame(", "    private volatile long nextPrecheckFrame"),
    section(runtime, "    public boolean visitorLeft(", "    private void connect("),
    section(runtime, "    private static String guidance(", "    private void localFeedback("),
    section(activity, "    @Override public boolean canPromptRepeat(", "    private void updateRescanButton("),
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
        int getVisibility(){return visibility;}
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
        static class Match {boolean present;long user,unknown;String failure;}
        void forgetUnknown(){}
        boolean ready(){return true;}
        Match identify(Object store,byte[] bytes,int w,int h,int rotation,boolean continuous){
            Match m=new Match();m.present=bytes[0]!=0;m.user=Math.max(0,bytes[0]);
            m.failure=bytes[0]==-2?"GUIDE_SINGLE_FACE":bytes[0]==-4?"LIVENESS_FAILED":bytes[0]<0?"NO_MATCH":"";
            if("NO_MATCH".equals(m.failure))m.unknown=-bytes[0];
            return m;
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
    interface Listener {void diagnostics(String s); boolean canPromptRepeat(boolean returning);}
    final Listener listener=new Listener(){
        public void diagnostics(String s){ContinuousTest.this.diagnostics(s);}
        public boolean canPromptRepeat(boolean returning){return ContinuousTest.this.canPromptRepeat(returning);}
    };
    final View resultView=new View(),diagnosticView=new View(),startButton=new View(),rescanButton=new View(),scanIndicator=new View(),
        liveIcon=new View(),liveTitle=new View(),liveBanner=new View(),camera=new View(),cameraPreview=new View();
    boolean nextVisitorPending,local=true,platform=true,mutedNext;int nextCount;
    Runnable clearLiveResult;
    VerifyMode activeMode=VerifyMode.CONTINUOUS,scanMode=activeMode,allowed=VerifyMode.CHOOSE;
    long lastDiagnostics,readyNetworkEpoch,viewEpoch;
    String lastFrameHint="";
    String speechUtterance="";
    ContinuousTest voicePlayer=this;
    boolean busy(){return !speechUtterance.isEmpty();}
    boolean ackInFlight;
    int repeatCount;
    boolean waitingForLiveReceipt,matchPending,review,destroyed,rearmUnjournaledAttempt;
    boolean foreground=true,scanPage=true,scanning=true,authorized=true,ready=true;
    boolean preparing,precheckVisible;
    String scanSession="original",session="original";
    long scanNetwork=7,network=7;
    int pageResults,speeches;
    final List<Long> journal=new ArrayList<>();
    boolean ready(){return ready;}
    boolean preparingScan(){return preparing&&!ready;}
    String currentSessionId(){return session;}
    long startNetworkGeneration(){return network;}
    void precheckFrame(byte[] bytes,int width,int height,int rotation){}
    boolean hasReview(){return review;}
    boolean libraryReady(){return true;}
    boolean hasCurrentNetwork(long connection){return true;}
    boolean loginExpired(){return false;}
    boolean waitingForDecision(){return ackInFlight;}
    boolean localVoice(){return local;}
    boolean voiceAllowed(){return platform;}
    void speakResult(String category,String text,boolean open){
        if(open!=category.equals("pass"))throw new AssertionError("wrong voice category");
        if(text.equals("人员重复扫描")&&!category.equals("repeat"))throw new AssertionError("repeat clip");
        if(text.equals("请下一位正对镜头")&&!category.equals("nextVisitor"))throw new AssertionError("next clip");
        if(!local||!platform||text.trim().isEmpty())return;
        if(text.equals("人员重复扫描"))repeatCount++;
        else if(text.equals("请下一位正对镜头"))nextCount++;
        else speeches++;
    }
    void stopSpeech(){speechUtterance="";}
    void updateStaffNotice(){}
    JSONObject feedbackMessage(String key){
        check(key.equals("repeat")||key.equals("nextVisitor"),"wrong feedback");
        return mutedNext&&key.equals("nextVisitor")?new JSONObject():null;
    }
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
        boolean pass=match.user==1||match.user==2;
        String type=pass?"pass":match.user==3?"notEffective":match.user==4?"singlePoint":
            match.user==5?"notOpened":"LIVENESS_FAILED".equals(match.failure)?"liveness":"noMatch";
        boolean shown=result(TerminalResultType.title(type),"播报",pass,type);
        if(shown)gate.presented(pass);
        matchPending=false;frameQueued.set(false);
    }
    void sample(int id,long t){SystemClock.now=t;frame(new byte[]{(byte)id},1,1,0);}
    void deliver(){Runnable r=actor.queued;actor.queued=null;r.run();}
    void ack(){review=false;updateScanReadiness("",true);}
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    __METHODS__
    void cold(VerifyMode mode){
        scanMode=activeMode=mode;
        ready=false;preparing=true;
        updateScanReadiness("正在加载本地特征 563 / 1282",false);
        check(scanState==ScanState.RUNNING&&precheckVisible&&resultView.text.contains("暂勿放行"),"precheck prompt");
        check(startButton.enabled&&!rescanButton.enabled&&scanIndicator.text.contains("人脸预检"),"pause and rescan");
        check(!result("核验通过","请放行",true,"pass")&&!result("人员不存在","",false,"noMatch"),"stale decision during precheck");
        diagnostics("请正对镜头");
        updateScanReadiness("正在加载本地特征 660 / 1282",false);
        check(diagnosticView.text.equals("请正对镜头")&&scanIndicator.text.indexOf("1282")==-1,"overwrote live guide with sync text");
        sample(1,1000);sample(1,1300);sample(-1,25000);sample(-1,26000);
        check(actor.queued==null&&pageResults==0&&speeches==0&&scanState==ScanState.RUNNING,"early decision or camera interruption");
        preparing=false;ready=true;
        updateScanReadiness("",true);
        check(scanState==ScanState.RUNNING&&!precheckVisible&&resultView.text.equals(mode==VerifyMode.SINGLE?"正在核验":"连续核验中"),"same-page promotion");
        sample(1,27000);check(actor.queued==null,"stale frame counted");
        sample(1,27200);deliver();
        check(journal.equals(List.of(1L)),"fresh admission without second start");
    }
    void interruptedCold(){
        ready=false;preparing=true;updateScanReadiness("",false);
        preparing=false;updateScanReadiness("网络已断开",false);
        check(scanState==ScanState.UNAVAILABLE&&!startButton.enabled,"network loss");
        preparing=true;updateScanReadiness("",false);
        check(scanState==ScanState.PAUSED&&startButton.enabled,"manual resume missing");
        ready=true;updateScanReadiness("",true);
        check(scanState==ScanState.PAUSED,"restoration automatically opened the camera");
        scanState=ScanState.RUNNING;network++;
        updateScanReadiness("迟到的心跳",true);
        check(scanState==ScanState.PAUSED&&!result("通过","",true,"pass"),"route change kept the old camera");
        scanState=ScanState.STARTING;network--;session="new";
        updateScanReadiness("已连接",true);
        check(scanState==ScanState.PAUSED&&!result("通过","",true,"pass"),"session change kept the previous camera");
        System.out.println("PASS: precheck guides, manual pause, session with single and continuous transitions, fresh frames only");
    }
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
        check(!waitingForLiveReceipt&&nextCount==0&&rescanButton.enabled,"slow ACK did not restore UI");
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
        check(actor.queued==null,"one unstable frame produced a denial");
        sample(-1,6800);sample(-1,7100);deliver();ack();
        check(liveTitle.text.equals("人员不存在")&&pageResults==0,"no-match inline");
        main.timer.run();sample(-1,8000);sample(-1,8400);sample(-1,8900);
        check(actor.queued==null&&journal.size()==5,"unknown duplicated");
        sample(1,8910);sample(1,9120);sample(1,9510);
        check(actor.queued==null&&repeatCount==3,"A-unknown-A failed to keep the previous pass");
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
    void stable(int id,long at,String expected){
        int n=journal.size();
        sample(id,at);sample(id,at+100);
        check(actor.queued==null,"premature "+id);
        sample(id,at+200);
        check(actor.queued!=null,"blocked or delayed "+expected+" after "+n);
        if(id<0)check(resultView.text.equals("人员不存在"),"unknown did not get immediate local feedback");
        deliver();ack();
        check(journal.size()==n+1&&liveTitle.text.equals(expected)&&liveBanner.visibility==View.VISIBLE,"wrong decision for "+id+" got "+liveTitle.text);
    }
    void stress(){
        long t=1000;
        final int loops=5000;
        int expectedRepeats=0;
        long start=System.nanoTime();
        for(int i=0;i<loops;i++){
            stable(1,t,"核验通过");
            Runnable first=main.timer;
            stable(3,t+300,"年票未生效");
            first.run();
            check(liveTitle.text.equals("年票未生效"),"old pass timer overwrote denial");
            sample(3,t+650);sample(3,t+950);sample(3,t+1250);
            main.timer.run();sample(3,t+1400);
            check(repeatCount==expectedRepeats&&liveTitle.text.equals("年票未生效")&&liveBanner.visibility==View.VISIBLE,"denial became repeat or disappeared");
            stable(-1,t+1500,"人员不存在");
            sample(-1,t+1800);sample(-1,t+2100);sample(-1,t+2400);
            check(actor.queued==null,"same unknown recorded twice");
            stable(-3,t+2500,"人员不存在");
            stable(4,t+2800,"单点入园限制");
            stable(5,t+3100,"年票未开通");
            // Neither denied card, single-point restriction nor unknown may
            // announce a repeat, or erase the previous person's PASS.
            check(repeatCount==expectedRepeats,"denied person heard repeat");
            sample(1,t+3400);sample(1,t+3600);
            check(actor.queued==null&&repeatCount==++expectedRepeats&&resultView.text.equals("人员重复扫描"),"reappeared after denials");
            for(int j=1;j<30;j++)sample(1,t+3600+j*100);
            check(repeatCount==expectedRepeats,"repeat spam");
            sample(1,t+6600);
            check(repeatCount==++expectedRepeats&&actor.queued==null,"third scan lost");
            sample(0,t+6700);sample(0,t+7500);sample(0,t+8300);
            check(nextCount==i+1&&resultView.text.equals("请下一位正对镜头"),"missing visitor departure");
            sample(0,t+9200);
            check(nextCount==i+1,"next visitor announced twice");
            sample(1,t+9300);sample(1,t+9500);
            check(repeatCount==++expectedRepeats&&actor.queued==null,"same person after leaving re-admitted");
            stable(2,t+9600,"核验通过");
            check(journal.size()==7*(i+1)&&pageResults==0&&scanState==ScanState.RUNNING,"interrupted camera or extra admission");
            t+=10000;
        }
        check(speeches==35000&&repeatCount==15000&&nextCount==5000,"totals mismatch");
        System.out.println("PASS MIX loops="+loops+" journal="+journal.size()+" reminders="+repeatCount+" next="+nextCount+" wall_ms="+(System.nanoTime()-start)/1000000);
    }
    void delayed(){
        stable(1,100,"核验通过");
        speechUtterance="in-flight";sample(0,400);sample(0,1200);sample(0,2000);
        main.timer.run();check(nextCount==0,"cut off speech");
        speechUtterance="";showNextVisitorIfReady();showNextVisitorIfReady();
        check(nextCount==1,"lost delayed prompt");
        stable(3,2400,"年票未生效");
        for(int i=0;i<25;i++){gate.memberUpdated(2);sample(3,2700+i*200);}
        check(repeatCount==0&&actor.queued==null,"background sync erased current denial");
        gate.memberUpdated(3);
        stable(3,8000,"年票未生效");
        sample(0,8300);sample(0,9100);sample(0,9900);
        ackInFlight=true;ready=false;main.timer.run();
        check(nextCount==1,"pending receipt spoke");
        ready=true;ackInFlight=false;ack();
        check(nextCount==2,"no invitation after late ack");
        stable(2,10400,"核验通过");main.timer.run();
        local=false;
        sample(2,11000);sample(2,11300);sample(2,11600);
        check(repeatCount==0&&resultView.text.equals("人员重复扫描"),"local mute or visual");
        sample(0,11700);sample(0,12500);sample(0,13300);
        check(nextCount==2,"local mute");
        local=true;platform=false;
        stable(1,13400,"核验通过");main.timer.run();
        sample(0,13700);sample(0,14500);sample(0,15300);
        check(nextCount==2,"platform mute");
        platform=true;mutedNext=true;
        stable(2,15500,"核验通过");main.timer.run();
        sample(0,15800);sample(0,16600);sample(0,17400);
        check(nextCount==2,"per-prompt mute");
        mutedNext=false;
        stable(1,17600,"核验通过");speechUtterance="old";
        sample(0,17900);sample(0,18700);sample(0,19500);main.timer.run();
        stable(2,19700,"核验通过");speechUtterance="";showNextVisitorIfReady();
        check(nextCount==2,"stale next-visitor voice");
        setScanState(ScanState.PAUSED);showNextVisitorIfReady();check(nextCount==2,"background voice");
        System.out.println("PASS: slow receipt, speech sequencing, local and platform mute, targeted member updates");
    }
    public static void main(String[] args){
        new ContinuousTest().cold(VerifyMode.SINGLE);new ContinuousTest().cold(VerifyMode.CONTINUOUS);
        new ContinuousTest().interruptedCold();
        new ContinuousTest().run();new ContinuousTest().delayed();new ContinuousTest().stress();
    }
}
"""
with tempfile.TemporaryDirectory(prefix="ykt-continuous-") as work:
    path = Path(work) / "ContinuousTest.java"
    path.write_text(harness.replace("__METHODS__", methods), encoding="utf-8")
    files = ["TerminalAppPolicy", "TerminalAttemptGate", "TerminalResultType", "TerminalDecisionText"]
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", work, str(path),
                    *(str(base / (name + ".java")) for name in files)], check=True)
    subprocess.run(["java", "-cp", work, "ContinuousTest"], check=True, timeout=20)
