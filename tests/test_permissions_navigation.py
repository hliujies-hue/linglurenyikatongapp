"""Exercise the actual grant checks and return paths without opening any system permission screens."""
from pathlib import Path
import tempfile
import subprocess

base = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
activity = (base / "TerminalEntryActivity.java").read_text(encoding="utf8")
settings = (base / "TerminalPermissionSettings.java").read_text(encoding="utf8")


def part(src, start, end):
    left = src.index(start)
    return src[left:src.index(end, left)]


operations = part(activity, "private void showOperations()", "private void enterBaiduSettings()")
assert 'page("运维配置管理");pageBack=this::showMaintenance' in operations
assert "showActivation(this::showOperations)" in operations and "showBackup(this::showOperations)" in operations
assert 'page("卸载或清除数据前检查");pageBack=this::showOperations' in activity
assert 'page("记录备份与恢复");pageBack=parent' in activity
assert 'showBackup(this::showUninstallCheck)' in activity and 'showActivation(this::showUninstallCheck)' in activity
assert 'activationContinue=action(root,"返回上一级",this::onBackPressed' in activity
admin_return = part(activity, "if(request==201){", "private void resumeOperations()")
assert "showAccount()" not in admin_return and "runtime.endSettings()" in admin_return
assert "TerminalApplication.lock()" in admin_return and "resumeOperations()" in admin_return
assert "resumeOperations();" in part(activity, "void onResume()", "void onPause()")
panel = part(activity, "private void showPermissions()", "private boolean cameraAllowed()")
assert "自启动" not in panel and "AUTOSTART" not in panel and "打开应用信息" not in panel
assert all(("fields.put(Item."+name+",") in panel for name in ("CAMERA","NOTIFICATIONS","BATTERY","BACKGROUND","INSTALL"))
assert "openAppPermissions()" in activity and "this::openOperations" in activity
assert "requestCamera(false)" in panel and "showScan" not in panel and "requestCamera(true)" not in panel
assert 'menu(menus,"APP权限管理",this::showPermissions)' in activity
assert 'menu(menus,"运维配置管理",this::openOperations)' in activity
assert '语音' not in panel and 'showSpeechAccess' not in activity
assert 'menu(menus,"语音播报设置",this::showVoiceSettings)' in activity
assert 'TextToSpeech' not in settings + activity and 'TTS_SETTINGS' not in activity
assert 'stopSpeech();' in part(activity, "private LinearLayout page(String title,boolean navigation)", "setContentView(frame)")
assert '.setPackage("com.miui.securitycenter")' in settings and "ACTION_APP_NOTIFICATION_SETTINGS" in settings
assert "getNotificationChannel(TerminalSyncService.CHANNEL)" in settings
assert "engineSettings" not in settings
assert "android.permission.RECORD_AUDIO" not in settings + activity
assert "ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" not in settings

