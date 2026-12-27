"""Execute the production back handler with page/session doubles (no Android runtime)."""
from pathlib import Path
import subprocess, tempfile
root=Path(__file__).resolve().parents[1]
s=(root/'overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalEntryActivity.java').read_text()
method=s[s.index('    @Override public void onBackPressed()'):s.index('    @Override protected void onRestart()')]
source='''class BackBase {public void onBackPressed(){throw new AssertionError("unexpected app exit");}}
public class DiagnosticBackTest extends BackBase {
 boolean diagnosticsPage=true,scanPage,resultPage,syncPage,maintenancePage,activationPage;
 boolean pageOpenedWithSession=true,accountPage;
 void moveTaskToBack(boolean ignored){destination="background";}
 Runnable diagnosticsReturn,pageBack;String destination="";Runtime runtime=new Runtime();
 static class Runtime {boolean session;boolean hasSession(){return session;}}
 void showLogin(){destination="login";}void showAccount(){destination="home";}void showMaintenance(){destination="maintenance";}
 __METHOD__
 public static void main(String[] args){
  DiagnosticBackTest t=new DiagnosticBackTest();
  t.diagnosticsReturn=()->{throw new AssertionError("expired session restored");};
  t.onBackPressed();if(!t.destination.equals("login"))throw new AssertionError();
  t.runtime.session=true;
  for(String target:new String[]{"home","sync","maintenance","activation"}){
   t.diagnosticsReturn=()->t.destination=target;t.onBackPressed();if(!t.destination.equals(target))throw new AssertionError(target);
  }
  t.diagnosticsReturn=null;t.onBackPressed();if(!t.destination.equals("home"))throw new AssertionError();
  t.diagnosticsPage=false;t.activationPage=true;t.onBackPressed();if(!t.destination.equals("home"))throw new AssertionError();
  t.runtime.session=false;t.onBackPressed();if(!t.destination.equals("login"))throw new AssertionError();
  t.activationPage=false;t.pageBack=()->t.destination="source";
  t.runtime.session=true;t.onBackPressed();if(!t.destination.equals("source"))throw new AssertionError("subpage return");
  t.runtime.session=false;t.onBackPressed();if(!t.destination.equals("login"))throw new AssertionError("expired subpage return");
  t.pageOpenedWithSession=false;t.onBackPressed();if(!t.destination.equals("source"))throw new AssertionError("public diagnostic return");
  t.pageBack=null;t.accountPage=true;t.runtime.session=true;t.onBackPressed();if(!t.destination.equals("background"))throw new AssertionError("home should not open maintenance");
  System.out.println("PASS diagnostic and subpage back: source, fallback, and expired session");
 }
}'''.replace('__METHOD__',method)
with tempfile.TemporaryDirectory() as d:
 p=Path(d)/'DiagnosticBackTest.java';p.write_text(source)
 subprocess.run(['javac','-d',d,str(p)],check=True)
 subprocess.run(['java','-cp',d,'DiagnosticBackTest'],check=True)

