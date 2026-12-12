"""Exercise production query identity, stale response guards and summary validation."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
runtime = (source / "TerminalRuntime.java").read_text(encoding="utf-8")
scope = runtime[runtime.index("    String recordScope()"):runtime.index("    public void records(")]
harness = r"""
package com.lingluren.yikatong.terminal;

import java.util.*;

public class RecordPagesTest {
    static final String KEY=String.join("",Collections.nCopies(64,"a"));
    static final class JSONObject extends HashMap<String,String> {
        String optString(String name){return getOrDefault(name,"");}
        long optLong(String name){return Long.parseLong(getOrDefault(name,"0"));}
    }
    JSONObject session=new JSONObject(),uiProfile=new JSONObject();
    String day="2026-12-12";
    String platformDay(){return day;}
    boolean loginExpired;
    long eventRevision,networkEpoch;
    __SCOPE__
    TerminalRecordPages pages=new TerminalRecordPages();
    String[] filters={day,day,"PASS","CONFIRMED","query"};
    static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    TerminalRecordPages.Request begin(int page){
        return pages.begin(recordScope(),filters,7,page,100);
    }
    void test(){
        session.put("origin","https://example.test");
        session.put("sessionId","session-a");
        session.put("generation","1");
        uiProfile.put("scenicId","7");
        String scope=recordScope();
        TerminalRecordPages.Request first=begin(1);
        check(first.key.isEmpty()&&pages.accept(first,scope,1,200003,KEY,false,true,100),"first full response");
        for(int page:new int[]{2,5001,10001,10002,2,1}){
            TerminalRecordPages.Request request=begin(page);
            check(KEY.equals(request.key)&&pages.accept(request,scope,page,200003,KEY,true,false,200),"page "+page);
        }
        TerminalRecordPages.Request slow=begin(2),latest=begin(3);
        check(!pages.current(slow)&&!pages.accept(slow,scope,2,19,"",false,true,150),"late success or error still current");
        check(pages.current(latest)&&pages.accept(latest,scope,3,200003,KEY,true,false,200),"latest response lost");
        check(!pages.accept(latest,scope,2,200003,KEY,true,false,200),"wrong page accepted");
        check(!pages.accept(latest,scope,3,200004,KEY,true,false,200),"inconsistent count accepted");
        check(!pages.accept(latest,scope,3,200003,"bad",true,false,200),"incorrect validator accepted");
        check(!pages.accept(latest,scope,3,200003,KEY,false,false,200),"missing summary accepted");
        for(int i=0;i<filters.length;i++){
            String old=filters[i];filters[i]="changed";
            check(begin(1).key.isEmpty(),"reused changed filter "+i);
            filters[i]=old;
        }
        check(pages.begin(scope,filters,8,1,100).key.isEmpty(),"different scenic reused summary");
        TerminalRecordPages.Request nearExpiry=pages.begin(scope,filters,7,2,60099);
        check(KEY.equals(nearExpiry.key)&&!pages.accept(nearExpiry,scope,2,200003,KEY,true,false,60100),
            "late compact response revived expired summary");
        check(pages.begin(scope,filters,7,2,60100).key.isEmpty(),"expired summary reused");
        TerminalRecordPages expiry=new TerminalRecordPages();
        TerminalRecordPages.Request full=expiry.begin(scope,filters,7,1,100);
        check(expiry.accept(full,scope,1,200003,KEY,false,true,100),"initial summary missing");
        String[] requested=filters.clone();
        TerminalRecordPages.Request crossing=expiry.begin(scope,requested,7,5001,60099);
        requested[4]="unsubmitted draft";
        check(expiry.refreshExpired(crossing,scope,5001,200003,KEY,60099)==null,"premature duplicate request");
        check(expiry.refreshExpired(crossing,"other-session",5001,200003,KEY,60100)==null,"scope changed");
        check(expiry.refreshExpired(crossing,scope,5002,200003,KEY,60100)==null,"page changed");
        check(expiry.refreshExpired(crossing,scope,5001,200004,KEY,60100)==null,"count changed");
        check(expiry.refreshExpired(crossing,scope,5001,200003,"foreign",60100)==null,"key changed");
        TerminalRecordPages.Request reread=expiry.refreshExpired(crossing,scope,5001,200003,KEY,60100);
        check(reread!=null&&reread.key.isEmpty()&&reread.page==5001&&reread.scenic==7
            &&Arrays.equals(reread.filters,filters)&&expiry.current(reread),"full reread lost the original request");
        check(!expiry.current(crossing)&&expiry.refreshExpired(crossing,scope,5001,200003,KEY,60101)==null,
            "old callback retried twice");
        check(expiry.refreshExpired(reread,scope,5001,200003,"",60101)==null
            &&!expiry.accept(reread,scope,5001,200003,"",true,false,60101),"malformed compact response retried");
        check(expiry.accept(reread,scope,5001,200004,KEY,false,true,60102),"fresh page and updated count rejected");
        check(KEY.equals(expiry.begin(scope,filters,7,5002,60103).key),"full response did not refresh expiry");
        for(String field:new String[]{"origin","sessionId","generation"}){
            String old=session.put(field,"2");
            check(begin(2).key.isEmpty(),"different "+field+" reused summary");
            session.put(field,old);
        }
        uiProfile.put("scenicId","8");check(begin(2).key.isEmpty(),"new authorization reused summary");
        uiProfile.put("scenicId","7");
        day="2026-12-13";check(begin(2).key.isEmpty(),"different platform day reused summary");day=filters[0];
        TerminalRecordPages.Request inFlight=begin(2);
        networkEpoch++;
        check(!pages.accept(inFlight,recordScope(),2,200003,KEY,true,false,200),"old connection result accepted");
        check(begin(2).key.isEmpty(),"network changed");networkEpoch--;
        TerminalRecordPages.Request pending=begin(2);
        eventRevision++;
        check(!pages.accept(pending,recordScope(),2,200003,KEY,true,false,200)&&begin(2).key.isEmpty(),"receipt changed");
        eventRevision--;
        loginExpired=true;check(begin(2).key.isEmpty(),"expired login");loginExpired=false;
        pages.clear();
        TerminalRecordPages.Request refresh=begin(1);
        check(!pages.current(pending),"manual query did not cancel superseded callbacks");
        check(refresh.key.isEmpty()&&pages.accept(refresh,scope,1,10,"",false,true,200),"manual refresh or old server");
        check(begin(2).key.isEmpty(),"legacy server unexpectedly got validator");
        System.out.println("PASS record pages: same filter, stale results, receipts, auth, late responses, expiry, old server");
    }
    public static void main(String[] args){new RecordPagesTest().test();}
}
""".replace("__SCOPE__",scope)
with tempfile.TemporaryDirectory(prefix="ykt-record-pages-") as temp:
    test = Path(temp) / "RecordPagesTest.java"
    test.write_text(harness, encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", temp, test, source/"TerminalRecordPages.java"], check=True)
    subprocess.run(["java", "-cp", temp, "com.lingluren.yikatong.terminal.RecordPagesTest"], check=True, timeout=20)
