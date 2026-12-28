"""Exercise real activation controls with in-memory widgets and a delayed maintenance call."""
from pathlib import Path
import subprocess
import tempfile

base = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
activity = (base / "TerminalEntryActivity.java").read_text(encoding="utf-8")


def part(start, end, *, after=0):
    first = activity.index(start, after)
    return activity[first:activity.index(end, first)]


# Include the actual click handlers, status rendering, and permission check. Leave
# widget construction to Android, as in the other client host regression tests.
popup = part("    private void showLicenseReplacement()", "    private void updateLicenseBackup()")
assert "FLAG_SECURE" in popup and "setSaveEnabled(false)" in popup
assert 'setPositiveButton("验证并更换",null)' in popup
assert "replacementDialog.dismiss()" in part("private LinearLayout page(String title,boolean", "private void addSupport(")
assert "replacementDialog.dismiss()" in activity[activity.index("protected void onDestroy()"):]
manual = part("private void showManualActivation()", "private boolean replacementAllowed()")
assert manual.index("license.canReplace()") < manual.index("license.start(")
methods = (
    part("    private String checkMaintenanceAccess(", "    private String operationsSession=")
    + part("    private boolean replacementAllowed()", "    private void showLicenseReplacement()")
    + part("    private void renderActivation(", "    private String authorizationStatus(")
    + "void bind(){\n"
    + part("licenseRecovery=action(", 'action(root,"设备诊断"')
    + "renderActivation(license.state());}\n"
    + popup[:popup.index("        LinearLayout form=")]
    + """Dialog dialog=replacementDialog=new Dialog();
        View code=dialog.code,password=dialog.password,reveal=dialog.reveal,global=dialog.global;
    """
    + popup[popup.index("        dialog.setOnDismissListener("):]
).replace("android.view.View", "View")


