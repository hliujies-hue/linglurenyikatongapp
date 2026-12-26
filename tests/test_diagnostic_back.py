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
