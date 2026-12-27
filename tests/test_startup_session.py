"""Exercise the startup and address decisions using production methods and local doubles."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
terminal = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
runtime = (terminal / "TerminalRuntime.java").read_text(encoding="utf-8")
activity = (terminal / "TerminalEntryActivity.java").read_text(encoding="utf-8")
restore = runtime[runtime.index("    private void restoreSession("):runtime.index("    String fingerprint(")]
settings = runtime[runtime.index("    String platformOrigin("):runtime.index("    public void attach(")]
connect = runtime[runtime.index("    private void connect()"):runtime.index("    public synchronized void login(")]
connection = runtime[runtime.index("    private void configureConnection("):runtime.index("    public void sdkAuthorization(")]
view = activity[activity.index("    private boolean loginAllowed("):activity.index("    private void showLogin(")]

harness = """
import java.util.*;
import com.lingluren.yikatong.terminal.TerminalEndpointPolicy;

public class StartupSessionTest {
    static final String ORIGINAL="https://original.example";
    static final String OTHER="https://other.example";
    static final String LEGACY="https://yktapi.qiliai.com";
    static final String PRODUCTION=TerminalEndpointPolicy.PRODUCTION_ORIGIN;

    static final class JSONObject {
        final String value;
        JSONObject(){this("");}
        JSONObject(String value){
            if(value.equals("invalid-json"))throw new IllegalArgumentException("invalid JSON");
            this.value=value;
        }
        String optString(String key){return key.equals("origin")?value:"fixture-token";}
        String getString(String key){return optString(key);}
    }
    static final class Preferences {
        String value=OTHER, pending;
        int saves;
        boolean fail;
        String getString(String key,String fallback){return value==null?fallback:value;}
        Preferences edit(){return this;}
        Preferences putString(String key,String next){pending=next;return this;}
        boolean commit(){if(fail)return false;value=pending;saves++;return true;}
    }
    static final class Context {
        static final int MODE_PRIVATE=0;
        final Preferences prefs=new Preferences();
        Preferences getSharedPreferences(String name,int mode){return prefs;}
    }
    static final class TerminalLicenseManager {
        static TerminalLicenseManager get(Context context){return new TerminalLicenseManager();}
        void startIfIdle(){}
    }
    static final class Store {
        JSONObject current=new JSONObject(ORIGINAL);
        boolean fail,unreadableFeedback;
        String cachedFeedback="{}";
        JSONObject active() {
            if(fail)throw new IllegalStateException("disk unavailable");
            return current;
        }
        long pendingCount(String id){return 4;}
        String metadata(String key,String fallback){
            if(unreadableFeedback)throw new IllegalStateException("feedback decryption failed");
            return cachedFeedback;
        }
    }
    static final class Presence {
        String origin="", identity="";
        void configure(String next,String fingerprint){origin=next;identity=fingerprint;}
    }
    interface Done {void done(String error);}
    static final class PlatformClient {
        final String origin;
        String token="";
        PlatformClient(String origin){this.origin=TerminalEndpointPolicy.requestOrigin(origin);}
        void token(String token){this.token=token;}
    }
    static final class Runtime {
        final Context context=new Context();
        final Store store=new Store();
        final Presence presence=new Presence();
        JSONObject session,feedback,appConfig;
        boolean hasSession,signingIn;
        String configOrigin="",platformReachability="",lastStatus="";
        PlatformClient client;
        boolean identityUnavailable;
        long endpointEpoch;
        int configChecks;
        volatile String sessionRestoreBlock="loading";
        long pendingEvents;
        boolean reviewed;
        String fingerprint(){
            if(identityUnavailable)throw new IllegalStateException("identity unavailable");
            return "fixture";
        }
        String currentSessionId(){return "original-session";}
        void refreshReview(){reviewed=true;}
        void emit(String s){lastStatus=s;}
        String safe(Throwable e){return e.getMessage();}
        void checkAppConfig(Done done){configChecks++;}
        boolean signingIn(){return signingIn;}
        boolean hasSession(){return hasSession;}
        __RUNTIME__
    }
    static final class License {
        boolean checking;
        License state(){return this;}
        boolean busy(){return checking;}
    }
    final Runtime runtime=new Runtime();
    final License license=new License();
    boolean loginPage=true,foreground=true,authorized,loginSubmitted;
    int homes;
    void showAccount(){homes++;loginPage=false;}
    __VIEW__

