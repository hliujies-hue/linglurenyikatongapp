"""Exercise the production recovery banner and one-time prompt with UI doubles."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
activity = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalEntryActivity.java"
source = activity.read_text(encoding="utf-8")
methods = source[source.index("    private void updateStaffNotice("):source.index("    private void showRecoveryReview(")]
assert 'recoveryNotice.setOnClickListener(v->showRecoveryReview())' in source
harness = r'''
import java.util.function.Consumer;
import com.lingluren.yikatong.terminal.TerminalDecisionText;
public class StaffRecoveryNoticeTest {
    static class android { static class view { static class View { static final int VISIBLE=0,GONE=8; } } }
    static class Notice {
        String text="";
        int visibility=8;
        Consumer<Notice> click;
        void setVisibility(int value){visibility=value;}
        void setText(String value){text=value;}
        void setOnClickListener(Consumer<Notice> handler){click=handler;}
    }
    static class Runtime {
        boolean expired,review,exiting;
        String required="",networkBlock="";
        String requiredUpdateVersion(){return required;}
        String recognitionNetworkBlock(){return networkBlock;}
        boolean exitingSession(){return exiting;}
        String id="original";
        boolean loginExpired(){return expired;}
        boolean hasReview(){return review;}
        boolean hasSession(){return !id.isEmpty();}
        String currentSessionId(){return id;}
        final JSONObject record=new JSONObject();
        JSONObject reviewOutcome(){return record;}
    }
    static class JSONObject {
        String result="";
        boolean unreadable;
        String optString(String field){return result;}
        boolean optBoolean(String field){return unreadable;}
    }
    enum ScanState {RUNNING,PAUSED}
    ScanState scanState=ScanState.PAUSED;
    final Notice staffNotice=new Notice(),recoveryNotice=new Notice();
    final Runtime runtime=new Runtime();
    boolean scanPage,resultPage,foreground,baiduSettingsOpen,setupLocked;
    int prompts,reviewOpens,updateOpens;
    void showAppUpdate(){updateOpens++;}
    String promptedSession="";
    boolean isFinishing(){return false;}
    void showReauthentication(){promptedSession=runtime.currentSessionId();prompts++;}
    void showRecoveryReview(){reviewOpens++;}
    __PRODUCTION__
    static void check(boolean condition){if(!condition)throw new AssertionError();}
    public static void main(String[] args){
        StaffRecoveryNoticeTest ui=new StaffRecoveryNoticeTest();
        ui.runtime.review=true;ui.updateStaffNotice();
        check(ui.recoveryNotice.visibility==0&&ui.staffNotice.visibility==8);
        check(ui.recoveryNotice.text.contains("结果还未确认"));
        ui.runtime.record.result="PASS";ui.updateStaffNotice();
        check(ui.recoveryNotice.text.contains("确认现场放行情况"));
        ui.scanPage=true;ui.scanState=ScanState.RUNNING;ui.updateStaffNotice();check(ui.recoveryNotice.visibility==8);
        ui.scanState=ScanState.PAUSED;
        ui.runtime.expired=true;ui.updateStaffNotice();ui.promptExpiredAccount();
        check(ui.staffNotice.text.contains("重新验证")&&ui.staffNotice.visibility==0&&ui.recoveryNotice.visibility==0&&ui.prompts==0);
        ui.foreground=true;ui.promptExpiredAccount();ui.promptExpiredAccount();
        check(ui.prompts==1&&ui.staffNotice.visibility==0);
        ui.staffNotice.click.accept(ui.staffNotice);check(ui.prompts==2);
        ui.runtime.expired=false;ui.promptExpiredAccount();
        ui.runtime.expired=true;ui.promptExpiredAccount();check(ui.prompts==3);
        ui.runtime.required="0.7.34";ui.updateStaffNotice();ui.promptExpiredAccount();
        check(ui.staffNotice.text.contains("0.7.34")&&ui.recoveryNotice.visibility==0&&ui.prompts==3);
        ui.staffNotice.click.accept(ui.staffNotice);check(ui.updateOpens==1);
        ui.scanPage=false;ui.resultPage=true;ui.updateStaffNotice();
        check(ui.staffNotice.visibility==0&&ui.recoveryNotice.visibility==8);
        ui.runtime.required="";ui.runtime.exiting=true;ui.updateStaffNotice();ui.promptExpiredAccount();
        check(ui.staffNotice.visibility==8&&ui.recoveryNotice.visibility==8&&ui.prompts==3);
        ui.resultPage=false;ui.scanPage=true;ui.updateStaffNotice();
        check(ui.staffNotice.visibility==8&&ui.recoveryNotice.visibility==0&&ui.prompts==3);
        ui.runtime.networkBlock="请使用 Android 6.0 或更高版本核验";
        ui.updateStaffNotice();
        check(ui.staffNotice.visibility==0&&ui.staffNotice.text.contains("Android 6.0")&&ui.staffNotice.click==null);
        System.out.println("PASS: persistent login prompt and independent review entry during login expiry and forced update");
    }
}
'''
with tempfile.TemporaryDirectory() as temp:
    java = Path(temp) / "StaffRecoveryNoticeTest.java"
    java.write_text(harness.replace("__PRODUCTION__", methods), encoding="utf-8")
    subprocess.run(["javac","-encoding","UTF-8","-d",temp,str(java),str(activity.with_name("TerminalDecisionText.java"))], check=True)
    subprocess.run(["java","-cp",temp,"StaffRecoveryNoticeTest"], check=True)
