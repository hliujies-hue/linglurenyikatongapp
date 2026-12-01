"""Exercise the production update dialog with controllable cache and activity state."""
from pathlib import Path
import subprocess
import tempfile

source = (Path(__file__).resolve().parents[1] / (
    "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalEntryActivity.java"
)).read_text(encoding="utf-8")
methods = source[source.index("    private void promptRequiredUpdate()"):source.index("    private void checkAppUpdate()")]
harness = r'''
public class TerminalUpdatePromptTest {
    boolean checkingUpdate,foreground=true,destroyed;
    String promptedUpdate="";
    int pageVersion,dialogs;
    TerminalAppUpdater appUpdater;
    final Runtime runtime=new Runtime();
    int dialogTheme(){return 0;}
    boolean isFinishing(){return false;}
    static class JSONObject {
        final String version;
        JSONObject(String version){this.version=version;}
        String optString(String key){return key.equals("latestVersion")?version:"";}
    }
    static class Runtime {
        String required="0.7.46-early",version=required;
        JSONObject appConfig(){return new JSONObject(version);}
        String requiredUpdateVersion(){return required;}
        String apkRateProof(Object url){return "";}
    }
    static class TerminalProtocol {static final String VERSION="0.7.45";}
    static class TerminalAppPolicy {static boolean older(String from,String to){return true;}}
    interface CacheCallback {void done(boolean available);}
    static class TerminalAppUpdater {
        CacheCallback pending;
        int reads;
        TerminalAppUpdater(Object activity,java.util.function.Supplier<JSONObject> config,java.util.function.Function<Object,String> proof){}
        static String releaseKey(JSONObject c){return c.optString("latestVersion");}
        void inspectDownloaded(JSONObject config,CacheCallback callback){pending=callback;reads++;}
        void installReady(){}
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
                    Builder setPositiveButton(String text,Callback cb){return this;}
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
        System.out.println("PASS: forced update survives a page switch, shows once, and honors background and cleared policy");
    }
}
'''
with tempfile.TemporaryDirectory() as temp:
    java = Path(temp) / "TerminalUpdatePromptTest.java"
    java.write_text(harness.replace("__PRODUCTION__", methods), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", temp, str(java)], check=True)
    subprocess.run(["java", "-cp", temp, "TerminalUpdatePromptTest"], check=True)