    static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    static void blocked(Runtime runtime){
        int saves=runtime.context.prefs.saves;
        String saved=runtime.context.prefs.value;
        try{runtime.savePlatformOrigin("https://third.example");throw new AssertionError("address was editable");}
        catch(IllegalStateException expected){}
        check(runtime.context.prefs.saves==saves&&saved.equals(runtime.context.prefs.value),"blocked change was written to preferences");
    }
    public static void main(String[] args){
        StartupSessionTest authFirst=new StartupSessionTest();
        authFirst.authorized=true;
        check(!authFirst.loginAllowed()&&!authFirst.resumeRestoredAccount(),"authorization bypassed pending restore");
        blocked(authFirst.runtime);
        authFirst.runtime.restoreSession();
        check(authFirst.resumeRestoredAccount()&&authFirst.homes==1&&!authFirst.resumeRestoredAccount(),"SDK-before-storage did not navigate exactly once");
        check(authFirst.runtime.pendingEvents==4&&authFirst.runtime.reviewed,"original receipts or review not restored");
        check(ORIGINAL.equals(authFirst.runtime.client.origin)&&ORIGINAL.equals(authFirst.runtime.presence.origin)
            &&ORIGINAL.equals(authFirst.runtime.configOrigin)&&ORIGINAL.equals(authFirst.runtime.platformOrigin()),"stale preference split the active session routes");
        check(authFirst.runtime.context.prefs.saves==1&&ORIGINAL.equals(authFirst.runtime.context.prefs.value),"restored origin was not retained after restart");
        blocked(authFirst.runtime);

        StartupSessionTest migrated=new StartupSessionTest();
        migrated.runtime.store.current=new JSONObject(LEGACY);
        migrated.runtime.context.prefs.value=LEGACY;
        migrated.runtime.restoreSession();
        check(migrated.runtime.hasSession&&migrated.runtime.pendingEvents==4&&migrated.runtime.reviewed,"cutover discarded active session or pending review");
        check(LEGACY.equals(migrated.runtime.store.current.optString("origin"))&&"fixture-token".equals(migrated.runtime.client.token),"signed historical session changed");
        check(PRODUCTION.equals(migrated.runtime.client.origin)&&PRODUCTION.equals(migrated.runtime.presence.origin)
            &&PRODUCTION.equals(migrated.runtime.configOrigin)&&PRODUCTION.equals(migrated.runtime.platformOrigin())
            &&PRODUCTION.equals(migrated.runtime.context.prefs.value),"cutover split business, config and communication destinations");
        blocked(migrated.runtime);

        for(String saved:new String[]{null,LEGACY,PRODUCTION}){
            StartupSessionTest loggedOut=new StartupSessionTest();
            loggedOut.runtime.store.current=null;loggedOut.runtime.context.prefs.value=saved;
            loggedOut.runtime.restoreSession();
            check(PRODUCTION.equals(loggedOut.runtime.platformOrigin())&&PRODUCTION.equals(loggedOut.runtime.configOrigin),
                "new or logged-out terminal did not choose the new official API");
        }

        StartupSessionTest afterLogout=new StartupSessionTest();
        afterLogout.runtime.store.current=null;
        afterLogout.runtime.context.prefs.value=authFirst.runtime.context.prefs.value;
        afterLogout.runtime.restoreSession();
        check(ORIGINAL.equals(afterLogout.runtime.platformOrigin())&&afterLogout.runtime.context.prefs.saves==0,"a cold start after logout switched away from the restored origin");

        StartupSessionTest storageFirst=new StartupSessionTest();
        storageFirst.runtime.context.prefs.value=ORIGINAL;
        storageFirst.runtime.restoreSession();
        check(storageFirst.runtime.context.prefs.saves==0,"matching origin should not rewrite preferences");
        storageFirst.foreground=false;
        check(!storageFirst.resumeRestoredAccount(),"background event changed the visible destination");
        storageFirst.foreground=true;storageFirst.license.checking=true;
        storageFirst.loginSubmitted=true;
        check(!storageFirst.resumeRestoredAccount(),"the explicit login callback lost its destination");
        storageFirst.loginSubmitted=false;
        check(storageFirst.resumeRestoredAccount(),"resume after background was blocked by unresolved SDK state");

        StartupSessionTest failedWrite=new StartupSessionTest();
        failedWrite.runtime.context.prefs.fail=true;
        failedWrite.runtime.restoreSession();failedWrite.authorized=true;
        check(failedWrite.resumeRestoredAccount()&&ORIGINAL.equals(failedWrite.runtime.configOrigin)
            &&failedWrite.runtime.lastStatus.contains("未能保存原平台地址"),"preference save failure must keep original routing and report the problem");

        for(boolean corruptEnvelope:new boolean[]{false,true}){
            StartupSessionTest optionalCache=new StartupSessionTest();
            optionalCache.authorized=true;
            optionalCache.runtime.store.cachedFeedback="invalid-json";
            optionalCache.runtime.store.unreadableFeedback=corruptEnvelope;
            optionalCache.runtime.restoreSession();
            check(optionalCache.resumeRestoredAccount()&&optionalCache.runtime.pendingEvents==4&&optionalCache.runtime.reviewed
                &&ORIGINAL.equals(optionalCache.runtime.configOrigin),"unreadable feedback cache must not fence the original session");
            check(optionalCache.runtime.feedback.value.isEmpty(),"unknown feedback must use defaults until a live heartbeat");
        }

        StartupSessionTest retry=new StartupSessionTest();
        retry.runtime.store.fail=true;retry.runtime.restoreSession();
        blocked(retry.runtime);
        check(!retry.loginAllowed()&&retry.runtime.configOrigin.isEmpty(),"a failed storage read authorized an account or platform change");
        retry.runtime.store.fail=false;retry.runtime.store.current=null;retry.runtime.restoreSession();
        check(retry.loginAllowed()&&!retry.resumeRestoredAccount()&&OTHER.equals(retry.runtime.configOrigin),"fresh device did not honor its configured address");
        retry.runtime.signingIn=true;blocked(retry.runtime);retry.runtime.signingIn=false;
        retry.runtime.savePlatformOrigin(ORIGINAL);
        check(retry.runtime.context.prefs.saves==1&&ORIGINAL.equals(retry.runtime.platformOrigin())&&ORIGINAL.equals(retry.runtime.presence.origin),"normal explicit address change failed");
        retry.runtime.identityUnavailable=true;
        int earlierChecks=retry.runtime.configChecks;
        retry.runtime.savePlatformOrigin(OTHER);
        check(OTHER.equals(retry.runtime.configOrigin)&&retry.runtime.presence.identity.isEmpty()&&retry.runtime.configChecks==earlierChecks+1,
            "missing local identity blocked the independent public connection check");
        System.out.println("PASS startup session, connection and navigation independent of SDK, address lock, and preserved receipts");
    }
}
""".replace("__RUNTIME__", restore + settings + connection + connect).replace("__VIEW__", view)

with tempfile.TemporaryDirectory(prefix="ykt-startup-session-") as work:
    test_file = Path(work) / "StartupSessionTest.java"
    test_file.write_text(harness, encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", work, test_file, terminal / "TerminalEndpointPolicy.java"], check=True)
    subprocess.run(["java", "-cp", work, "StartupSessionTest"], check=True, timeout=20)