source = """
public class PermissionNavigationTest {
    PermissionNavigationTest runtime=this,app=this;
    static class Build {static String BRAND="Redmi",MANUFACTURER="Xiaomi"; static class VERSION {static int SDK_INT=34;}}
    static class android {static class Manifest {static class permission {static final String CAMERA="camera",POST_NOTIFICATIONS="notify";}}}
    static class PackageManager {static int PERMISSION_GRANTED=0;}
    static class Context {static int NOTIFICATION_SERVICE=0,ACTIVITY_SERVICE=1,POWER_SERVICE=2;}
    static class NotificationChannel {int importance=1;int getImportance(){return importance;}}
    static class TerminalSyncService {static String CHANNEL="sync";}
    static class NotificationManager {
        boolean enabled=true;
        static int IMPORTANCE_NONE=0;
        NotificationChannel channel=new NotificationChannel();
        boolean areNotificationsEnabled(){return enabled;}
        NotificationChannel getNotificationChannel(String s){return channel;}
    }
    static class ActivityManager {boolean restricted=true;boolean isBackgroundRestricted(){return restricted;}}
    static class PowerManager {boolean exempt;boolean isIgnoringBatteryOptimizations(String pkg){return exempt;}}
    final String name="pkg";int camera=-1,notifications=0;
    boolean install,failed,foreground,destroyed,expired,exit,active=true;
    String operationsSession="mine",session="mine";
    int pageVersion=6,returnFromSettingsPage=6;
    int visits;
    String dest="";
    NotificationManager nm=new NotificationManager();
    ActivityManager am=new ActivityManager();
    PowerManager pm=new PowerManager();
    Object getSystemService(int id){if(failed)throw new SecurityException();return id==0?nm:id==1?am:pm;}
    int checkSelfPermission(String key){return key.equals("camera")?camera:notifications;}
    boolean canRequestPackageInstalls(){return install;}
    PermissionNavigationTest getPackageManager(){return this;}
    boolean hasSession(){return active;} boolean exitingSession(){return exit;} boolean loginExpired(){return expired;}
    String currentSessionId(){return session;}
    void showOperations(){visits++;dest=operationsAllowed()?"operations":hasSession()?"maintenance":"login";}
    __ENUM__
    __READ__
    __ACCESS__
    __RESUME__
    void check(Item i,State s){if(read(i)!=s)throw new AssertionError(i+" "+s);}
    public static void main(String[] args){
        PermissionNavigationTest t=new PermissionNavigationTest();
        t.check(Item.AUTOSTART,State.REVIEW);t.check(Item.BATTERY,State.REVIEW);
        t.check(Item.CAMERA,State.DENIED);t.camera=0;t.check(Item.CAMERA,State.ALLOWED);
        t.check(Item.INSTALL,State.DENIED);t.install=true;t.check(Item.INSTALL,State.ALLOWED);
        t.check(Item.BACKGROUND,State.BLOCKED);t.am.restricted=false;t.check(Item.BACKGROUND,State.UNRESTRICTED);
        t.check(Item.NOTIFICATIONS,State.ENABLED);
        t.notifications=-1;t.check(Item.NOTIFICATIONS,State.DISABLED);t.notifications=0;
        t.nm.channel.importance=0;t.check(Item.NOTIFICATIONS,State.CHANNEL_OFF);
        t.nm.enabled=false;t.check(Item.NOTIFICATIONS,State.DISABLED);
        t.failed=true;t.check(Item.NOTIFICATIONS,State.REVIEW);t.failed=false;
        Build.BRAND=Build.MANUFACTURER="Android";
        t.check(Item.BATTERY,State.OPTIMIZED);t.pm.exempt=true;t.check(Item.BATTERY,State.EXEMPT);
        Build.VERSION.SDK_INT=21;t.check(Item.BACKGROUND,State.REVIEW);t.check(Item.NOTIFICATIONS,State.REVIEW);
        t.resumeOperations();if(t.visits!=0)throw new AssertionError("premature result");
        t.foreground=true;t.resumeOperations();t.resumeOperations();
        if(t.visits!=1||!"operations".equals(t.dest))throw new AssertionError("return once");
        t.returnFromSettingsPage=5;t.resumeOperations();if(t.visits!=1)throw new AssertionError("stale page");
        t.returnFromSettingsPage=6;t.session="other";t.resumeOperations();if(!"maintenance".equals(t.dest))throw new AssertionError("account");
        t.session="mine";t.expired=true;if(t.operationsAllowed())throw new AssertionError("expired");
        t.expired=false;t.exit=true;if(t.operationsAllowed())throw new AssertionError("exit");
        t.returnFromSettingsPage=6;t.active=false;t.resumeOperations();if(!"login".equals(t.dest))throw new AssertionError("logout");
        System.out.println("PASS permissions, notification channel, MIUI fallback, no voice permission and authenticated page return");
    }
}
"""
for key, src, start, end in [
        ("ENUM", settings, "enum Item", "private final Activity"),
        ("READ", settings, "static boolean isXiaomi()", "static Intent appDetails("),
        ("ACCESS", activity, "private boolean operationsAllowed()", "private void openOperations()"),
        ("RESUME", activity, "private void resumeOperations()", "private TextView status,")]:
    source = source.replace("__" + key + "__", part(src, start, end))
with tempfile.TemporaryDirectory() as d:
    p = Path(d) / "PermissionNavigationTest.java"
    p.write_text(source, encoding="utf8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", d, str(p)], check=True)
    subprocess.run(["java", "-cp", d, p.stem], check=True)
