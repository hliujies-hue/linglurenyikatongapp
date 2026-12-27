"""Run the real TerminalSyncService on JDK 17 with an offline Android clock and service double."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
package = "com.lingluren.yikatong.terminal"
service = root / "overlays/app/src/main/java" / package.replace(".", "/") / "TerminalSyncService.java"

stubs = {
    "android.R": "public class R { public static class drawable { public static final int stat_notify_sync_noanim=1; }}",
    "android.os.IBinder": "public interface IBinder {}",
    "android.os.Build": "public class Build { public static class VERSION { public static int SDK_INT=35; }}",
    "android.os.SystemClock": """public class SystemClock {
        public static long now=1000; public static long elapsedRealtime(){return now;}
    }""",
    "android.os.PowerManager": """public class PowerManager {
        public static final int PARTIAL_WAKE_LOCK=1;
        public boolean interactive=true;
        public final WakeLock cpu=new WakeLock();
        public boolean isInteractive(){return interactive;}
        public WakeLock newWakeLock(int kind,String tag){assert kind==PARTIAL_WAKE_LOCK; return cpu;}
        public static class WakeLock {
            public int acquisitions,releases;
            public long until;
            boolean counted=true;
            public void setReferenceCounted(boolean value){counted=value;}
            public void acquire(long ms){
                assert !counted && ms==90000 : "only bounded, non-counted leases";
                until=SystemClock.now+ms; acquisitions++;
            }
            public boolean isHeld(){return SystemClock.now<until;}
            public void release(){assert isHeld() : "duplicate release"; until=0; releases++;}
        }
    }""",
    "android.util.Log": """public class Log {
        public static int i(String tag,String msg){return 0;}
        public static int w(String tag,String msg){return 0;}
    }""",
    "android.content.Context": """public class Context {
        public static final String POWER_SERVICE="power",NOTIFICATION_SERVICE="notifications";
    }""",
    "android.content.Intent": """public class Intent {
        public static final String ACTION_SCREEN_OFF="off",ACTION_SCREEN_ON="on",ACTION_MAIN="main",CATEGORY_LAUNCHER="launch";
        public static final int FLAG_ACTIVITY_NEW_TASK=1,FLAG_ACTIVITY_RESET_TASK_IF_NEEDED=2,FLAG_ACTIVITY_SINGLE_TOP=4;
        public Intent(Context c,Class<?> target){} public Intent(String action){}
        public Intent setAction(String action){return this;} public Intent addCategory(String category){return this;}
        public Intent addFlags(int flags){return this;}
    }""",
    "android.content.IntentFilter": """public class IntentFilter extends java.util.HashSet<String> {
        public IntentFilter(String action){add(action);} public void addAction(String action){add(action);}
    }""",
    "android.content.BroadcastReceiver": """public abstract class BroadcastReceiver {
        public abstract void onReceive(Context context,Intent intent);
    }""",
    "android.app.Activity": """import android.content.*;
    public class Activity extends Context {
        public int starts; public boolean denied;
        public boolean isFinishing(){return false;} public boolean isDestroyed(){return false;}
        public void startService(Intent i){assert android.os.Build.VERSION.SDK_INT<26; starts++;}
        public void startForegroundService(Intent i){
            assert android.os.Build.VERSION.SDK_INT>=26; starts++; if(denied)throw new SecurityException();
        }
    }""",
    "android.app.Service": """import android.content.*; import android.os.*;
    public abstract class Service extends Context {
        protected void dump(java.io.FileDescriptor fd,java.io.PrintWriter out,String[] args){}
        public static final int START_STICKY=1,START_NOT_STICKY=2;
        public final PowerManager mockPower=new PowerManager();
        public BroadcastReceiver receiver;
        public int starts,stops,removals;
        public Object getSystemService(String name){return POWER_SERVICE.equals(name)?mockPower:new NotificationManager();}
        public void startForeground(int id,Notification n){starts++;}
        public void stopForeground(boolean remove){assert remove; removals++;}
        public void stopSelf(){stops++;}
        public void registerReceiver(BroadcastReceiver r,IntentFilter f){
            assert receiver==null && f.contains(Intent.ACTION_SCREEN_OFF) && f.contains(Intent.ACTION_SCREEN_ON);
            receiver=r;
        }
        public void unregisterReceiver(BroadcastReceiver r){assert receiver==r; receiver=null;}
        public void screen(boolean on){
            mockPower.interactive=on;
            receiver.onReceive(this,new Intent(on?Intent.ACTION_SCREEN_ON:Intent.ACTION_SCREEN_OFF));
        }
        public abstract int onStartCommand(Intent intent,int flags,int id);
        public abstract IBinder onBind(Intent intent);
        public void onDestroy(){assert receiver==null;}
    }""",
    "android.app.NotificationManager": """public class NotificationManager {
        public static final int IMPORTANCE_LOW=2; public void createNotificationChannel(NotificationChannel c){}
    }""",
    "android.app.NotificationChannel": """public class NotificationChannel {
        public NotificationChannel(String id,String name,int importance){} public void setShowBadge(boolean b){}
    }""",
    "android.app.PendingIntent": """import android.content.*;
    public class PendingIntent {
        public static final int FLAG_IMMUTABLE=1;
        public static PendingIntent getActivity(Context c,int i,Intent intent,int flags){return new PendingIntent();}
    }""",
    "android.app.Notification": """public class Notification {
        public static final int PRIORITY_LOW=-1; public static final String CATEGORY_SERVICE="service";
        public static class Builder {
            public Builder(android.content.Context c,String... channel){}
            public Notification build(){return new Notification();}
            %s
        }
    }""" % "\n".join("public Builder %s(Object value){return this;}" % method for method in (
        "setSmallIcon", "setContentTitle", "setContentText", "setContentIntent", "setCategory",
        "setPriority", "setOnlyAlertOnce", "setShowWhen", "setOngoing")),
    package + ".ScreenOffSyncTest": """
