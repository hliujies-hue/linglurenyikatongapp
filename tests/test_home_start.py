"""Run the activity's actual start and cancellation methods against a controlled clock."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
src = (root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalEntryActivity.java").read_text(encoding="utf-8")
home = src[src.index("    private void showAccount()"):src.index("        LinearLayout metrics=card(root)")]
click = home[home.index("startButton=action(workspace,homeAction(),()->{") + len("startButton=action(workspace,homeAction(),()->{"):home.rindex("        },true);")]
methods = src[src.index("    private Runnable pendingStart;"):src.index("    private void addStaffNotice(")]
methods += src[src.index("    private void addSyncAction("):src.index("    private void showSyncPage(")]
methods += src[src.index("    private void resumeGrantedScan("):src.index("    @Override protected void onPostResume(")]
scan = src[src.index("    private void showScan(VerifyMode requested)"):src.index("    private boolean syncPage")]
con = src[src.index('continueVerification=pageActionPair("继续核验"'):src.index("    @Override public void onBackPressed()")]
assert not any("showSyncPage" in part or "查看同步进度" in part for part in [home, methods, scan, con])
assert "waitForStart(requested)" in scan and "waitForStart(null)" in con
assert 'menu(sync,"查看人员同步与核验回执",this::showSyncPage)' in src
maintenance = src[src.index("    private void showMaintenance()"):src.index("    private void startScanning()")]
assert "addSyncStart(" not in maintenance and '"开始核验"' not in maintenance
sync = src[src.index("    private void addSyncAction("):src.index("    private String deviceTime(")]
assert 'addSyncAction(loading);' in sync and sync.count('"立即同步"')==1
assert '"设备诊断"' not in sync and '"开始核验"' not in sync and '"返回核验首页"' in sync
assert "showScan(" not in sync and "requestCamera(" not in sync
for view, key in [("maintenanceAccount", "accountName"), ("maintenanceScenic", "scenicName")]:
    assert view + '=miniRow(' in src and view + '=null;' in src
    assert view + '.setText(profile.optString("' + key + '"' in maintenance
assert 'if(!runtime.canStartScan()){waitForStart(requested);return;}' in scan
assert 'if(modeDialog!=null&&(runtime.verifyModes()!=VerifyMode.CHOOSE||!runtime.canStartScan()' in src
for marker in ("private LinearLayout page(String title,boolean navigation){", "protected void onPause() {", "protected void onDestroy() {"):
    assert "cancelPendingStart();" in src[src.index(marker):src.index(marker)+235],marker
assert "progressPendingStart();" in src[src.index("public void status(String value"):src.index("private void updateScanReadiness(")]
assert "progressPendingStart();" in src[src.index("public void changed("):src.index("private boolean loginAllowed()")]

harness = r"""
public class TerminalEntryActivity {
    enum VerifyMode {SINGLE,CONTINUOUS,CHOOSE,UNAVAILABLE}
    static class RuntimeFixture {
        String session="one",update="",block="",unsupported="";
        boolean expired,exiting,review,exit,failed,ready,precheck;
        long network=7;int retries;
        void syncNow(String owner){ok(session.equals(owner));retries++;}
        VerifyMode mode=VerifyMode.CHOOSE;
        String currentSessionId(){return session;}boolean hasSession(){return !session.isEmpty();}
        long startNetworkGeneration(){return network;}
        String requiredUpdateVersion(){return update;}boolean loginExpired(){return expired;}
        boolean exitingSession(){return exiting;}boolean hasReview(){return review;}
        boolean accountRequiresExit(){return exit;}boolean libraryFailed(){return failed;}
        String recognitionNetworkBlock(){return unsupported;}String appBlockedReason(){return block;}
        VerifyMode verifyModes(){return mode;}boolean ready(){return ready;}void retry(){retries++;}
        boolean canStartScan(){return ready||precheck;}
    }
    static class SystemClock {static long t=50;static long elapsedRealtime(){return t;}}
    static class Handler {
        Runnable task;
        void removeCallbacks(Runnable r){if(task==r)task=null;}
        void postDelayed(Runnable r,long ms){if(task!=null||ms!=15000)throw new AssertionError();task=r;}
    }
    static class Toast {
        static final int LENGTH_LONG=1;
        static Toast makeText(TerminalEntryActivity owner,String text,int length){owner.message=text;return new Toast();}
        void show(){}
    }
    static class Text {
        String value="相机预览";String getText(){return value;}
        void setText(String v){value=v;}
    }
    static class LinearLayout {}
    static class Button {boolean enabled;Runnable tap;void setEnabled(boolean value){enabled=value;}}
    Button syncAction;
    Button action(LinearLayout parent,String title,Runnable tap,boolean primary){
        ok(primary&&title.equals("立即同步"));Button b=new Button();b.tap=tap;syncAction=b;return b;
    }
    boolean syncPage,maintenancePage;
    String permissionSession="";
    long permissionNetwork=-1;
    int grantedScanPage=-1;
    boolean destroyed,foreground=true,accountPage=true,resultPage,authorized=true,camera=true;
    String message="",page="";int launches,permissions,pageVersion=5;
    Text startButton=new Text(),previewGuide=new Text();
    RuntimeFixture runtime=new RuntimeFixture();Handler main=new Handler();
    void showLogin(){page="login";}void showAppUpdate(){page="update";}
    void showReauthentication(){page="reauth";}void showRecoveryReview(){page="review";}
    void showMaintenance(){page="maintenance";}void showActivation(){page="license";}
    void showDiagnostics(){page="diagnostics";}void updateContinueVerification(){page=homeAction();}
    void requestCamera(boolean scan){permissions++;}boolean cameraAllowed(){return camera;}
    void showScan(){showScan(VerifyMode.CHOOSE);}
    void showScan(VerifyMode mode){
        if(!runtime.canStartScan()||!foreground||destroyed||!authorized||!camera||runtime.review||runtime.expired||runtime.exit||runtime.network<0||!runtime.hasSession()||!runtime.update.isEmpty())throw new AssertionError("unsafe start");
        launches++;page=mode.toString();
    }
    __METHODS__
    void tap(){__CLICK__}
    static void ok(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args){
        TerminalEntryActivity a=new TerminalEntryActivity();
        ok(a.homeAction().equals("开始核验"));
        a.tap();Runnable prior=a.main.task;
        ok(a.pendingStart!=null&&a.launches==0&&a.runtime.retries==1&&a.homeAction().equals("取消启动"));
        a.tap();ok(a.main.task==null&&a.homeAction().equals("开始核验"));
        a.tap();a.runtime.ready=true;prior.run();ok(a.launches==0);a.progressPendingStart();
        ok(a.launches==1&&a.main.task==null);a.progressPendingStart();ok(a.launches==1);
        a=new TerminalEntryActivity();a.runtime.ready=true;a.tap();ok(a.launches==1&&a.runtime.retries==0);
        a=new TerminalEntryActivity();a.runtime.precheck=true;a.tap();
        ok(a.launches==1&&a.runtime.retries==0&&a.main.task==null&&!a.runtime.ready);
        a=new TerminalEntryActivity();a.waitForStart(VerifyMode.SINGLE);a.runtime.precheck=true;
        a.progressPendingStart();ok(a.launches==1&&a.page.equals("SINGLE")&&a.main.task==null);
        SystemClock.t+=24000;a.runtime.ready=true;a.progressPendingStart();ok(a.launches==1);
        // Personnel sync never requests the camera, even with a ready library.
        a=new TerminalEntryActivity();a.accountPage=false;a.syncPage=true;
        a.addSyncAction(new LinearLayout());a.camera=false;a.syncAction.tap.run();
        ok(a.runtime.retries==1&&a.launches==0&&a.permissions==0);
        a.runtime.ready=true;a.camera=true;a.syncAction.tap.run();
        ok(a.runtime.retries==2&&a.launches==0&&a.permissions==0);
        a.foreground=false;a.syncAction.tap.run();a.foreground=true;
        a.runtime.session="other";a.syncAction.tap.run();a.runtime.session="one";
        a.pageVersion++;a.syncAction.tap.run();ok(a.runtime.retries==2);
        a.permissionSession=a.runtime.session;a.permissionNetwork=a.runtime.network;
        a.grantedScanPage=a.pageVersion;a.resumeGrantedScan();ok(a.launches==0);
        a.syncPage=false;a.maintenancePage=true;a.grantedScanPage=a.pageVersion;
        a.resumeGrantedScan();ok(a.launches==0);
        for(boolean home:new boolean[]{true,false}){
            a=new TerminalEntryActivity();a.accountPage=home;a.resultPage=!home;a.runtime.ready=true;
            a.permissionSession=a.runtime.session;a.permissionNetwork=a.runtime.network;
            a.grantedScanPage=a.pageVersion;a.foreground=false;a.resumeGrantedScan();ok(a.launches==0);
            a.foreground=true;a.resumeGrantedScan();a.resumeGrantedScan();ok(a.launches==1);
            a.grantedScanPage=a.pageVersion;a.runtime.network++;a.resumeGrantedScan();ok(a.launches==1);
            a.runtime.network--;a.grantedScanPage=a.pageVersion;a.runtime.session="other";
            a.resumeGrantedScan();ok(a.launches==1);
        }
        a=new TerminalEntryActivity();a.authorized=false;a.checkingAuthorization=true;a.tap();a.runtime.ready=true;a.progressPendingStart();
        ok(a.launches==0);a.authorized=true;a.checkingAuthorization=false;a.progressPendingStart();ok(a.launches==1);
        a=new TerminalEntryActivity();a.authorized=false;a.tap();ok(a.page.equals("license"));
        a=new TerminalEntryActivity();a.runtime.review=true;a.tap();ok(a.page.equals("review"));
        a=new TerminalEntryActivity();a.runtime.update="199";a.tap();ok(a.page.equals("update"));
        a=new TerminalEntryActivity();a.runtime.expired=true;a.tap();ok(a.page.equals("reauth"));
        a=new TerminalEntryActivity();a.runtime.network=-1;a.tap();ok(a.main.task==null&&a.message.contains("网络"));
        a=new TerminalEntryActivity();a.camera=false;a.tap();a.runtime.ready=true;a.progressPendingStart();ok(a.permissions==1&&a.launches==0);
        a=new TerminalEntryActivity();a.waitForStart(VerifyMode.CONTINUOUS);a.runtime.ready=true;a.progressPendingStart();
        ok(a.page.equals("CONTINUOUS")&&a.launches==1);
        a=new TerminalEntryActivity();a.accountPage=false;a.resultPage=true;a.waitForStart(null);
        a.runtime.ready=true;a.progressPendingStart();ok(a.launches==1&&a.main.task==null);
        for(int n=0;n<17000;n++){
            a=new TerminalEntryActivity();a.tap();Runnable timer=a.main.task;
            switch(n%17){
                case 0:a.runtime.update="199";break;
                case 1:a.runtime.expired=true;break;
                case 2:a.runtime.review=true;break;
                case 3:a.runtime.network++;break;
                case 4:a.runtime.session="new";break;
                case 5:a.runtime.exit=true;break;
                case 6:a.destroyed=true;break;
                case 7:a.foreground=false;break;
                case 8:a.pageVersion++;break;
                case 9:a.runtime.failed=true;break;
                case 10:a.authorized=false;break;
                case 11:a.runtime.block="disabled";break;
                case 12:a.runtime.mode=VerifyMode.UNAVAILABLE;break;
                case 13:a.runtime.network=-1;break;
                case 14:a.runtime.exiting=true;break;
                case 15:SystemClock.t+=15000;break;
                case 16:a.cancelPendingStart();break;
            }
            a.runtime.ready=true;a.progressPendingStart();timer.run();a.progressPendingStart();
            ok(a.launches==0&&a.main.task==null&&a.pendingStart==null);
        }
        System.out.println("PASS: start from home/result, pending start exactly once, permission, retry, 17000 cancellation races and no automatic sync navigation");
    }
}
""".replace("__METHODS__", methods).replace("__CLICK__",click)

with tempfile.TemporaryDirectory(prefix="ykt-start-") as tmp:
    java = Path(tmp)/"TerminalEntryActivity.java"
    java.write_text(harness,encoding="utf-8")
    subprocess.run(["javac","-encoding","UTF-8","-d",tmp,str(java)],check=True)
    subprocess.run(["java","-cp",tmp,"TerminalEntryActivity"],check=True)
