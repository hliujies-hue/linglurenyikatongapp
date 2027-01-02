"""Drive the real homepage refresh callbacks with a deterministic clock and late replies."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
activity = (source / "TerminalEntryActivity.java").read_text(encoding="utf-8")
refresh = activity[activity.index("        refreshHomeStatistics=new Runnable(){"):
                   activity.index("    private void setScanState(")]
runtime = (source / "TerminalRuntime.java").read_text(encoding="utf-8")
scope = runtime[runtime.index("    String recordScope()"):runtime.index("    public void records(")]

view = (source / "TerminalAdmissionView.java").read_text(encoding="utf-8")
bind = view[view.index("    static boolean valid("):view.index("    private static TextView text(")]
assert activity.count('TerminalAdmissionView.addTotals(')==3
assert activity.count('TerminalAdmissionView.bind(')==3
assert 'PEOPLE="入园人数（去重）", VISITS="入园人次（不去重）"' in view
assert 'summaryHeader(metrics,"当前账号入园概况"' in activity and 'scope.setText(date);' in activity
assert 'summaryHeader(summary,"数据统计","仅限当前账号数据")' in activity
harness = r"""
import java.util.*;

public class HomeReceiptsTest {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    static class SystemClock {static long now;static long elapsedRealtime(){return now;}}
    static class JSONObject extends HashMap<String,Object> {
        JSONObject with(String k,Object v){put(k,v);return this;}
        boolean has(String k){return containsKey(k);}
        boolean optBoolean(String k){return Boolean.TRUE.equals(get(k));}
        String optString(String k){return optString(k,"");}
        String optString(String k,String fallback){return (String)getOrDefault(k,fallback);}
        long optLong(String k,long fallback){return ((Number)getOrDefault(k,fallback)).longValue();}
        int optInt(String k){return (int)optLong(k);}
        long optLong(String k){return ((Number)getOrDefault(k,0)).longValue();}
        JSONObject optJSONObject(String k){return (JSONObject)get(k);}
        JSONArray optJSONArray(String k){return (JSONArray)get(k);}
    }
    static class JSONArray extends ArrayList<JSONObject> {
        int length(){return size();}
        JSONObject optJSONObject(int i){return get(i);}
    }
    interface Stats {void done(JSONObject data,String error);}
    static class Runtime {
        JSONObject session=new JSONObject().with("origin","site").with("sessionId","first").with("generation",1);
        JSONObject uiProfile=new JSONObject().with("scenicId",7);
        String day="2026-12-12";String platformDay(){return day;}
        long eventRevision,networkEpoch;
        boolean loginExpired;
        __SCOPE__
        Stats summary,list;
        int recentCalls;
        void today(Stats done){check(summary==null,"parallel summary reads");summary=done;}
        void recentRecords(Stats done){check(list==null,"parallel recent reads");recentCalls++;list=done;}
        void totals(int count){
            Stats reply=summary;summary=null;
            reply.done(new JSONObject().with("counts",new JSONObject().with("total",count+9).with("passedPeople",5).with("settlement",2).with("passed",4).with("denied",2).with("notEffective",3)),null);
        }
        void rows(boolean... confirmed){
            JSONArray items=new JSONArray();
            for(boolean flag:confirmed)items.add(new JSONObject().with("confirmed",flag));
            Stats reply=list;list=null;reply.done(new JSONObject().with("items",items),null);
        }
        void fail(){Stats reply=list;list=null;reply.done(null,"network error");}
    }
    static class Main {
        Runnable scheduled;int delayMs;
        void removeCallbacks(Runnable r){if(r==scheduled)scheduled=null;}
        void postDelayed(Runnable r,int delay){
            check(scheduled==null&&(delay==16000||delay==250),"unexpected extra polling or cadence");delayMs=delay;
            scheduled=r;
        }
        void poll(){SystemClock.now+=delayMs;Runnable r=scheduled;scheduled=null;r.run();}
    }
    static class TextView {String value="";void setText(String text){value=text;}}
    static class Recent extends ArrayList<String> {
        void removeAllViews(){clear();}
        void addView(String value){add(value);}
    }
    static final int ALERT=1,MUTED=0;
    static String text(String message,int size,int color){return message;}
    static void recordRow(Recent recent,JSONObject item){recent.add(item.optBoolean("confirmed")?"yes":"waiting");}
    final Main main=new Main();
    final Runtime runtime=new Runtime();
    final Recent recent=new Recent();
    static class TerminalAdmissionView {__BIND__}
    final TextView[] values={new TextView(),new TextView()};
    final TextView scope=new TextView();
    boolean destroyed,foreground=true;
    int pageVersion;
    Runnable refreshHomeStatistics;
    void show(){
        final int version=pageVersion;
        __REFRESH__
    void cycle(){main.poll();runtime.totals(1);}
    void run(){
        show();
        for(int i=0;i<30;i++)refreshHomeStatistics.run();
        runtime.totals(1);
        check("2 人".equals(values[0].value)&&"4 人次".equals(values[1].value),"wrong totals, labels or units");
        runtime.rows(false);
        check(recent.equals(Arrays.asList("waiting")),"pending row missing");
        for(int i=0;i<30;i++){refreshHomeStatistics.run();runtime.totals(1);}
        check(runtime.recentCalls==1,"rapid resume bypassed pending throttle");
        runtime.eventRevision++; // original ACK persisted, no change to totals
        refreshHomeStatistics.run();runtime.totals(1);
        check(runtime.recentCalls==2,"same totals hid the changed receipt");
        runtime.rows(true);
        check(recent.equals(Arrays.asList("yes")),"ACK did not update row");
        for(int i=0;i<7;i++)cycle();
        check(runtime.recentCalls==2,"confirmed list reread before 120 seconds");
        cycle();runtime.rows(true,false,true,true);
        check(recent.size()==3,"old platform page not limited to three");
        cycle();runtime.rows(true,true,true);
        check(runtime.recentCalls==4&&!recent.contains("waiting"),"remote confirmation missed next normal poll");
        cycle();check(runtime.recentCalls==4,"confirmed list did not return to slow refresh");
        refreshHomeStatistics.run();runtime.totals(2);
        check(runtime.recentCalls==5,"changed count suppressed");
        runtime.eventRevision++;
        runtime.rows(false);
        check(!recent.contains("waiting"),"old receipt replaced the current list");
        cycle();runtime.rows(true);
        for(Runnable change:Arrays.<Runnable>asList(()->runtime.networkEpoch++,()->runtime.session.put("sessionId","next"),
                ()->runtime.session.put("generation",2),()->runtime.session.put("origin","other"),
                ()->runtime.uiProfile.put("scenicId",8),()->runtime.day="2026-12-13")){
            refreshHomeStatistics.run();runtime.totals(2);
            change.run();runtime.fail();
            check(recent.equals(Arrays.asList("yes")),"old error replaced the list");
            cycle();runtime.rows(true);
        }
        refreshHomeStatistics.run();
        runtime.networkEpoch++;runtime.totals(99);
        check(main.delayMs==250,"scope change must not wait a full poll interval");
        check(!values[0].value.equals("99 人")&&runtime.list==null,"stale summary triggered another read");
        cycle();runtime.fail();
        check(recent.get(0).contains("自动重试"),"weak network shown as empty");
        cycle();runtime.rows(true);
        refreshHomeStatistics.run();runtime.totals(2);
        refreshHomeStatistics.run();runtime.totals(3);
        runtime.rows(false);
        check(!recent.contains("waiting"),"superseded list replaced newer counts");
        main.poll();runtime.totals(3);runtime.rows(true);
        runtime.loginExpired=true;refreshHomeStatistics.run();
        check(runtime.summary==null&&runtime.list==null&&!recent.contains("yes"),"expired account exposed old rows");
        runtime.loginExpired=false;cycle();foreground=false;runtime.rows(false);
        check(!recent.contains("waiting"),"hidden page accepted records");
        main.poll();check(runtime.summary==null&&main.scheduled==null,"hidden page kept polling");
        foreground=true;refreshHomeStatistics.run();runtime.totals(1);
        pageVersion++;runtime.rows(false);
        check(!recent.contains("waiting"),"old page callback applied after navigation");
    }
    public static void main(String[] args){
        HomeReceiptsTest test=new HomeReceiptsTest();
        test.run();
        TextView[] fields=test.values;
        TerminalAdmissionView.bind(fields,new JSONObject().with("total",8).with("passedPeople",3).with("passed",7));
        check("—".equals(fields[0].value)&&"—".equals(fields[1].value),"old counts presented as admissions");
        JSONObject day=new JSONObject().with("settlement",0).with("passed",0).with("date","2027-01-01");
        TerminalAdmissionView.bind(fields,day);
        check("0 人".equals(fields[0].value)&&"0 人次".equals(fields[1].value),"missing zero");
        JSONArray rows=new JSONArray();
        rows.add(new JSONObject().with("settlement",4).with("passed",7).with("date","2027-01-02"));
        rows.add(day);
        JSONObject page=new JSONObject().with("page",1).with("pageSize",20).with("total",2).with("startDate","2027-01-01").with("endDate","2027-01-02");
        check(TerminalAdmissionView.validPage(page,"2027-01-01","2027-01-02",rows),"valid days rejected");
        day.put("date","2027-01-02");
        check(!TerminalAdmissionView.validPage(page,"2027-01-01","2027-01-02",rows),"duplicate date accepted");
        day.put("date","2027-01-01");
        day.put("settlement",9);
        check(!TerminalAdmissionView.validPage(page,"2027-01-01","2027-01-02",rows),"invalid success count accepted");
        check(!TerminalAdmissionView.validPage(page,"2026-12-31","2027-01-02",rows),"wrong range accepted");
        System.out.println("PASS home receipts: ACK, same totals, 3 rows, pending poll, throttle, switch, stale and hidden callbacks");
    }
}
"""
with tempfile.TemporaryDirectory() as work:
    java = Path(work) / "HomeReceiptsTest.java"
    java.write_text(harness.replace("__BIND__", bind).replace("__SCOPE__", scope).replace("__REFRESH__", refresh), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", work, str(java)], check=True)
    subprocess.run(["java", "-cp", work, "HomeReceiptsTest"], check=True, timeout=20)
