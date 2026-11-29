"""Run the production result callback with the actual presentation gate."""
from pathlib import Path
import subprocess
import tempfile

base = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
activity = (base / "TerminalEntryActivity.java").read_text(encoding="utf-8")
runtime = (base / "TerminalRuntime.java").read_text(encoding="utf-8")
start = activity.index("    @Override public boolean result(")
end = activity.index("    @Override public void onBackPressed()", start)
callback = activity[start:end].replace("@Override ", "")
frame = runtime[runtime.index("    public void frame("):runtime.index("    private void recognitionTimedOut(")]
assert frame.index("hasReview()") < frame.index("frameQueued.compareAndSet")
assert frame.index("hasReview()", frame.index("engine.identify")) < frame.index("gate.decision")

java = r"""
import com.lingluren.yikatong.terminal.TerminalAttemptGate;
import com.lingluren.yikatong.terminal.TerminalResultType;
public class ContinuousScanTest {
    static class android {static class view {static class View {static final int INVISIBLE=4,VISIBLE=0;}}}
    static class TextView {
        String value="";
        int visibility=8;
        void setText(String text){value=text;}
        void setTextColor(int color){}
        void setVisibility(int mode){visibility=mode;}
    }
    boolean destroyed,scanPage=true,foreground=true;
    int announcements;
    final TextView resultView=new TextView(),scanOutcomeTitle=new TextView(),scanOutcomeDetail=new TextView(),resultReceipt=new TextView();
    void speakResult(String voice){announcements++;}
    void updateStaffNotice(){}
    String receiptText(){return "platform receipt";}
    __CALLBACK__
    static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    public static void main(String[] args){
        ContinuousScanTest screen=new ContinuousScanTest();
        TerminalAttemptGate gate=new TerminalAttemptGate();
        check(!gate.decision(42,"",0)&&gate.decision(42,"",200),"first visitor");
        check(screen.result("核验成功","通过",true,"pass"),"first result");
        check(screen.scanPage&&screen.scanOutcomeTitle.value.contains("核验通过"),"result did not stay on scanner");
        check(!gate.decision(42,"",250)&&!gate.decision(42,"",300),"stationary face submitted twice");
        check(!gate.decision(43,"",350)&&gate.decision(43,"",550),"next visitor did not rearm");
        check(screen.result("年票过期","",false,"expired")&&screen.scanOutcomeTitle.value.contains("年票已过期"),"next visitor result");
        gate.absent(2400); gate.absent(3900);
        check(!gate.decision(43,"",4000)&&gate.decision(43,"",4250),"same visitor failed to rearm after leaving");
        check(screen.result("已开始新一轮，请正对镜头保持稳定","",false,"denied")&&screen.scanOutcomeTitle.visibility==4,"manual retry left a stale result");
        check(screen.result("请先核对原结果","",false,"review")&&screen.resultView.value.contains("核验暂停"),"uncertain outcome looked ready");
        screen.foreground=false;
        check(!screen.result("late","通过",true,"pass")&&screen.announcements==1,"background result was presented");
        System.out.println("PASS: result stays on the scanner, next visitor, same visitor returns, duplicate and review gates");
    }
}
"""
with tempfile.TemporaryDirectory(prefix="ykt-continuous-scan-") as folder:
    test = Path(folder) / "ContinuousScanTest.java"
    test.write_text(java.replace("__CALLBACK__", callback), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", folder, str(test),
                    str(base / "TerminalAttemptGate.java"), str(base / "TerminalResultType.java")], check=True)
    subprocess.run(["java", "-cp", folder, "ContinuousScanTest"], check=True)
