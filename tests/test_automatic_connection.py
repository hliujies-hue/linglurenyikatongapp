"""Run the real foreground checks, coalescing and login dispatch with test doubles."""
from pathlib import Path
import tempfile
import subprocess

src = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
runtime = (src / "TerminalRuntime.java").read_text(encoding="utf8")
view = (src / "TerminalEntryActivity.java").read_text(encoding="utf8")
def between(s, begin, end):
    a = s.index(begin)
    return s[a:s.index(end, a)]

check = between(runtime,"    private volatile long endpointEpoch;","    // A candidate host")
retry = between(runtime,"    boolean connectionChecking(){","    public void diagnostics(")
auto = between(view,"    private Runnable pendingConnectionCheck;","    private String loginConnectionLabel(")
login = between(view, "            final String origin=runtime.platformOrigin();\n            TerminalRuntime.Done finished=", "        });\n        if(restoring.isEmpty()")
assert "startConnectionCheck();" in between(view,"    private void showLogin(String","    private final class PasswordInput")
assert "startConnectionCheck();" in between(view,"    private void showDiagnostics(Runnable","    private void showMaintenance()")
assert "cancelConnectionCheck();" in between(view,"    private LinearLayout page(String title,boolean","    private void addSupport(")
assert "cancelConnectionCheck();" in between(view,"    @Override protected void onPause()", "    @Override protected void onDestroy()")
assert "runtime.login(" not in auto and "savePlatformOrigin(" not in auto
assert "route!=networkEpoch||address!=endpointEpoch" in runtime

