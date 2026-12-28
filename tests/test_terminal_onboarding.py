"""Run the real portal probe and login with fixture HTTP and a deferred SDK."""
from pathlib import Path
import subprocess
import tempfile

terminal = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
source = (terminal / "TerminalRuntime.java").read_text(encoding="utf-8")
begin = source.index("    public synchronized void login(")
end = source.index("\n    }", begin) + len("\n    }")
login = source[begin:end]
begin = source.index("    void probePlatform(")
end = source.index("    private String terminalRateProof(", begin)
probe = source[begin:end]
activity = (terminal / "TerminalEntryActivity.java").read_text(encoding="utf-8")
login_page = activity[activity.index("    private void showLogin("):activity.index("    private void showAccount(")]
assert "showAccount();" in login_page and "授权码" not in login_page
assert "/api/terminal/license/restore" not in source
status_labels = activity[activity.index("    private String authorizationStatus("):activity.index("    private void refreshAlgorithmStatus(")]
primary_action = activity[activity.index("    private String homeAction("):activity.index("    private void addStaffNotice(")]
on_primary_click = activity[activity.index("        startButton=action(workspace,homeAction()"):activity.index("        LinearLayout metrics=card(root)")]
assert on_primary_click.index("if(!authorized){showActivation();return;}") < on_primary_click.index("if(cameraAllowed())showScan()")
assert on_primary_click.index("if(!authorized){showActivation();return;}") < on_primary_click.index("if(!runtime.canStartScan())")

