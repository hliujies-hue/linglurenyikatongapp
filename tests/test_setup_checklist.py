"""Use the real checklist with mutable system grants and maintenance-only settings."""
from pathlib import Path
import subprocess
import tempfile

java = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
ui = (java / "TerminalEntryActivity.java").read_text(encoding="utf-8")
settings = (java / "TerminalPermissionSettings.java").read_text(encoding="utf-8")
home = ui[ui.index("private void showAccount()"):ui.index("String[] labels={\"算法授权\"")]
assert home.index("if(requireSetup())return;") < home.index('page("一卡通核验端")')
assert 'page("使用前设置",false)' in ui and "runtime.hasSession()&&navigation&&!setupLocked" in ui
assert '听到了' not in ui and '语音引擎授权' not in ui and 'heardEngine' not in ui
setup = ui[ui.index("private void showSetup("):ui.index("private void openAppPermissions(")]
assert "moveTaskToBack(true)" in setup
assert "showScan(" not in setup and "camera.preview(" not in setup and "runtime.startCamera" not in setup
assert 'Step.VOICE' not in ui and '试听' not in setup and 'playVoice(' not in setup
assert 'if(!setupOwner(step,owner)||grantOwner>=0' in setup
assert "requestPermissions(new String[]{grantPermission(step)}" in setup
assert 'grantOwner=-1' in setup and 'grants.length>0' in setup and 'if(grantAttempted)grantHelp(step)' in setup
assert 'setupGrantResult(request,grants);return;' in ui
assert 'if(nextSetupStep()!=step){showAccount();return;}' in setup
assert 'Item.BATTERY' not in setup and 'Item.AUTOSTART' not in setup and 'checked_' not in setup
assert 'Step.AUTOSTART' not in ui and '已设为无限制' not in ui and '已开启自启动' not in ui
assert 'step.item' in setup and 'helperButton=action(box,"管理员处理"' in setup
assert 'Manifest.permission.POST_NOTIFICATIONS' in setup
assert 'targetSdkVersion 33' in (Path(__file__).resolve().parents[1] / "overlays/app/build.gradle").read_text()
resume = ui[ui.index("protected void onResume()"):ui.index("protected void onPause()")]
assert resume.index("TerminalSyncService.ensureStarted") < resume.index("resumeSetup();") < resume.index("camera.preview()")
assert not any(v in setup for v in ["runtime.logout", "runtime.signOut", "endSettings", "stopService", "clearData"])
assert '"语音播报设置".equals(title)' in ui

prefix = "package com.lingluren.yikatong.terminal;\n"
enums = settings[settings.index("enum Item"):settings.index("private final Activity")]
source = prefix + """
import com.lingluren.yikatong.terminal.TerminalPermissionSettings.*;
import com.lingluren.yikatong.terminal.TerminalSetup.Step;
import java.util.*;
public class GuideTest implements TerminalSetup.Checks {
    Map<Item,State> map=new EnumMap<>(Item.class);
    public State state(Item item){
        if(item!=Item.CAMERA&&item!=Item.NOTIFICATIONS)throw new AssertionError("maintenance item blocks login");
        return map.getOrDefault(item,State.REVIEW);
    }
    void expect(Step expected){
        Step actual=TerminalSetup.next(this);
        if(actual!=expected)throw new AssertionError("expected "+expected+", got "+actual);
    }
    public static void main(String[] args){
        GuideTest t=new GuideTest();
        t.map.put(Item.CAMERA,State.DENIED);t.expect(Step.CAMERA);
        t.map.put(Item.CAMERA,State.ALLOWED);t.expect(null);
        t.map.put(Item.NOTIFICATIONS,State.DISABLED);t.expect(Step.NOTIFICATIONS);
        t.map.put(Item.NOTIFICATIONS,State.CHANNEL_OFF);t.expect(Step.NOTIFICATIONS);
        t.map.put(Item.NOTIFICATIONS,State.ENABLED);t.expect(null);
        t.map.put(Item.CAMERA,State.DENIED);t.expect(Step.CAMERA);
        t.map.put(Item.CAMERA,State.ALLOWED);t.map.put(Item.NOTIFICATIONS,State.DISABLED);t.expect(Step.NOTIFICATIONS);
        t.map.put(Item.NOTIFICATIONS,State.ENABLED);t.map.put(Item.BATTERY,State.OPTIMIZED);
        t.map.put(Item.AUTOSTART,State.DISABLED);t.map.put(Item.BACKGROUND,State.BLOCKED);t.expect(null);
        for(int sdk=21;sdk<=36;sdk++)for(Step step:Step.values()){
            boolean supported=step==Step.CAMERA?sdk>=23:step==Step.NOTIFICATIONS&&sdk>=33;
            if(TerminalSetup.canPrompt(step,sdk,false,false,false)!=supported||
               TerminalSetup.canPrompt(step,sdk,false,true,true)!=supported||
               TerminalSetup.canPrompt(step,sdk,false,true,false)||
               TerminalSetup.canPrompt(step,sdk,true,false,false))throw new AssertionError(step+" "+sdk);
        }
        if(!Arrays.equals(Step.values(),new Step[]{Step.CAMERA,Step.NOTIFICATIONS}))throw new AssertionError("Unexpected login gate");
        System.out.println("PASS login setup, system dialogs, maintenance separation, revocation, no voice or update gate");
    }
}
"""
with tempfile.TemporaryDirectory() as d:
    for f, value in {"TerminalPermissionSettings.java":prefix+"final class TerminalPermissionSettings{"+enums+"}",
                     "GuideTest.java":source}.items():
        (Path(d) / f).write_text(value, encoding="utf8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", d, str(java / "TerminalSetup.java"),
                    str(Path(d) / "TerminalPermissionSettings.java"), str(Path(d) / "GuideTest.java")], check=True)
    subprocess.run(["java", "-cp", d, "com.lingluren.yikatong.terminal.GuideTest"], check=True)