host = r"""
package com.lingluren.yikatong.terminal;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

class ReplaceUI {
    static void check(boolean ok,String name){if(!ok)throw new AssertionError(name);}
    static class View {
        static int VISIBLE=0,GONE=8;
        String text="",error="";
        boolean visible, checked, enabled=true;
        Consumer<View> click;
        void setOnClickListener(Consumer<View> v){click=v;}
        void tap(){click.accept(this);}
        void setVisibility(int v){visible=v==VISIBLE;}
        void setEnabled(boolean v){enabled=v;}
        boolean isEnabled(){return enabled;}
        void setChecked(boolean v){checked=v;}
        boolean isChecked(){return checked;}
        void setText(String s){text=s;}
        String getText(){return text;}
        void setError(String s){error=s;}
        void requestFocus(){}
    }
    static class Button extends View {}
    static class Dialog {
        final Button submit=new Button();
        final View code=new View(),password=new View(),global=new View(),reveal=new View();
        Consumer<Dialog> onShow,onClose;boolean shown;
        Button getButton(int i){return submit;}
        void setOnShowListener(Consumer<Dialog> c){onShow=c;}
        void setOnDismissListener(Consumer<Dialog> c){onClose=c;}
        void show(){shown=true;onShow.accept(this);}
        boolean isShowing(){return shown;}
        void dismiss(){shown=false;onClose.accept(this);}
    }
    static class Toast {
        static final int LENGTH_LONG=1;
        static Toast makeText(Object c,String v,int n){return new Toast();}
        void show(){}
    }
    static class Queue {
        Deque<Runnable> list=new ArrayDeque<>();
        void execute(Runnable r){list.add(r);}
        void post(Runnable r){execute(r);}
        void next(){list.remove().run();}
    }
    static class Runtime {
        boolean expired,exiting,lost;
        String session="original",origin="home";
        boolean loginExpired(){return expired;}
        boolean hasSession(){return !lost;}
        boolean exitingSession(){return exiting;}
        boolean accountRequiresExit(){return false;}
        String platformOrigin(){return origin;}
        String currentSessionId(){return session;}
    }
    static class License {
        TerminalActivationGate gate=new TerminalActivationGate();
        TerminalActivationGate.State state(){return gate.state();}
        boolean eligible=true,pending,replacing;
        String message="";
        boolean waitingForOnline(){return false;}
        boolean canReplace(){return eligible;}
        boolean canRetryBackup(){return pending && state().authorized();}
        boolean replacing(){return replacing;}
        boolean replacementPending(){return pending;}
        String replacementStatus(){return message;}
        String hardwareFingerprintSummary(){return "";}
        String persistenceWarning(){return "";}
        String recoveryMessage(){return "";}
        String authorizationSource(){return "";}
        boolean lookingUp(){return false;}
        int retries,starts,restores,checks;
        void retryBackup(){retries++;}
        void tryAutomatic(){checks++;}
        void findOriginal(){restores++;}
        boolean replace(String next,String proof){
            check(next.equals("ABCD-0000-ABCD-0000"),"wrong normalized license");
            check(PROOF.equals(proof),"wrong proof");
            starts++;replacing=true;return true;
        }
    }
    static class JSONObject {
        Map<String,String> values=new HashMap<>();
        JSONObject put(String k,String v){values.put(k,v);return this;}
        String get(String key){return values.get(key);}
        String optString(String key){return values.getOrDefault(key,"");}
        int size(){return values.size();}
        boolean optBoolean(String key){return "yes".equals(get(key));}
    }
    class PlatformClient {
        PlatformClient(String origin){check("home".equals(origin),"platform changed");}
        JSONObject request(String path,JSONObject body)throws Exception{
            check("/api/terminal/admin-settings/unlock".equals(path),"maintenance path");
            check(body.size()==(ordinary?2:3) && "device".equals(body.get("fingerprint")),"unlock scope");
            check("credential".equals(body.get(globalMode?"password":"code")),"maintenance credential only");
            JSONObject answer=new JSONObject().put("verified",allow?"yes":"no");
            if(ordinary)return answer;
            String expected=TerminalLicensePacket.checksum("ABCD-0000-ABCD-0000");
            check(expected.equals(body.get("replacementChecksum")),"replacement proof not bound to expected code");
            if(issued!=null)answer.put("replacementProof",issued);
            return answer;
        }
    }
    static final String PROOF="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    String issued=PROOF;
    String fingerprint(){return "device";}
    boolean allow=true,globalMode=false,ordinary=false;
    boolean activationPage=true,foreground=true,destroyed,baiduSettingsOpen;
    int pageVersion=1;
    AtomicBoolean busy=new AtomicBoolean();
    Runtime runtime=new Runtime();
    License license=new License();
    Queue adminWorker=new Queue(),main=new Queue();
    View root,status=new View(),hardwareFingerprintView;
    Button licenseRecovery,activationContinue,manualActivation,replaceActivation,activate;
    Button action(View ignored,String name,Runnable click,boolean primary){
        Button b=new Button();b.setOnClickListener(v->click.run());b.text=name;return b;
    }
    Dialog replacementDialog;
    boolean isFinishing(){return false;}
    void onBackPressed(){showAccount();}void showAccount(){}
    void showManualActivation(){throw new AssertionError("used initial activation");}
    void updateLicenseBackup(){}
    String hardwareFingerprintText(){return "";}

    __METHODS__

    ReplaceUI(int sdkCode){
        long id=license.gate.start();
        license.gate.fingerprint(id,true);
        license.gate.finish(id,sdkCode);
        bind();
    }
    Dialog open(){
        check(replaceActivation.visible && replaceActivation.enabled && !manualActivation.visible,"explicit replacement");
        replaceActivation.tap();
        Dialog d=replacementDialog;
        replaceActivation.tap();
        check(d!=null && d==replacementDialog,"one dialog");
        d.code.text="abcd0000abcd0000";d.password.text="credential";d.global.checked=globalMode;
        return d;
    }
    void runValid(){
        Dialog d=open();
        d.submit.tap();d.submit.tap();
        check(!d.submit.enabled && !d.code.enabled && adminWorker.list.size()==1,"duplicate submit");
        adminWorker.next();
        check(license.starts==0,"started before permission reply");
        main.next();
        check(license.starts==1 && !d.shown && d.code.text.isEmpty() && d.password.text.isEmpty(),"replace once and wipe inputs");
        check(!manualActivation.visible && !replaceActivation.visible && !licenseRecovery.visible && !activate.visible,"busy controls");
        if(!license.state().authorized()){
            long id=license.gate.start();license.gate.fingerprint(id,true);license.gate.finish(id,0);
        }
        license.replacing=false;license.pending=true;license.message="待备份";
        renderActivation(license.state());
        check(status.text.equals("待备份") && licenseRecovery.visible && licenseRecovery.text.equals("重试备份"),"pending status");
        check(!manualActivation.visible && !replaceActivation.visible && !activate.visible,"pending blocks second activation");
        licenseRecovery.tap();
        check(license.retries==1 && license.restores==0,"retry backup only");
    }
    static void stale(Consumer<ReplaceUI> change){
        ReplaceUI ui=new ReplaceUI(0);
        Dialog d=ui.open();d.submit.tap();ui.adminWorker.next();
        change.accept(ui);
        ui.main.next();
        check(ui.license.starts==0,"late maintenance reply started replacement");
    }
    public static void main(String[] args) {
        ReplaceUI settings=new ReplaceUI(0);settings.ordinary=true;
        check(settings.checkMaintenanceAccess("home",false,"credential")==null,"ordinary settings require no proof");
        settings.allow=false;
        check(settings.checkMaintenanceAccess("home",false,"credential")!=null,"ordinary settings deny failed unlock");
        for(String malformed:new String[]{null,"",PROOF.toUpperCase(Locale.ROOT),PROOF+"1",PROOF.substring(1)}){
            ReplaceUI blocked=new ReplaceUI(0);blocked.issued=malformed;
            Dialog form=blocked.open();form.submit.tap();blocked.adminWorker.next();blocked.main.next();
            check(blocked.license.starts==0 && form.submit.enabled && !form.password.error.isEmpty(),"bad proof");
        }
        new ReplaceUI(0).runValid();
        ReplaceUI expired=new ReplaceUI(11);expired.globalMode=true;expired.runValid();
        ReplaceUI first=new ReplaceUI(1005);first.license.eligible=false;first.renderActivation(first.license.state());
        check(first.manualActivation.visible && !first.replaceActivation.visible,"first use");
        ReplaceUI restart=new ReplaceUI(-2003);restart.license.pending=true;restart.renderActivation(restart.license.state());
        check(restart.activate.visible && !restart.licenseRecovery.visible && !restart.manualActivation.visible
              && !restart.replaceActivation.visible,"pending restart must allow only local verification");
        restart.activate.tap();
        check(restart.license.checks==1 && restart.license.restores==0,"recheck local file on restart");
        ReplaceUI ui=new ReplaceUI(0);Dialog d=ui.open();d.code.text="oops";d.submit.tap();
        check(ui.adminWorker.list.isEmpty() && !d.code.error.isEmpty(),"malformed code consumed maintenance code");
        d.code.text="abcd0000abcd0000";ui.allow=false;d.submit.tap();ui.adminWorker.next();ui.main.next();
        check(ui.license.starts==0 && d.shown && d.submit.enabled && !d.password.error.isEmpty(),"failed unlock must allow retry");
        check(d.password.text.isEmpty() && d.code.text.equals("abcd0000abcd0000"),"retry form");
        d.password.text="credential";ui.allow=true;d.submit.tap();ui.adminWorker.next();ui.main.next();
        check(ui.license.starts==1,"retry after failure");
        stale(t->t.replacementDialog.dismiss());
        stale(t->{t.replacementDialog.dismiss();t.open();});
        ReplaceUI old=new ReplaceUI(0);Dialog closed=old.open();closed.submit.tap();old.adminWorker.next();
        closed.dismiss();old.issued=null;Dialog fresh=old.open();fresh.submit.tap();old.adminWorker.next();
        old.main.next();old.main.next();
        check(old.license.starts==0 && fresh.shown && fresh.submit.enabled,"reused a prior dialog proof");
        stale(t->t.foreground=false);
        stale(t->t.destroyed=true);
        stale(t->t.pageVersion++);
        stale(t->t.runtime.lost=true);
        stale(t->t.runtime.exiting=true);
        stale(t->t.runtime.expired=true);
        stale(t->t.runtime.session="changed");
        stale(t->t.runtime.origin="changed");
        stale(t->t.license.pending=true);
        System.out.println("PASS replacement UI: maintenance proof, expiry, first use, retry, cancellation and stale callbacks");
    }
}
"""

with tempfile.TemporaryDirectory() as tmp:
    source = Path(tmp) / "ReplaceUI.java"
    source.write_text(host.replace("__METHODS__", methods), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp, str(base / "TerminalActivationGate.java"),
                    str(base / "TerminalLicensePacket.java"), str(source)], check=True)
    subprocess.run(["java", "-cp", tmp, "com.lingluren.yikatong.terminal.ReplaceUI"], check=True)
