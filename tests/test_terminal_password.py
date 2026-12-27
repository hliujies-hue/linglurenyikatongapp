"""Run the pre-login mutation with a fake transport, never a real staff password."""
from pathlib import Path
import subprocess
import tempfile

src = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
runtime = (src/"TerminalRuntime.java").read_text(encoding="utf8")
activity = (src/"TerminalEntryActivity.java").read_text(encoding="utf8")
change = runtime[runtime.index("    public synchronized void changePassword("):runtime.index("    private void failure(Throwable e)")]
assert "store." not in change and "client.token" not in change and "login(" not in change
assert "景区工作人员登录" not in activity and "检查设备连接" not in activity and "修改连接地址" not in activity
assert 'card.setOnClickListener(v->showDiagnostics())' in activity
form = activity[activity.index("    private void showLogin()"):activity.index("    private void showAccount()")]
assert 'action(form,"修改密码"' in form and 'page("修改密码",false)' in form
assert 'getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE)' in form
assert 'field.setSaveEnabled(false)' in form
assert "runtime.changePassword(" in form and "showLogin(name,true)" in form
assert "if(!submit.isEnabled()||version!=pageVersion)return;" in form
response = form[form.index("runtime.changePassword("):]
assert response.index("if(destroyed||version!=pageVersion)return;") < response.index("if(error!=null)") < response.index('current.field.setText("")')
assert "repeat.enable(true)" in response and "submit.setEnabled(true)" in response

json = """
package org.json;
public class JSONObject extends java.util.HashMap<String,Object> {
    public JSONObject put(String key,Object value){super.put(key,value);return this;}
    public Object opt(String key){return get(key);}
}
"""
test = """
package com.lingluren.yikatong.terminal;
import org.json.JSONObject;
class PlatformClient {
    static int requests, status;
    static Object result = true;
    static class ApiException extends Exception {
        final int status;
        ApiException(int code){super("Do not show fixture-secret");status=code;}
    }
    PlatformClient(String origin){if(!"https://test.invalid".equals(origin))throw new AssertionError();}
    JSONObject request(String route,JSONObject in) throws Exception {
        requests++;
        if(!route.equals("/api/terminal/password") || in.size()!=3 || !"staff".equals(in.opt("username"))
                || !"original".equals(in.opt("currentPassword")) || !"new-value".equals(in.opt("newPassword")))throw new AssertionError();
        if(status<0)throw new java.io.IOException("fixture-secret");
        if(status>0)throw new ApiException(status);
        return new JSONObject().put("changed",result);
    }
}
public class PasswordTest {
    interface Done { void done(String error); }
    Object session;
    String sessionRestoreBlock="";
    boolean restoringRecords,hasSession,signingIn,changingLicense;
    String platformOrigin(){return "https://test.invalid";}
    void complete(Done done,String error){done.done(error);}
    Runnable queued;
    java.util.concurrent.Executor actor=work->{if(queued!=null)throw new AssertionError();queued=work;};
    void run(){Runnable task=queued;queued=null;task.run();}
    String outcome;
    int done;
    void send(){changePassword(" staff ","original","new-value",err->{outcome=err;done++;});}
    static void check(boolean valid){if(!valid)throw new AssertionError();}
    static boolean valid(String name,String current,String next,String repeat){
        return TerminalPassword.validate(name,current,next,repeat)==null;
    }
    __METHOD__
    public static void main(String[] args) {
        check(!valid("  ","old","abcdef","abcdef"));
        check(!valid("staff","","abcdef","abcdef"));
        check(!valid("staff","original","original","original"));
        check(!valid("staff","old","12345","12345"));
        check(!valid("staff","old","ABCdef","different"));
        check(!valid("staff","old"," ".repeat(6)," ".repeat(6)));
        check(valid("staff","old","123456","123456"));
        check(valid("staff","old","旅".repeat(20),"旅".repeat(20)));
        check(!valid("staff","old","旅".repeat(21),"旅".repeat(21)));
        check(!valid("staff","old","🎫".repeat(19),"🎫".repeat(19)));
        PasswordTest t=new PasswordTest();
        t.sessionRestoreBlock="restoring";t.send();check(t.queued==null && t.outcome!=null);
        t.sessionRestoreBlock="";t.session=new Object();t.send();check(t.queued==null);
        t.session=null;t.hasSession=true;t.send();check(t.queued==null);
        t.hasSession=false;t.changingLicense=true;t.send();check(t.queued==null);
        t.changingLicense=false;t.restoringRecords=true;t.send();check(t.queued==null);
        t.restoringRecords=false;t.send();t.send();check(t.signingIn && PlatformClient.requests==0);
        t.run();check(!t.signingIn && t.outcome==null && PlatformClient.requests==1 && t.done==7);
        for(int code:new int[]{-1,400,401,403,404,429,500,503}){
            int before=PlatformClient.requests;
            PlatformClient.status=code;t.send();t.run();
            check(t.outcome!=null && !t.outcome.contains("fixture-secret") && !t.signingIn && PlatformClient.requests==before+1);
        }
        PlatformClient.status=0;
        for(Object bad:new Object[]{false,null, "true",1}){
            PlatformClient.result=bad;t.send();t.run();check(t.outcome!=null);
        }
        System.out.println("PASS password validation, no session changes, single submission, scoped errors, uncertain responses");
    }
}
"""
with tempfile.TemporaryDirectory() as work:
    folder = Path(work)
    (folder/"JSONObject.java").write_text(json,encoding="utf8")
    (folder/"PasswordTest.java").write_text(test.replace("__METHOD__",change),encoding="utf8")
    subprocess.run(["javac","-encoding","UTF-8","-d",folder,src/"TerminalPassword.java",
                    folder/"JSONObject.java",folder/"PasswordTest.java"],check=True)
    subprocess.run(["java","-cp",folder,"com.lingluren.yikatong.terminal.PasswordTest"],check=True)