harness = r"""
package com.lingluren.yikatong.terminal;
import java.util.*;

public class TerminalOnboardingTest {
    interface Done { void done(String error); }
    interface Stats { void done(JSONObject config,String error); }
    interface Listener { void communication(String status); }
    private static final class JSONObject {
        private final Map<String,String> values = new HashMap<>();
        JSONObject put(String key,Object value){values.put(key,String.valueOf(value));return this;}
        boolean has(String key){return values.containsKey(key);}
        long optLong(String key,long fallback){try{return Long.parseLong(values.get(key));}catch(Exception ignored){return fallback;}}
        String getString(String key){return values.get(key);}
        String optString(String key){return values.getOrDefault(key,"");}
    }
    private static final class Handler { void post(Runnable run){run.run();} }
    private static final class Presence {
        String status(){return "registration unverified";}
        void retry(){}
    }
    private static final class Runner {
        void execute(Runnable run){run.run();}
        void offer(Runnable run){}
    }
    private static final class TerminalProtocol {static final String VERSION="fixture";}
    private static final class Gate {void reset(){}}
    private static final class Home {
        final HomeRuntime runtime=new HomeRuntime();
        boolean authorized,checkingAuthorization;
        Runnable pendingStart;
        static final class HomeRuntime {
            boolean libraryReady,libraryFailed,ready,loginExpired;
            String requiredUpdateVersion(){return "";}
            boolean loginExpired(){return loginExpired;}
            boolean exitingSession(){return false;}
            boolean hasReview(){return false;}
            boolean accountRequiresExit(){return false;}
            String recognitionNetworkBlock(){return "";}
            boolean libraryFailed(){return libraryFailed;}
            boolean libraryReady(){return libraryReady;}
            boolean ready(){return ready;}
        }
        __STATUS_LABELS__
        __PRIMARY_ACTION__
    }
    private static final class TerminalLicenseManager {
        private final TerminalOnboardingTest test;
        private TerminalLicenseManager(TerminalOnboardingTest test){this.test=test;}
        static TerminalLicenseManager get(TerminalOnboardingTest test){return new TerminalLicenseManager(test);}
        void startIfIdle(){test.calls.add("sdk-request");}
    }
    private final class Store {
        boolean libraryBelongsTo(String origin){return false;}
        String libraryIdForBind(String origin){return "fixture-library";}
        JSONObject bind(JSONObject candidate){calls.add("durable-session");return candidate;}
    }
    private final TerminalOnboardingTest context=this;
    private long networkEpoch,endpointEpoch;
    private String configOrigin="https://fixture.invalid";
    private final Runner configWorker=new Runner();
    void savePlatformOrigin(String candidate){if(hasSession)throw new IllegalStateException("session changed");configOrigin=candidate;}
    private final Runner actor=new Runner();
    private final Runner algorithms=new Runner();
    private final Store store=new Store();
    private final Gate gate=new Gate();
    private final Handler main=new Handler();
    private final Presence presence=new Presence();
    boolean syncConnected(){return true;}
    String communicationStatus(){return presence.status();}
    private final List<String> calls=new ArrayList<>();
    private JSONObject session;
    private Listener listener=status->{};
    private PlatformClient configClient,client;
    private JSONObject reviewOutcome,uiProfile;
    private String platformReachability="waiting";
    private boolean changingLicense,signingIn,validAccount=true,reachableConfig=true,validLibrary=true;
    private boolean libraryResetPending,hasSession,loginExpired,ready,pendingPeople,platformSynced,rosterReady;
    private boolean renewalDue;
    private long renewAt,nextTick,syncFailures,lastHeartbeat,lastHeartbeatWall;
    private String lastSyncError,overview;
    private String outcome;
    private final class PlatformClient {
        static class ApiException extends RuntimeException {
            final int status;
            ApiException(int status,String message){super(message);this.status=status;}
        }
        final String target;
        String token="";
        PlatformClient(String url){target=url;}
        String origin(){return target;}
        void token(String value){token=value;}
        void rateProof(String value){}
        void logout(){calls.add("temporary-signout");}
        JSONObject request(String path,JSONObject body){
            switch(path){
                case "/api/terminal/app-config":
                    calls.add("public-config");
                    check(token.isEmpty(),"public check sent a credential");
                    return reachableConfig?new JSONObject().put("revision","0"):new JSONObject();
                case "/api/terminal/login":
                    calls.add("staff-login");
                    if(!validAccount)throw new ApiException(401,"fixture-account-error");
                    return new JSONObject().put("accessToken","fixture-login").put("username","Staff");
                case "/api/terminal/bind":
                    calls.add("device-bind");
                    check("fixture-login".equals(token)&&"fixture-device".equals(body.getString("fingerprint")),
                        "binding skipped authenticated same-device identity");
                    return new JSONObject().put("libraryMode","SHARED").put("libraryId",validLibrary?"fixture-library":"unexpected-library");
                default:
                    throw new AssertionError("Unexpected route: "+path);
            }
        }
    }
    String sessionRestoreBlock="";
    boolean restoringRecords;
    String fingerprint(){calls.add("device-identity");return "fixture-device";}
    String terminalRateProof(String ignored){return "";}
    void acceptAppConfig(String origin,JSONObject config,boolean isPublic){}
    String safe(Throwable error){return error.getMessage();}
    static void complete(Done done,String error){done.done(error);}
    void pauseCamera(){}
    void emit(String text){}
    void refreshReview(){}
    void tick(){calls.add("business-sync");}
    __PROBE__
    __LOGIN__
    void checkConnection(){fetchAppConfig(error->outcome=error);}
    void login(){login(configOrigin,"staff","fixture-password",error->{outcome=error;if(error==null)calls.add("login-complete");});}

    static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    public static void main(String[] args){
        TerminalOnboardingTest merging=new TerminalOnboardingTest();
        merging.changingLicense=true;merging.login();
        check(merging.outcome.contains("更换")&&merging.calls.isEmpty(),"login ran during license change");
        merging.changingLicense=false;
        merging.restoringRecords=true;merging.login();
        check(merging.outcome.contains("恢复")&&merging.calls.isEmpty(),"login ran while restoring");
        TerminalOnboardingTest settings=new TerminalOnboardingTest();
        String original=settings.configOrigin,candidate="https://second.invalid";
        settings.reachableConfig=false;
        settings.probePlatform(candidate,(config,error)->check(config==null&&error!=null,"invalid response accepted"));
        check(original.equals(settings.configOrigin)&&!settings.platformReachable(),"failed check replaced old origin");
        settings.reachableConfig=true;
        settings.probePlatform(candidate,(config,error)->{
            check(error==null&&config!=null&&original.equals(settings.configOrigin),"probe committed early");
            settings.hasSession=true;
            try{settings.commitProbedPlatform(candidate,config);throw new AssertionError("bound host replaced");}catch(IllegalStateException expected){}
            check(original.equals(settings.configOrigin),"active session lost its origin");
            settings.hasSession=false;
            settings.commitProbedPlatform(candidate,config);
            check(candidate.equals(settings.configOrigin)&&settings.platformReachable(),"checked host unavailable on return to login");
        });
        check(settings.calls.equals(List.of("public-config","public-config")),"host probe sent account or device information");
        TerminalOnboardingTest test=new TerminalOnboardingTest();
        test.login();
        check(test.calls.isEmpty()&&test.outcome!=null,"unchecked address received staff authentication");
        test.reachableConfig=false;
        test.checkConnection();
        check(!test.platformReachable()&&test.outcome!=null,"unrelated response passed as a valid platform");
        test.calls.clear();
        test.reachableConfig=true;
        test.checkConnection();
        check(test.platformReachable()&&test.outcome==null&&test.calls.equals(List.of("public-config")),
            "public reachability attempted registration, staff login or SDK");
        test.calls.clear();
        test.validAccount=false;
        test.login();
        check(test.calls.equals(List.of("staff-login","temporary-signout"))&&"fixture-account-error".equals(test.outcome),
            "bad credentials reached local identity or SDK");
        test.calls.clear();
        test.validAccount=true;
        test.validLibrary=false;
        test.login();
        check(test.calls.equals(List.of("staff-login","device-identity","device-bind","temporary-signout"))
            && test.outcome.contains("共享人员库")&&!test.hasSession,"foreign library reached a persisted business session");
        test.calls.clear();
        test.validLibrary=true;
        test.login();
        check("Staff".equals(test.session.optString("username")),"canonical account name lost after login");
        check(test.calls.equals(List.of("staff-login","device-identity","device-bind","durable-session","login-complete","sdk-request","business-sync"))
            && test.outcome==null&&test.hasSession,"SDK held back successful login or business synchronization");
        check(TerminalMessages.recoveryGuidance("原设备会话不存在").contains("待确认记录"),
            "old session guidance omitted the pending-record check");
        check(TerminalMessages.recoveryGuidance("本机设备档案已被平台删除").contains("本机标识摘要"),
            "deleted archive guidance omitted the diagnostic identity");
        Home home=new Home();
        TerminalActivationGate activation=new TerminalActivationGate();
        long request=activation.start();
        activation.fingerprint(request,true);
        check(home.authorizationStatus(activation.state()).equals("校验中"),"real verification should be described as ongoing");
        activation.slow(request);
        check(home.authorizationStatus(activation.state()).equals("自动复查中"),"slow verification was not distinguished");
        activation.finish(request,1005);
        check(home.authorizationStatus(activation.state()).equals("未就绪")
            && home.libraryStatus(activation.state()).equals("待授权")
            && home.homeAction().equals("算法授权"),"absent local material was presented as indefinite model preparation");
        home.runtime.loginExpired=true;
        check(home.homeAction().contains("重新验证"),"authorization action bypassed original account recovery");
        home.runtime.loginExpired=false;
        request=activation.start();
        activation.fingerprint(request,true);
        activation.finish(request,0);
        home.authorized=true;
        check(home.authorizationStatus(activation.state()).equals("已授权")
            && home.homeAction().equals("开始核验")&&!home.runtime.ready()
            && home.libraryStatus(activation.state()).equals("准备中"),"startup replaced the admission action or granted access");
        home.runtime.libraryFailed=true;
        check(home.libraryStatus(activation.state()).equals("加载失败"),"native model failure was displayed as preparation");
        home.runtime.libraryFailed=false;
        home.runtime.libraryReady=true;
        home.runtime.ready=true;
        check(home.libraryStatus(activation.state()).equals("已就绪")
            && home.homeAction().equals("开始核验"),"actual model and platform readiness did not enable admission");
        System.out.println("PASS independent HTTPS, authenticated device registration, durable login, and business sync while SDK is unresolved");
    }
}
""".replace("__PROBE__", probe).replace("__LOGIN__", login).replace("__STATUS_LABELS__", status_labels).replace("__PRIMARY_ACTION__", primary_action)

with tempfile.TemporaryDirectory(prefix="ykt-terminal-onboarding-") as temp:
    java = Path(temp) / "TerminalOnboardingTest.java"
    java.write_text(harness, encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", temp, str(java),
                    str(terminal / "TerminalActivationGate.java"),
                    str(terminal / "TerminalEndpointPolicy.java"),
                    str(terminal / "TerminalMessages.java")], check=True)
    subprocess.run(["java", "-cp", temp, "com.lingluren.yikatong.terminal.TerminalOnboardingTest"], check=True, timeout=20)
