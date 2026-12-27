"""Use the real checklist with mutable system grants and independent manual acknowledgements."""
from pathlib import Path
import subprocess
import tempfile

java = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
ui = (java / "TerminalEntryActivity.java").read_text(encoding="utf-8")
settings = (java / "TerminalPermissionSettings.java").read_text(encoding="utf-8")
home = ui[ui.index("private void showAccount()"):ui.index("String[] labels={\"算法授权\"")]
assert home.index("if(requireSetup())return;") < home.index('page("一卡通核验端")')
assert 'page("使用前设置",false)' in ui and "runtime.hasSession()&&navigation&&!setupLocked" in ui
assert 'page("语音引擎授权",!setupLocked)' in ui
setup = ui[ui.index("private void showSetup("):ui.index("private void openAppPermissions(")]
assert "moveTaskToBack(true)" in setup and "requestCamera(false)" in setup
assert "showScan(" not in setup and "camera.preview(" not in setup and "runtime.startCamera" not in setup
assert 'step==Step.VOICE' in setup and 'testEngine.equals(selectedEngine())' in setup
assert 'heardButton.getVisibility()!=android.view.View.VISIBLE' in setup
assert 'if(!setupOwner(step,owner))return;' in setup
assert 'if(!waitingForSetting)return;' in setup
assert 'if(setupStep==Step.CAMERA){main.post(this::resumeSetup);return;}' in ui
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
    Set<Item> saved=EnumSet.noneOf(Item.class);
    boolean speak=true,heard;
    public State state(Item item){
        if(item==Item.INSTALL)throw new AssertionError("install should never be required to sign in");
        return map.getOrDefault(item,State.REVIEW);
    }
    public boolean confirmed(Item item){return saved.contains(item);}
    public boolean testVoice(){return speak;}
    public boolean heard(){return heard;}
    void expect(Step expected){
        Step actual=TerminalSetup.next(this);
        if(actual!=expected)throw new AssertionError("expected "+expected+", got "+actual);
    }
    public static void main(String[] args){
        GuideTest t=new GuideTest();
        t.map.put(Item.CAMERA,State.DENIED);t.expect(Step.CAMERA);
        t.saved.add(Item.CAMERA);t.expect(Step.CAMERA);
        t.map.put(Item.CAMERA,State.ALLOWED);t.expect(Step.NOTIFICATIONS);
        t.map.put(Item.NOTIFICATIONS,State.DISABLED);t.saved.add(Item.NOTIFICATIONS);t.expect(Step.NOTIFICATIONS);
        t.map.put(Item.NOTIFICATIONS,State.CHANNEL_OFF);t.expect(Step.NOTIFICATIONS);
        t.map.put(Item.NOTIFICATIONS,State.ENABLED);t.expect(Step.BATTERY);t.expect(Step.BATTERY);
        t.saved.add(Item.BATTERY);t.expect(Step.AUTOSTART);
        t.saved.add(Item.AUTOSTART);t.map.put(Item.BACKGROUND,State.BLOCKED);t.expect(Step.BACKGROUND);
        t.map.put(Item.BACKGROUND,State.UNRESTRICTED);t.expect(Step.VOICE);
        t.heard=true;t.expect(null);
        t.map.put(Item.CAMERA,State.DENIED);t.expect(Step.CAMERA);
        t.map.put(Item.CAMERA,State.ALLOWED);t.map.put(Item.NOTIFICATIONS,State.DISABLED);t.expect(Step.NOTIFICATIONS);
        t.map.put(Item.NOTIFICATIONS,State.ENABLED);t.map.put(Item.BATTERY,State.OPTIMIZED);t.expect(Step.BATTERY);
        t.map.put(Item.BATTERY,State.EXEMPT);t.expect(null);
        t.heard=false;t.expect(Step.VOICE);t.speak=false;t.expect(null);
        System.out.println("PASS login setup, real and manual grants, revocation, voice confirmation and update separation");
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
