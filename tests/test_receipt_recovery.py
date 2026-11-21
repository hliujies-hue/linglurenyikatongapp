"""Run production recovery methods with deterministic storage and HTTP doubles."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
runtime = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalRuntime.java"
source = runtime.read_text(encoding="utf-8")
methods = source[source.index("    private JSONArray confirmPeople("):source.index("    private void heartbeat(")]
harness = r'''
import java.util.*;
public class ReceiptRecoveryTest {
    static class JSONObject extends HashMap<String,Object> {
        JSONObject(){}
        JSONObject(String unused){throw new AssertionError("unexpected JSON copy in this fixture");}
        public JSONObject put(String key,Object value){super.put(key,value);return this;}
        String optString(String key){return (String)getOrDefault(key,"");}
        String getString(String key){return (String)get(key);}
        long getLong(String key){return ((Number)get(key)).longValue();}
        JSONObject optJSONObject(String key){return (JSONObject)get(key);}
        JSONArray getJSONArray(String key){return (JSONArray)get(key);}
        boolean optBoolean(String key){return Boolean.TRUE.equals(get(key));}
    }
    static class JSONArray {
        final List<JSONObject> rows=new ArrayList<>();
        JSONArray put(JSONObject value){rows.add(value);return this;}
        int length(){return rows.size();}
        JSONObject getJSONObject(int i){return rows.get(i);}
    }
    static class TerminalProtocol {
        static JSONObject ref(JSONObject input){return new JSONObject().put("sessionId",input.getString("sessionId"));}
    }
    static class PlatformClient {
        static class ApiException extends Exception {
            final int status;
            ApiException(int status){super("HTTP "+status);this.status=status;}
        }
        final List<Long> singles=new ArrayList<>();
        final Set<Long> committed=new HashSet<>();
        int batchStatus, singleStatus, uploads, eventAcks;
        boolean loseAck;
        JSONObject request(String path,JSONObject body)throws Exception {
            check("original".equals(body.getString("sessionId")),"request switched session");
            if(path.endsWith("/ack-batch")){
                if(batchStatus==409)committed.add(1L);
                if(batchStatus!=0)throw new ApiException(batchStatus);
                return new JSONObject().put("items",body.getJSONArray("items"));
            }
            if(path.endsWith("/sync/ack")){
                long id=body.getLong("taskId");singles.add(id);
                if(singleStatus!=0)throw new ApiException(singleStatus);
                if(id==2)throw new ApiException(409);
                committed.add(id);return new JSONObject().put("acknowledged",true);
            }
            if(path.endsWith("/events/ack")){
                eventAcks++;
                if(loseAck)throw new java.io.IOException("ACK response lost");
                return new JSONObject().put("acknowledged",true);
            }
            check(path.endsWith("/recovery/events"),"unexpected upload endpoint");
            uploads++;
            return new JSONObject().put("receipt","original-receipt");
        }
    }
    static class Store {
        final JSONObject event=new JSONObject().put("sessionId","original").put("eventId","original-event").put("sequence",1L);
        JSONObject saved;boolean confirmed;
        List<JSONObject> pending(String id){
            if(confirmed)return Collections.emptyList();
            JSONObject copy=new JSONObject();copy.putAll(event);
            if(saved!=null)copy.put("savedResponse",saved);
            return Collections.singletonList(copy);
        }
        void receipt(JSONObject e,JSONObject response){saved=response;}
        void confirmed(JSONObject e){check(saved!=null,"confirmed without durable response");confirmed=true;}
        long pendingCount(String id){return confirmed?0:1;}
    }
    final PlatformClient client;
    final Store store;
    final JSONObject session=new JSONObject().put("sessionId","original");
    JSONObject latestOutcome=new JSONObject(),todayCache;
    String lastStatus="";
    long pendingEvents;
    ReceiptRecoveryTest(PlatformClient client,Store store){this.client=client;this.store=store;}
    void emit(String ignored){}
    __METHODS__
    static void check(boolean good,String message){if(!good)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception {
        PlatformClient client=new PlatformClient();
        Store store=new Store();
        ReceiptRecoveryTest runtime=new ReceiptRecoveryTest(client,store);
        JSONArray receipts=new JSONArray();
        for(long id=1;id<=3;id++)receipts.put(new JSONObject().put("sessionId","original").put("taskId",id));
        check(runtime.confirmPeople(receipts)==receipts&&client.singles.isEmpty(),"successful batch must stay one request");
        client.batchStatus=409;
        JSONArray results=runtime.confirmPeople(receipts);
        check(client.singles.equals(Arrays.asList(1L,2L,3L)),"conflict starved a later item");
        check(results.getJSONObject(0).optBoolean("acknowledged")&&!results.getJSONObject(1).optBoolean("acknowledged")
            &&results.getJSONObject(2).optBoolean("acknowledged")&&client.committed.size()==2,"partial commit or result lost");
        for(int status:new int[]{429,503}){
            client.singles.clear();client.batchStatus=status;
            try{runtime.confirmPeople(receipts);throw new AssertionError("overload swallowed");}
            catch(PlatformClient.ApiException e){check(e.status==status&&client.singles.isEmpty(),"overload fanned out");}
        }
        client.batchStatus=409;client.singleStatus=503;
        try{runtime.confirmPeople(receipts);throw new AssertionError("single overload swallowed");}
        catch(PlatformClient.ApiException e){check(client.singles.equals(Collections.singletonList(1L)),"fallback ignored overload");}
        client.loseAck=true;
        try{runtime.upload();throw new AssertionError("lost ACK swallowed");}
        catch(java.io.IOException expected){check(store.saved!=null&&!store.confirmed&&client.uploads==1,"lost pending record");}
        client.loseAck=false;
        new ReceiptRecoveryTest(client,store).upload();
        check(store.confirmed&&client.uploads==1&&client.eventAcks==2,"restart did not resume from saved receipt");
        System.out.println("PASS: partial batch recovery, overload stops fallback, saved event resumes after runtime restart");
    }
}
'''
with tempfile.TemporaryDirectory() as work:
    java = Path(work) / "ReceiptRecoveryTest.java"
    java.write_text(harness.replace("__METHODS__", methods), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", str(java)], check=True)
    subprocess.run(["java", "-cp", work, "ReceiptRecoveryTest"], check=True)
