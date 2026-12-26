"""Exercise the live-decision window and single pre-dispatch retry without a phone."""
from pathlib import Path
import subprocess
import tempfile

source = (Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalRuntime.java").read_text(encoding="utf-8")
methods = source[source.index("    private static final long LIVE_RESULT_WINDOW_MS"):source.index("    private void acceptMatch(")]
methods += source[source.index("    public boolean waitingForDecision("):source.index("    public void foreground(")]
harness = r"""
import java.util.*;
import java.net.SocketTimeoutException;
class WeakNetworkTest {
    static class SystemClock {
        static long now;
        static long elapsedRealtime(){return now;}
    }
    static class TimeUnit {
        static final TimeUnit MILLISECONDS=new TimeUnit();
        static Runnable afterDelay=()->{};
        void sleep(long delay){
            check(delay>=1000&&delay<=1250,"ignored Retry-After or unbounded jitter");
            SystemClock.now+=delay;afterDelay.run();
        }
    }
    static void check(boolean good,String why){if(!good)throw new AssertionError(why);}
    record JSONObject(String id){
        String optString(String key){return key.equals("state")?"ACTIVE":id;}
        boolean optBoolean(String key){return key.equals("persisted")&&id.equals("one");}
        long optLong(String key){return id.equals("one")?1:0;}
    }
    static class TerminalAppPolicy {
        enum VerifyMode { SINGLE,CONTINUOUS; boolean allows(VerifyMode next){return this==next;} }
    }
    TerminalAppPolicy.VerifyMode activeMode=TerminalAppPolicy.VerifyMode.CONTINUOUS,allowed=activeMode;
    TerminalAppPolicy.VerifyMode verifyModes(){return allowed;}
    boolean signingIn,changingLicense,platformSynced=true,sdk=true;
    JSONObject latestOutcome=new JSONObject("one"),session=new JSONObject("session1");
    boolean hasReview(){return reviewOutcome!=null;}
    boolean libraryReady(){return sdk;}
    long lastHeartbeat=1;
    static class PlatformClient {
        static class ApiException extends Exception {
            static final int LOCAL_BUSY=-1;
            int status=503,code=0;
            long retryAfterMillis=1000;
            boolean verificationNotStarted=true;
        }
        Exception cause=new ApiException();
        int calls;
        boolean alwaysBusy;
        JSONObject original;
        JSONObject request(String route,JSONObject event)throws Exception{
            check(route.equals("/api/terminal/verify"),"unexpected request");
            if(++calls==1){original=event;throw cause;}
            check(calls==2&&event==original,"new identity or excessive attempts");
            if(alwaysBusy)throw cause;
            return event;
        }
    }
    static class Main {
        TreeMap<Long,Runnable> timers=new TreeMap<>();
        void postDelayed(Runnable action,long delay){timers.put(delay,action);}
    }
    static class Listener {
        int notices,reviews;
        void diagnostics(String value){notices++;}
        void result(String value,String speech,boolean open,String type){
            check(!open&&speech.isEmpty()&&type.equals("review"),"late admission");
            reviews++;
        }
    }
    final PlatformClient client=new PlatformClient();
    final Main main=new Main();
    final Listener listener=new Listener();
    final Random jitter=new Random(67);
    JSONObject reviewOutcome=new JSONObject("one");
    long viewEpoch=1;
    boolean scanning=true,connected=true,restoringRecords,ready=true,loginExpired,settingsOpen;
    long pendingEvents=1,networkEpoch=1,readyNetworkEpoch=1;
    final Object networkIdentity=new Object();
    final java.util.concurrent.atomic.AtomicBoolean frameQueued=new java.util.concurrent.atomic.AtomicBoolean(true);
    static class Queue {boolean stalled(){return false;}}
    final Queue algorithms=new Queue();
    String appBlockedReason(){return "";}
    boolean hasCurrentNetwork(long id){return connected&&id==1;}
    __METHODS__
    static void attempt(int scenario)throws Exception{
        WeakNetworkTest t=new WeakNetworkTest();
        JSONObject event=t.reviewOutcome;
        SystemClock.now=1500;
        TimeUnit.afterDelay=()->{};
        PlatformClient.ApiException error=(PlatformClient.ApiException)t.client.cause;
        switch(scenario){
        case 1:error.verificationNotStarted=false;break;
        case 2:t.client.cause=new SocketTimeoutException();break;
        case 3:error.status=429;break;
        case 4:error.retryAfterMillis=45000;break;
        case 5:SystemClock.now=3001;break;
        case 6:TimeUnit.afterDelay=()->t.connected=false;break;
        case 7:TimeUnit.afterDelay=()->t.viewEpoch++;break;
        case 8:TimeUnit.afterDelay=()->t.scanning=false;break;
        case 9:TimeUnit.afterDelay=()->t.reviewOutcome=new JSONObject("next");break;
        case 10:t.client.alwaysBusy=true;break;
        case 11:TimeUnit.afterDelay=()->SystemClock.now=6000;break;
        case 12:TimeUnit.afterDelay=()->t.restoringRecords=true;break;
        }
        try{
            JSONObject response=t.verifyLive(1,1,0,event);
            check(response==event&&scenario==0,"unexpected live result");
        }catch(Exception failure){check(scenario!=0&&failure==t.client.cause,"incorrect failure");}
        check(t.client.calls==((scenario==0||scenario==10)?2:1),"attempt count "+scenario);
    }
    public static void main(String[] args)throws Exception{
        for(int i=0;i<=12;i++)attempt(i);
        for(int i=0;i<=18;i++){
            WeakNetworkTest t=new WeakNetworkTest();SystemClock.now=800;
            t.frameQueued.set(false);
            t.presentedEpoch=t.viewEpoch;t.presentedSession="session1";t.presentedEventId="one";
            check(t.waitingForDecision(),"saved result lost preview before review clear");
            t.reviewOutcome=null;
            check(t.waitingForDecision(),"saved result lost preview after review clear");
            switch(i){
                case 0:t.activeMode=TerminalAppPolicy.VerifyMode.SINGLE;break;
                case 1:t.allowed=TerminalAppPolicy.VerifyMode.SINGLE;break;
                case 2:t.viewEpoch++;break;
                case 3:t.scanning=false;break;
                case 4:t.networkEpoch++;break;
                case 5:t.connected=false;break;
                case 6:t.loginExpired=true;break;
                case 7:t.signingIn=true;break;
                case 8:t.session=new JSONObject("session2");break;
                case 9:t.sdk=false;break;
                case 10:t.settingsOpen=true;break;
                case 11:t.restoringRecords=true;break;
                case 12:t.pendingEvents=2;break;
                case 13:t.reviewOutcome=new JSONObject("two");break;
                case 14:t.presentedEventId="";break;
                case 15:t.latestOutcome=new JSONObject("other");break;
                case 16:t.platformSynced=false;break;
                case 17:SystemClock.now=30001;break;
                case 18:t.pendingEvents=0;break;
            }
            check(!t.waitingForDecision(),"kept stale ACK preview "+i);
        }
        WeakNetworkTest restoring=new WeakNetworkTest();restoring.restoringRecords=true;
        try{restoring.verifyLive(1,1,0,restoring.reviewOutcome);throw new AssertionError("live call during restore");}
        catch(IllegalStateException expected){check(restoring.client.calls==0,"submitted event after restore reservation");}
        PlatformClient.ApiException error=new PlatformClient.ApiException();
        check("TERMINAL_BUSY".equals(verificationFailure(error)),"explicit queue refusal");
        error.verificationNotStarted=false;
        check(verificationFailure(error).isEmpty(),"unknown gateway outcome");
        error.code=PlatformClient.ApiException.LOCAL_BUSY;
        check("TERMINAL_BUSY".equals(verificationFailure(error)),"local cooldown");
        error.code=0;error.status=429;
        check("TERMINAL_RATE_LIMIT".equals(verificationFailure(error)),"request throttled");
        error.status=401;
        check("TERMINAL_LOGIN_EXPIRED".equals(verificationFailure(error)),"login expired");
        for(int status:new int[]{400,403,409}){
            error.status=status;error.code=0;
            check(verificationFailure(error).isEmpty(),"unparsed gateway error");
            error.code=status*100+1;
            check("TERMINAL_VERIFY_REJECTED".equals(verificationFailure(error)),"explicit rejection");
        }
        check(verificationFailure(new SocketTimeoutException()).isEmpty(),"lost response");
        check(verificationFailure(new IllegalStateException()).isEmpty(),"local receipt failure");
        for(int i=0;i<4;i++){
            WeakNetworkTest t=new WeakNetworkTest();SystemClock.now=800;
            t.watchDecision(1,0,"one");
            if(i==1)t.viewEpoch++;
            if(i==2)t.reviewOutcome=new JSONObject("two");
            if(i==3)t.presentedEventId="one"; // ACK took longer than the live result window.
            t.main.timers.get(1000L).run();t.main.timers.get(5200L).run();
            check(t.listener.notices==(i==0?1:0)&&t.listener.reviews==(i==0?1:0),"stale timer");
        }
        System.out.println("PASS: live retries, handover, late receipt and review timers");
    }
}
"""
with tempfile.TemporaryDirectory(prefix="ykt-weak-") as work:
    path = Path(work) / "WeakNetworkTest.java"
    path.write_text(harness.replace("__METHODS__", methods), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", work, path], check=True)
    subprocess.run(["java", "-cp", work, "WeakNetworkTest"], check=True, timeout=20)
