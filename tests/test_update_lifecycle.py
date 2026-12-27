"""Run the updater's UI and installer methods with a controllable UI queue.

The fake package is an empty temporary file. No HTTP, package build or phone.
"""
from pathlib import Path
import subprocess
import tempfile

src = (Path(__file__).resolve().parents[1] /
       "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalAppUpdater.java"
       ).read_text(encoding="utf-8")


def section(first, last):
    return src[src.index(first):src.index(last, src.index(first))]


production = (section("    private static final AtomicBoolean", "    interface CacheCallback")
              + section("    private void finishDownload(", "    private static String sha256(")
              + src[src.index("    private void install("):src.rindex("}")])
assert src.count("finishDownload(active,key,") == 2
assert "checkDownload(key);" in src and "validate(file,version);" in src

harness = r'''
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
class TerminalAppUpdater {
    __PRODUCTION__
    static class JSONObject {
        String version="0.7.82";
        String optString(String name){return "latestVersion".equals(name)?version:"";}
    }
    static class ProgressBar {}
    static class TextView {}
    static class TerminalApkTransfer {
        interface RateProof {}
        boolean stopped;
        void cancel(){stopped=true;}
    }
    static class Build {static class VERSION {static int SDK_INT=31;}}
    static class Uri {static Uri parse(String ignored){return new Uri();}}
    static class Settings {static String ACTION_MANAGE_UNKNOWN_APP_SOURCES="settings";}
    static class FileProvider {static Uri getUriForFile(Activity a,String p,File f){return new Uri();}}
    static class android {static class content {static class ClipData {
        static Object newRawUri(String title,Uri uri){return null;}
    }}}
    static class Intent {
        static String ACTION_VIEW="installer";
        static int FLAG_GRANT_READ_URI_PERMISSION=1;
        final String action;
        Intent(String name,Uri... ignored){action=name;}
        Intent setDataAndType(Uri uri,String type){return this;}
        void addFlags(int flags){}
        void setClipData(Object data){}
    }
    static class Activity {
        boolean finishing,destroyed,allowed;
        final Queue<Runnable> queue=new ArrayDeque<>();
        final List<String> dialogs=new ArrayList<>(),launches=new ArrayList<>();
        void runOnUiThread(Runnable call){queue.add(call);}
        void dispatch(){while(!queue.isEmpty())queue.remove().run();}
        boolean isFinishing(){return finishing;}
        boolean isDestroyed(){return destroyed;}
        String getPackageName(){return "test";}
        Activity getPackageManager(){return this;}
        boolean canRequestPackageInstalls(){return allowed;}
        void startActivity(Intent intent){launches.add(intent.action);}
    }
    static class AlertDialog {
        interface Click {void run(Object dialog,int which);}
        final Activity activity;
        String title;
        boolean dismissed;
        Click positive;
        AlertDialog(Activity a){activity=a;}
        AlertDialog setTitle(String s){title=s;return this;}
        AlertDialog setMessage(String s){return this;}
        AlertDialog setNegativeButton(String s,Click c){return this;}
        AlertDialog setPositiveButton(String s,Click c){positive=c;return this;}
        AlertDialog show(){activity.dialogs.add(title);return this;}
        void dismiss(){dismissed=true;}
        void tap(){positive.run(this,-1);}
    }
    AlertDialog dialog(){return new AlertDialog(activity);}
    static class Scenario {
        String session="first";
        final JSONObject config=new JSONObject();
        final Activity app=new Activity();
        final TerminalAppUpdater updater=new TerminalAppUpdater(app,()->config,null,()->session);
        final AlertDialog bar=new AlertDialog(app);
        final ReadyAPK file=new ReadyAPK(new File("fixture"),releaseKey(config));
        Scenario(){updater.progress=bar;}
        void complete(boolean success){
            updater.finishDownload(bar,file.key,()->{
                if(success)updater.offerInstall("0.7.82",file);
                else updater.message("更新未完成","模拟失败");
            });
        }
        void resume(){updater.resume();updater.resume();app.dispatch();}
        void openPermission(){
            complete(true);app.dispatch();
            updater.notice.tap();updater.notice.tap();
            check(app.launches.equals(List.of("settings")),"expected the settings page only");
            updater.pause();
        }
    }
    static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    public static void main(String[] args){
        for(boolean success:new boolean[]{true,false}){
            Scenario s=new Scenario();
            s.complete(success);s.updater.pause();s.app.dispatch();
            check(s.bar.dismissed&&s.app.dialogs.isEmpty(),"background dialog");
            s.resume();s.updater.pause();s.resume();
            check(s.app.dialogs.equals(List.of(success?"更新已准备好":"更新未完成")),"missing or repeated prompt");
            check(s.app.launches.isEmpty(),"automatic install");
            Scenario late=new Scenario();
            late.updater.pause();late.complete(success);late.resume();
            check(late.app.dialogs.size()==1,"queued completion after resume");
            Scenario changed=new Scenario();
            changed.updater.pause();changed.complete(success);changed.app.dispatch();
            changed.config.version="0.7.83";changed.resume();
            check(changed.app.dialogs.equals(List.of("发布版本已变化")),"stale release");
            for(boolean beforeDispatch:new boolean[]{true,false}){
                Scenario gone=new Scenario();
                gone.updater.pause();gone.complete(success);
                if(!beforeDispatch)gone.app.dispatch();
                gone.updater.close();gone.resume();
                check(gone.app.dialogs.isEmpty()&&gone.app.launches.isEmpty(),"destroyed activity");
                Scenario other=new Scenario();
                other.updater.pause();other.complete(success);
                if(!beforeDispatch)other.app.dispatch();
                other.session="other";other.resume();
                check(other.app.dialogs.isEmpty()&&other.app.launches.isEmpty(),"old account");
            }
        }
        Scenario cancelled=new Scenario();
        cancelled.complete(true);cancelled.updater.cancel();cancelled.app.dispatch();
        check(cancelled.app.dialogs.isEmpty(),"paused download still prompted");
        Scenario stale=new Scenario();
        stale.complete(true);stale.app.dispatch();
        AlertDialog prompt=stale.updater.notice;
        stale.session="";stale.updater.sessionChanged();prompt.tap();
        check(prompt.dismissed&&stale.app.launches.isEmpty(),"old install action");
        for(String change:List.of("same","logout","newRelease","destroy","denied")){
            Scenario s=new Scenario();
            s.openPermission();
            s.app.allowed=!change.equals("denied");
            if(change.equals("logout"))s.session="";
            if(change.equals("newRelease"))s.config.version="0.7.83";
            if(change.equals("destroy"))s.updater.close();
            s.resume();s.resume();
            check(s.app.launches.equals(change.equals("same")?List.of("settings","installer"):List.of("settings")),change);
            if(change.equals("denied"))check(Collections.frequency(s.app.dialogs,"尚未允许安装更新")==1,"permission retry");
        }
        System.out.println("PASS: paused success/error, stale session/release, destruction, cancellation and one-shot permission return");
    }
}
'''
with tempfile.TemporaryDirectory(prefix="ykt-update-ui-") as temp:
    folder = Path(temp)
    (folder / "fixture").touch()
    java = folder / "TerminalAppUpdater.java"
    java.write_text(harness.replace("__PRODUCTION__", production), encoding="utf-8")
    subprocess.run(["java", "-Dfile.encoding=UTF-8", str(java)], cwd=temp, check=True, timeout=30)