import android.app.Activity;
import android.os.Build;
import android.os.SystemClock;
import static com.lingluren.yikatong.terminal.TerminalSyncService.*;

class TerminalEntryActivity extends Activity {}
class TerminalRuntime {
    static final TerminalRuntime instance=new TerminalRuntime();
    static TerminalRuntime get(android.content.Context c){return instance;}
    boolean session,read,connected=true;
    long pulse,ack;
    String blocked="";
    boolean hasSession(){return session;}
    boolean initialSessionRead(){return read;}
    boolean syncConnected(){return connected;}
    long syncHeartbeatAt(){return pulse;}
    long syncPeopleAckAt(){return ack;}
    String startupTiming(){return "Startup";}
    String appBlockedReason(){return blocked;}
}
public class ScreenOffSyncTest {
    static final TerminalRuntime rt=TerminalRuntime.instance;
    static final Activity app=new Activity();
    static void progress(long now,long pulse){
        SystemClock.now=now;
        rt.pulse=pulse;
        runtimeChanged();
    }
    static void restoreAndLease(){
        ensureStarted(app,rt,true);
        assert app.starts==0 : "no session";
        var s=new TerminalSyncService();
        s.mockPower.interactive=false;
        var cpu=s.mockPower.cpu;
        assert s.onStartCommand(null,0,1)==START_STICKY : "wait for persisted session";
        assert cpu.isHeld() && cpu.until==91000;
        rt.session=rt.read=true;
        progress(30999,30999);
        assert cpu.acquisitions==1 : "too early";
        progress(31000,30999);
        assert cpu.acquisitions==2 && cpu.until==121000;
        progress(61000,31000);
        progress(92000,61999);
        assert cpu.acquisitions==2 : "old or stale pulse";
        progress(121000,61999);
        assert !cpu.isHeld() && cpu.acquisitions==2 : "no progress cannot prolong lease";
        rt.ack=122000;
        progress(122000,61999);
        assert cpu.isHeld() && cpu.acquisitions==3;
        var text=new java.io.StringWriter();
        s.dump(null,new java.io.PrintWriter(text),null);
        assert text.toString().contains("heartbeatMs=61999 peopleAckMs=122000 leaseMs=122000 held=true");
        rt.session=false;
        runtimeChanged();
        assert !cpu.isHeld() && s.stops==1 && s.removals==1 : "logout";
        s.onDestroy();
        assert cpu.releases==1;
        var signedOut=new TerminalSyncService();
        assert signedOut.onStartCommand(null,0,2)==START_NOT_STICKY;
        assert signedOut.stops==1 && signedOut.mockPower.cpu.acquisitions==0;
        signedOut.onDestroy();
    }
    static void transitions(){
        rt.session=true;
        app.denied=true;
        ensureStarted(app,rt,true);
        for(int i=0;i<10;i++)ensureStarted(app,rt,false);
        assert app.starts==1 : "start denied, suppress status retries";
        app.denied=false;
        ensureStarted(app,rt,true);
        ensureStarted(app,rt,true);
        assert app.starts==2 : "one pending foreground request";
        var s=new TerminalSyncService();
        var cpu=s.mockPower.cpu;
        assert s.onStartCommand(null,0,2)==START_STICKY;
        s.onStartCommand(null,0,3);
        assert s.starts==1 && cpu.acquisitions==0;
        s.screen(false);
        assert cpu.isHeld() && cpu.acquisitions==1;
        rt.connected=false; runtimeChanged();
        assert !cpu.isHeld() && diagnostics().contains("网络");
        rt.connected=true; runtimeChanged();
        assert cpu.isHeld() && cpu.acquisitions==2;
        rt.blocked="blocked"; runtimeChanged();
        assert !cpu.isHeld();
        rt.blocked=""; runtimeChanged();
        assert cpu.isHeld();
        s.screen(true);
        assert !cpu.isHeld() && cpu.releases==3;
        s.screen(false);
        s.onTimeout(3,1);
        runtimeChanged();
        ensureStarted(app,rt,false);
        assert !cpu.isHeld() && app.starts==2 && s.removals==1 && s.stops==1;
        s.onDestroy();
        assert cpu.releases==4;
    }
    public static void main(String[] args){
        restoreAndLease();
        transitions();
        Build.VERSION.SDK_INT=25;
        ensureStarted(app,rt,true);
        assert app.starts==3;
        var s=new TerminalSyncService();
        s.onStartCommand(null,0,4);
        s.screen(false);
        s.onDestroy();
        runtimeChanged();
        assert !s.mockPower.cpu.isHeld() && s.mockPower.cpu.releases==1 && s.receiver==null;
        System.out.println("PASS screen-off restore, login/logout, progress, expiry, network, screen, timeout, destroy, denied start");
    }
}
""",
}

with tempfile.TemporaryDirectory(prefix="ykt-screen-off-") as tmp:
    files = [service]
    for qualified, body in stubs.items():
        namespace, name = qualified.rsplit(".", 1)
        path = Path(tmp) / (name + ".java")
        path.write_text("package " + namespace + ";\n" + body, encoding="utf-8")
        files.append(path)
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-d", tmp, *files], check=True, timeout=45)
    subprocess.run(["java", "-ea", "-cp", tmp, package + ".ScreenOffSyncTest"], check=True, timeout=15)
