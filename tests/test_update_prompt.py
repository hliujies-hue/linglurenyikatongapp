"""Exercise the production update dialog with controllable cache and activity state."""
from pathlib import Path
import subprocess
import tempfile

source = (Path(__file__).resolve().parents[1] / (
    "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalEntryActivity.java"
)).read_text(encoding="utf-8")
methods = source[source.index("    private boolean beginUpdateCheck()"):source.index("    private TerminalCamera camera;")]
pause = source[source.index("protected void onPause()"):source.index("protected void onDestroy()")]
resume = source[source.index("protected void onResume()"):source.index("protected void onPause()")]
assert pause.index("foreground=false;") < pause.index("appUpdater.pause()") < pause.index("cancelUpdateCheck();")
assert resume.index("foreground=true;") < resume.index("appUpdater.resume()")
assert "appUpdater.sessionChanged()" in source
harness = r'''
public class TerminalUpdatePromptTest {
    boolean checkingUpdate,foreground=true,destroyed;
    String promptedUpdate="";
    int pageVersion,dialogs,updateCheckRequest,updateCheckPage;
    android.app.AlertDialog.Builder.Callback positive;
    TerminalAppUpdater appUpdater;
    final Runtime runtime=new Runtime();
    int dialogTheme(){return 0;}
    boolean isFinishing(){return false;}
    void applyAppConfig(){}
    static class JSONObject {
        final String version;
        JSONObject(String version){this.version=version;}
        String optString(String key){return key.equals("latestVersion")?version:"";}
    }
    static class Runtime {
        String required="0.7.46-early",version=required;
        int checks;
        java.util.function.Consumer<String> networkResponse;
        void checkAppConfig(java.util.function.Consumer<String> callback){checks++;networkResponse=callback;}
        JSONObject appConfig(){return new JSONObject(version);}
        String requiredUpdateVersion(){return required;}
        String session="session";
        String currentSessionId(){return session;}
        String apkRateProof(Object url){return "";}
    }
    static class TerminalProtocol {static final String VERSION="0.7.45";}
    static class TerminalAppPolicy {static boolean older(String from,String to){return true;}}
    interface CacheCallback {void done(boolean available);}
    static class TerminalAppUpdater {
        CacheCallback pending;
        int reads;
        TerminalAppUpdater(Object activity,java.util.function.Supplier<JSONObject> config,java.util.function.Function<Object,String> proof,java.util.function.Supplier<String> session){}
        static String releaseKey(JSONObject c){return c.optString("latestVersion");}
        void inspectDownloaded(JSONObject config,CacheCallback callback){pending=callback;reads++;}
        int installations;
        void installReady(){installations++;}
        void start(JSONObject c){}
    }
    static class android {
        static class view {
            static class ContextThemeWrapper {
                final TerminalUpdatePromptTest owner;
                ContextThemeWrapper(TerminalUpdatePromptTest owner,int theme){this.owner=owner;}
            }
        }
        static class app {
            static class AlertDialog {
                static class Builder {
                    final TerminalUpdatePromptTest owner;
                    interface Callback {void action(Object dialog,int button);}
                    Builder(android.view.ContextThemeWrapper wrapper){owner=wrapper.owner;}
                    Builder setTitle(String title){return this;}
                    Builder setMessage(String body){return this;}
                    Builder setPositiveButton(String text,Callback cb){owner.positive=cb;return this;}
                    Builder setNegativeButton(String text,Callback cb){return this;}
                    void show(){owner.dialogs++;}
                }
            }
        }
    }
    static class TerminalDialogBuilder extends android.app.AlertDialog.Builder {
        TerminalDialogBuilder(android.view.ContextThemeWrapper wrapper){super(wrapper);}
    }
    __PRODUCTION__
    static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    public static void main(String[] args) {
        TerminalUpdatePromptTest t=new TerminalUpdatePromptTest();
        t.promptRequiredUpdate();
        t.pageVersion++;
        t.appUpdater.pending.done(false);
        check(t.dialogs==0&&t.appUpdater.reads==2&&t.promptedUpdate.isEmpty(),"page switch must retry without latching");
        t.appUpdater.pending.done(false);
        t.promptRequiredUpdate();
        check(t.dialogs==1&&t.appUpdater.reads==2&&t.promptedUpdate.equals(t.runtime.required),"prompt once after it is visible");
        t.runtime.required=t.runtime.version="0.7.47-new";
        t.promptRequiredUpdate();
        t.foreground=false;
        t.appUpdater.pending.done(false);
        check(t.dialogs==1,"no dialog while backgrounded");
        t.foreground=true;
        t.promptRequiredUpdate();
        t.runtime.required="";
        t.appUpdater.pending.done(false);
        check(t.dialogs==1,"cleared force must not open an optional dialog");
        t.showAppUpdate();
        t.appUpdater.pending.done(true);
        check(t.dialogs==2,"manual update still available");
        t.showAppUpdate();
        int previousReads=t.appUpdater.reads;
        t.runtime.version="0.7.48-published-while-checking";
        t.appUpdater.pending.done(false);
        check(t.dialogs==2&&t.appUpdater.reads==previousReads+1&&t.checkingUpdate,"manual request must inspect the current release after the publication changes");
        t.appUpdater.pending.done(false);
        check(t.dialogs==3&&!t.checkingUpdate,"refreshed result did not return to the manual update dialog");

        t.checkAppUpdate();t.checkAppUpdate();
        check(t.runtime.checks==1,"manual network check can start twice for the same page");
        java.util.function.Consumer<String> departed=t.runtime.networkResponse;
        t.pageVersion++;departed.accept("网络失败");
        check(t.dialogs==3&&!t.checkingUpdate,"network error appeared on the next page");

        t.checkAppUpdate();
        java.util.function.Consumer<String> background=t.runtime.networkResponse;
        t.foreground=false;t.cancelUpdateCheck();t.foreground=true;
        t.checkAppUpdate();
        java.util.function.Consumer<String> current=t.runtime.networkResponse;
        background.accept(null);
        check(t.checkingUpdate&&t.dialogs==3,"pre-background reply replaced the reopened request");
        current.accept("网络失败");
        check(t.dialogs==4&&!t.checkingUpdate,"current network error did not allow retry");

        t.checkAppUpdate();
        java.util.function.Consumer<String> oldPage=t.runtime.networkResponse;
        t.pageVersion++;
        t.checkAppUpdate();
        current=t.runtime.networkResponse;
        oldPage.accept(null);
        check(t.dialogs==4&&t.checkingUpdate,"previous page success interfered with reopened maintenance");
        current.accept(null);
        CacheCallback oldCache=t.appUpdater.pending;
        t.pageVersion++;t.checkAppUpdate();
        oldCache.done(false);
        check(t.dialogs==4&&t.checkingUpdate,"old cache result ended the current network request");
        t.runtime.networkResponse.accept(null);
        t.appUpdater.pending.done(false);
        check(t.dialogs==5&&!t.checkingUpdate,"latest retry did not show the current update dialog");
        t.showAppUpdate();t.appUpdater.pending.done(true);
        t.runtime.session="other";t.positive.action(null,0);
        check(t.appUpdater.installations==0,"old account dialog could install");
        t.showAppUpdate();t.appUpdater.pending.done(true);
        t.pageVersion++;t.positive.action(null,0);
        check(t.appUpdater.installations==0,"previous page dialog could install");
        t.showAppUpdate();t.appUpdater.pending.done(true);t.positive.action(null,0);
        check(t.appUpdater.installations==1,"current page cannot install");
        System.out.println("PASS: current update dialog survives release changes, and stale network/cache responses are fenced across navigation and resume");
    }
}
'''
with tempfile.TemporaryDirectory() as temp:
    java = Path(temp) / "TerminalUpdatePromptTest.java"
    java.write_text(harness.replace("__PRODUCTION__", methods), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", temp, str(java)], check=True)
    subprocess.run(["java", "-cp", temp, "TerminalUpdatePromptTest"], check=True)