# Exercise the same account-bound dialogs and release transition as the Activity.
diagnostics=s[s.index("    private void showDiagnostics(Runnable returnTo)"):s.index("    private void showMaintenance()")]
assert all(item not in diagnostics for item in ['"设备状态"','"查看同步进度"','"语音检查与试听"'])
assert all(item in diagnostics for item in ['"平台连接"','"诊断信息"','"展开诊断详情"','"复制信息"','"导出 TXT"'])
maintenance=s[s.index("    private void showMaintenance()"):s.index("    private void startScanning()")]
assert '"核验记录"' not in maintenance and '"景区入园统计"' in maintenance and '"语音播报设置"' in maintenance
assert 'else if(index==1)showLocalRecords()' in s and 'menu(summary,"查看全部核验记录",this::showLocalRecords)' in s
owner=s[s.index('    private android.app.Dialog sessionDialog;'):s.index('    private LinearLayout page(String title)')]
assert 'if(returnAfterRelease())return;' in s[s.index('    @Override public void status('):s.index('    private void updateScanReadiness(')]
resume=s[s.index('    @Override protected void onResume()'):s.index('    @Override protected void onPause()')]
assert resume.index('returnAfterRelease();') < resume.index('if(resumeRecordQuery')
assert resume.index('foreground=true;') < resume.index('TerminalSyncService.ensureStarted(this,runtime,true);')
assert 'dismissSessionDialog();' in s[s.index('    private LinearLayout page(String title,boolean'):s.index('    private void addSupport(')]
assert 'owner==pageVersion&&runtime.hasSession()' in s
assert 'showSessionDialog(' not in s[s.index('    private boolean beginUpdateCheck()'):s.index('    private TerminalCamera camera;')]
log=s[s.index('    private void showLogin()'):s.index('    private void showAccount()')]
assert 'if(destroyed||version!=pageVersion)return;' in log
for marker in ['private void showLocalRecords()', 'private void showStatistics()']:
    section=s[s.index(marker):s.index('\n    }',s.index(marker))]
    assert 'version!=pageVersion' in section and 'showSessionDialog(' in section
harness='''
class android {static class app {static class Dialog {
    boolean showing;
    java.util.function.Consumer<Dialog> onDismiss;
    void setOnDismissListener(java.util.function.Consumer<Dialog> fn){onDismiss=fn;}
    void show(){showing=true;}
    void dismiss(){showing=false;}
}}}
class ReleasedPageTest {
    final ReleasedPageTest runtime=this;
    boolean session,loginPage,baiduSettingsOpen,pageOpenedWithSession,destroyed;
    int pageVersion,updateCancellations;
    void cancelUpdateCheck(){updateCancellations++;}
    String pendingDiagnostic="old";
    boolean hasSession(){return session;}
    void showLogin(){pageVersion++;dismissSessionDialog();loginPage=true;pageOpenedWithSession=false;}
    android.app.Dialog operationsPrompt;
    __OWNER__
    public static void main(String[] args) {
        ReleasedPageTest page=new ReleasedPageTest();
        if(page.returnAfterRelease())throw new AssertionError("public diagnostics displaced");
        page.loginPage=true;
        if(page.returnAfterRelease())throw new AssertionError("manual login displaced");
        page.loginPage=false;page.session=true;page.pageOpenedWithSession=true;
        android.app.Dialog first=new android.app.Dialog(),second=new android.app.Dialog(),update=new android.app.Dialog();
        update.show();
        page.showSessionDialog(first);page.showSessionDialog(second);first.onDismiss.accept(first);
        if(first.showing||!second.showing||page.returnAfterRelease())throw new AssertionError("date picker ownership");
        page.backupRequestPage=page.pageVersion;page.session=false;page.baiduSettingsOpen=true;
        if(page.returnAfterRelease())throw new AssertionError("settings interrupted");
        page.baiduSettingsOpen=false;
        if(!page.returnAfterRelease()||!page.loginPage||page.backupRequestPage!=-1||
            !page.pendingDiagnostic.isEmpty()||second.showing||!update.showing)throw new AssertionError("old session data remained");
        if(page.returnAfterRelease()||page.pageVersion!=1||page.updateCancellations!=1)throw new AssertionError("repeated login replaced input or stale check retained");
        page.showSessionDialog(first);if(first.showing)throw new AssertionError("late details opened");
        System.out.println("PASS release from private subpage, stale callbacks, independent update dialog, manual login and settings");
    }
}
'''.replace('__OWNER__',owner)
with tempfile.TemporaryDirectory() as d:
    p=Path(d)/'ReleasedPageTest.java';p.write_text(harness, encoding='utf-8')
    subprocess.run(['javac','-encoding','UTF-8','-d',d,str(p)],check=True)
    subprocess.run(['java','-cp',d,'ReleasedPageTest'],check=True)