harness = r"""
import java.util.*;
public class TerminalRuntime {
    interface Done { void done(String error); }
    interface Listener { void communication(String text); }
    static class TerminalMessages { static String recoveryGuidance(String e){return e;} }
    static class Box {
        String value="";
        void setText(String s){value=s;} String getText(){return value;}
        void setEnabled(boolean b){} void setTextColor(int c){} void requestFocus(){} void enable(boolean b){}
        void refreshHardwareFingerprint(){}
    }
    static class Handler {
        Runnable delayed;
        void post(Runnable r){r.run();}
        void postDelayed(Runnable r,int delay){if(delayed!=null)throw new AssertionError();delayed=r;}
        void removeCallbacks(Runnable r){if(r==delayed)delayed=null;}
        void next(){Runnable r=delayed;delayed=null;r.run();}
    }
    static class Presence {
        int reports;
        boolean missing,busy,up;
        boolean checking(){return busy;}
        boolean needsIdentity(){return missing;}
        void configure(String endpoint,String id){if(!"fingerprint".equals(id))throw new AssertionError();missing=false;reports++;}
        void retry(){reports++;}
        String status(){return "status";}
        boolean online(){return up;}
    }
    final TerminalRuntime runtime=this;
    final Presence presence=new Presence();
 String communicationStatus(){return presence.status();}
    final Handler main=new Handler();
    final Box status=new Box(),license=new Box(),loginConnection=new Box(),login=new Box(),user=new Box(),entry=new Box(),modify=new Box(),password=new Box();
    Listener listener;
    final int ALERT=1;
    int pageVersion,accessEpoch,fetches,syncs,logins,home,identityReads,restore;
    boolean foreground=true,loginPage=true,diagnosticsPage,destroyed,hasSession,signingIn,loginSubmitted,reachable;
    String sessionRestoreBlock="",platformReachability="",configOrigin="https://test.invalid";
    long networkEpoch;
    final Queue<Runnable> pending=new ArrayDeque<>();
    final java.util.concurrent.Executor configWorker=pending::add,actor=Runnable::run;
    final ArrayList<Done> responses=new ArrayList<>();
    String fingerprint(){identityReads++;return "fingerprint";}
    boolean platformReachable(){return reachable;}
    boolean hasSession(){return hasSession;} boolean signingIn(){return signingIn;}
    String platformOrigin(){return configOrigin;}
    void retry(){syncs++;}
    void complete(Done done,String e){done.done(e);}
    void restoreSession(){restore++;}
    void fetchAppConfig(Done done){fetches++;responses.add(done);}
    void respond(String e){reachable=e==null;responses.remove(0).done(e);}
    void showAccount(){home++;} void showLogin(){}
    void login(String origin,String name,String value,Done done){
        if(!platformReachable()||!value.equals("fixture")||!origin.equals(configOrigin))throw new AssertionError();
        logins++;hasSession=true;done.done(null);
    }
    boolean loginAllowed(){return !loginSubmitted;} boolean isFinishing(){return false;}
    String loginConnectionLabel(){return "label";}
    void tap(){
        if(loginSubmitted)return;
        loginSubmitted=true;
        int version=pageVersion;
        String name="test",secret="fixture";
        password.value=secret;
        __LOGIN__
    }
    __CONFIG__
    __RETRY__
    __AUTO__
    static void expect(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        TerminalRuntime t=new TerminalRuntime();
        t.checkAppConfig(null); // startup
        t.startConnectionCheck();t.tap();t.tap();
        expect(t.logins==0&&t.pending.size()==1&&t.presence.reports==1);
        t.pending.remove().run();t.main.next();
        expect(t.fetches==1&&t.pending.isEmpty()&&t.presence.reports==1);
        t.respond(null);expect(t.logins==1&&t.home==1&&!t.loginSubmitted);
        t.main.next();expect(t.main.delayed==null);
        for(int what=0;what<6;what++){
            t=new TerminalRuntime();t.startConnectionCheck();t.tap();t.pending.remove().run();
            if(what==0)t.pageVersion++;
            if(what==1)t.foreground=false;
            if(what==2)t.accessEpoch++;
            if(what==3){t.configOrigin="https://changed.invalid";t.endpointEpoch++;}
            if(what==4)t.networkEpoch++;
            t.respond(what==5?"offline":null);
            expect(t.logins==0);
            if(what!=0)expect(!t.loginSubmitted);
        }
        t=new TerminalRuntime();t.loginPage=false;t.diagnosticsPage=true;t.hasSession=true;
        t.startConnectionCheck();expect(t.syncs==1&&t.presence.reports==1);
        t.pending.remove().run();t.presence.up=true;t.respond(null);
        t.main.next();expect(t.main.delayed==null&&t.syncs==1&&t.fetches==1);
        t.startConnectionCheck();expect(t.syncs==2&&t.pending.size()==1);
        Runnable stale=t.main.delayed;t.cancelConnectionCheck();stale.run();expect(t.syncs==2);
        t=new TerminalRuntime();t.diagnosticsPage=true;t.loginPage=false;t.presence.missing=true;
        t.startConnectionCheck();expect(t.identityReads==1&&!t.presence.missing&&t.syncs==0);
        for(int i=0;i<3;i++){
            t.pending.remove().run();t.respond("offline");
            if(i<2)t.main.next();
        }
        expect(t.fetches==3&&t.logins==0&&t.main.delayed==null&&t.presence.reports==3);
        t=new TerminalRuntime();t.configOrigin="";t.retryConnection();
        expect(t.pending.isEmpty()&&t.presence.reports==0&&!t.platformReachability.isEmpty());
        t=new TerminalRuntime();t.sessionRestoreBlock="pending";t.retryConnection();
        expect(t.restore==1&&t.pending.isEmpty()&&t.presence.reports==0);
        t=new TerminalRuntime();t.checkAppConfig(null);t.networkEpoch++;t.checkAppConfig(null);
        t.pending.remove().run();t.pending.remove().run();expect(t.fetches==1);
        t.respond(null);expect(!t.connectionChecking());
        t.foreground=false;t.startConnectionCheck();expect(t.main.delayed==null&&t.pending.isEmpty());
        System.out.println("PASS automatic login and diagnostics, missing identity, retry bound, coalescing, pause, navigation and network switch");
    }
}
"""
with tempfile.TemporaryDirectory() as work:
    code = harness.replace("__CONFIG__",check).replace("__RETRY__",retry).replace("__AUTO__",auto).replace("__LOGIN__",login)
    path = Path(work)/"TerminalRuntime.java"
    path.write_text(code, encoding="utf8")
    subprocess.run(["javac","-encoding","UTF-8",path],check=True)
    subprocess.run(["java","-cp",work,"TerminalRuntime"],check=True)
