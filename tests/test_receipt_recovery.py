"""Run production recovery methods with deterministic storage and HTTP doubles."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
runtime = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalRuntime.java"
source = runtime.read_text(encoding="utf-8")
assert "if(saved)scheduleAcknowledgementRetry(event,e,0);" in source
assert "store.dashboard(" not in source[source.index("    public void localRecords("):source.index("    public void records(")]
methods = (
    source[source.index("    private JSONArray confirmPeople("):source.index("    public void finishReview(")]
    + source[source.index("    public void finishReview("):source.index("    private void acknowledge(")]
    + source[source.index("    public boolean exitingSession("):source.index("    public void frame(")]
    + source[source.index("    private void acknowledge("):source.index("    private void heartbeat(")]
    + source[source.index("    private final AtomicBoolean manualAckQueued"):source.index("    public JSONObject outcome(")]
    + source[source.index("    private void cleanupConfirmedRecords("):source.index("    private volatile long eventRevision")]
    + source[source.index("    public void recordBackup("):source.index("    public void today(")]
    + source[source.index("    public boolean ready()"):source.index("    public String overview()")]
    + source[source.index("    public synchronized void pauseCamera()"):source.index("    public boolean canRescan(")]
    + source[source.index("    String recordScope()"):source.index("    public void records(")]
)
harness = r'''
package com.lingluren.yikatong.terminal;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import com.lingluren.yikatong.terminal.TerminalDrainCoordinator;
public class ReceiptRecoveryTest {
    interface RecordBackupDone {void done(String error,int incomplete);}
    interface Done { void done(String error); }
    static class android {static class net {static class Uri {}}}
    static class Resolver {
        java.io.InputStream openInputStream(android.net.Uri uri){return new java.io.ByteArrayInputStream(new byte[0]);}
        java.io.OutputStream openOutputStream(android.net.Uri uri,String mode){return new java.io.ByteArrayOutputStream();}
    }
    static class Context {java.io.File getCacheDir(){return null;}Resolver getContentResolver(){return new Resolver();}}
    static class TerminalBackupCrypto {
        static byte[] decrypt(java.io.InputStream in,char[] pw){return "fixture".getBytes(java.nio.charset.StandardCharsets.UTF_8);}
        static void encrypt(byte[] b,char[] pw,java.io.OutputStream out){}
    }
    final Context context=new Context();
    static class SystemClock {static long now=5000;static long elapsedRealtime(){return now;}}
    TerminalPlatformClock platformClock=TerminalPlatformClock.fromHeartbeat("2026-12-12T23:59:59+08:00",5000);
    static class Algorithms {
        boolean stalled(){return false;}
        boolean offer(Runnable r){r.run();return true;}
    }
    static class Gate {void reset(){}void interruptFrames(){}boolean vacant(){return false;}}
    final Gate gate=new Gate();
    long viewEpoch,readyNetworkEpoch;
    boolean newRoundPending;
    boolean canValidateRecognitionNetwork(){return true;}
    boolean libraryReady(){return authorized;}
    void refreshNetwork(){}
    String appBlockedReason(){return "";}
    static class Engine {
        void forgetUnknown(){}
        boolean loading(){return false;}
        boolean ready(){return true;}
    }
    static class Presence {void sdk(String a,String b){}}
    static class TerminalSyncSchedule {
        static long delay(boolean work,int failure,int jitter,String mode){return 1000;}
        static int batchBudgetMillis(String mode){return 1500;}
        static boolean periodic=true;
        static boolean heartbeatDue(long last,long now,boolean pending,boolean roster,boolean ready){return periodic;}
    }
    static class JSONObject extends HashMap<String,Object> {
        JSONObject(){}
        private static final Map<String,JSONObject> copies=new HashMap<>();
        JSONObject(String encoded){
            if(!encoded.equals("fixture"))putAll(Objects.requireNonNull(copies.get(encoded)));
        }
        @Override public String toString(){
            String key="fixture-copy-"+copies.size();
            JSONObject copy=new JSONObject();copy.putAll(this);copies.put(key,copy);
            return key;
        }
        public JSONObject put(String key,Object value){super.put(key,value);return this;}
        String optString(String key){return (String)getOrDefault(key,"");}
        String getString(String key){return (String)get(key);}
        int optInt(String k,int fallback){return containsKey(k)?(int)optLong(k):fallback;}
        long getLong(String key){return ((Number)get(key)).longValue();}
        long optLong(String key){return optLong(key,0);}
        long optLong(String key,long fallback){return ((Number)getOrDefault(key,fallback)).longValue();}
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
        static void validateReceipt(JSONObject event,JSONObject receipt){
            check(receipt.optString("eventId").equals(event.getString("eventId"))&&receipt.getLong("sequence")==event.getLong("sequence"),"receipt identity");
        }
    }
    static class PlatformClient {
        static class ApiException extends java.io.IOException {
            static final int RECEIPT_MISMATCH=40982;
            final int status,code;
            long retryAfterMillis;
            ApiException(int status){this(status,0,"HTTP "+status);}
            ApiException(int status,int code,String message){super(message);this.status=status;this.code=code;}
        }
        final List<Long> singles=new ArrayList<>();
        final Set<Long> committed=new HashSet<>();
        int batchStatus, singleStatus, uploads, eventAcks;
        boolean loseAck, rejectRelease, failFirstAck, missingLookup, disagree;
        int releaseCalls, drainCalls, lookups, malformedThrough, recoveryStatus;
        int exitProbes, probeFailure;
        String exitOwner="";
        long recoveryDelayMs;
        final List<Long> askedForAck=new ArrayList<>();
        int summaryReads,recentReads;
        Runnable duringRecent;
        JSONObject recentRecords(String from){
            recentReads++;
            if(duringRecent!=null)duringRecent.run();
            return new JSONObject().put("day",from);
        }
        void logout(){}
        JSONObject request(String path,JSONObject body)throws Exception {
            if(path.endsWith("/today"))return new JSONObject().put("request",++summaryReads);
            check("original".equals(body.getString("sessionId")),"request switched session");
            if(path.endsWith("/exit-status")){
                exitProbes++;
                if(probeFailure>0)throw new ApiException(probeFailure);
                return new JSONObject().put("exitRequested",!exitOwner.isEmpty()).put("exitSessionId",exitOwner);
            }
            if(path.endsWith("/release")){
                releaseCalls++;
                check(body.getLong("lastSequence")==1,"release did not preserve sequence");
                if(rejectRelease)throw new TerminalDrainCoordinator.ResponseException(409,"unfinished work");
                return new JSONObject().put("released",true);
            }
            if(path.endsWith("/drain")){
                drainCalls++;
                return new JSONObject().put("pendingPeople",0);
            }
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
                askedForAck.add(body.getLong("sequence"));
                if(failFirstAck&&body.getLong("sequence")==1&&!"canonical".equals(body.optString("receipt")))
                    throw new ApiException(409,ApiException.RECEIPT_MISMATCH,"stale receipt");
                if(loseAck)throw new java.io.IOException("ACK response lost");
                return new JSONObject().put("acknowledged",true);
            }
            check(path.endsWith("/recovery/events"),"unexpected upload endpoint");
            if(body.optBoolean("lookupOnly")){
                lookups++;
                if(missingLookup)throw new ApiException(409,40981,"platform event is absent");
                return response(body,"canonical",disagree?"DENY":"PASS");
            }
            uploads++;
            SystemClock.now+=recoveryDelayMs;
            if(recoveryStatus!=0)throw new ApiException(recoveryStatus);
            if(body.getLong("sequence")<=malformedThrough)throw new ApiException(400,40001,"设备请求格式错误");
            return response(body,"original-receipt","PASS");
        }
        static JSONObject response(JSONObject event,String receipt,String result){
            return new JSONObject().put("eventId",event.getString("eventId")).put("sequence",event.getLong("sequence"))
                .put("receipt",receipt).put("result",result).put("duplicate",true);
        }
    }
    static class Store {
        final JSONObject event=new JSONObject().put("sessionId","original").put("eventId","original-event").put("sequence",1L);
        JSONObject saved;boolean confirmed;
        String reviewId="";
        final JSONObject session=new JSONObject().put("sessionId","original").put("state","ACTIVE").put("lastSequence",1L);
        JSONObject active(){return session;}
        void state(String id,String value){check("original".equals(id),"original state");session.put("state",value);}
        void clearReview(String id,String eventId){check(id.equals("original")&&eventId.equals(reviewId),"review changed");reviewId="";}
        boolean failCleanup;
        void cleanup(long now){if(failCleanup)throw new IllegalStateException("local retention metadata unavailable");}
        void requireReview(String id,String eventId){check("original".equals(id),"wrong review session");reviewId=eventId;}
        JSONObject review(String id){
            JSONObject data=new JSONObject().put("eventId",reviewId).put("confirmed",confirmed);
            if(saved!=null)data.put("result",saved.optString("result"));
            return data;
        }
        final TreeMap<Long,JSONObject> journal=new TreeMap<>();
        final CountDownLatch merging=new CountDownLatch(1);
        CountDownLatch proceed=new CountDownLatch(0);
        boolean interruptAfterCommit,failRead;
        int reads;
        int[] restoreFrom(java.io.InputStream source,char[] password,String origin,String fingerprint,String id,java.io.File cache){
            confirmed=false;
            merging.countDown();
            try{if(!proceed.await(5,TimeUnit.SECONDS))throw new AssertionError("merge timeout");}
            catch(InterruptedException e){throw new AssertionError(e);}
            if(interruptAfterCommit)throw new IllegalStateException("partial merge");
            return new int[]{1,0};
        }
        int backupTo(java.io.OutputStream out,char[] password,String origin,String fingerprint,String id,boolean pending){return 0;}
        List<JSONObject> pending(String id,long afterSequence){
            if(!journal.isEmpty()){
                List<JSONObject> page=new ArrayList<>();
                for(JSONObject row:journal.tailMap(afterSequence,false).values()){
                    if(page.size()==20)break;
                    JSONObject copy=new JSONObject();copy.putAll(row);page.add(copy);
                }
                return page;
            }
            if(confirmed||afterSequence>=event.getLong("sequence"))return Collections.emptyList();
            JSONObject copy=new JSONObject();copy.putAll(event);
            if(saved!=null)copy.put("savedResponse",saved);
            return Collections.singletonList(copy);
        }
        void receipt(JSONObject e,JSONObject response){
            saved=response;
            JSONObject row=journal.get(e.getLong("sequence"));
            if(row!=null)row.put("savedResponse",response);
        }
        void confirmed(JSONObject e){
            if(journal.remove(e.getLong("sequence"))!=null)return;
            check(saved!=null,"confirmed without durable response");confirmed=true;
        }
        long pendingCount(String id){
            reads++;
            if(failRead)throw new IllegalStateException("unavailable journal");
            return !journal.isEmpty()?journal.size():confirmed?0:1;
        }
    }
    final PlatformClient client;
    final Store store;
    JSONObject session,preparingOwner;
    boolean canStartScan(){return ready();}
    JSONObject latestOutcome=new JSONObject(),reviewOutcome=new JSONObject(),uiProfile=new JSONObject();
    String currentSessionId(){return session==null?"":session.optString("sessionId");}
    String lastStatus="",lastSyncError="",syncStep="",overview="";
    boolean hasSession=true,scanning,ready,changingLicense,signingIn,authorized,settingsOpen,loginExpired,platformSynced,rosterReady,pendingPeople,modelFailed,restoreContinuationQueued;
    String sessionRestoreBlock="";
    long pendingEvents,eventRevision,lastHeartbeat,lastHeartbeatWall,nextTick,nextDrainReleaseProbe,pausedSyncProbeAt,uploadCursor;
    long deferredProbeAt;
    boolean emptyCleanupPage,mockEmptyCleanup;
    String uploadSessionId="";
    int syncFailures,prepareCalls,personnelFailures;
    boolean personnelInFlight,matchPending,newPhoto;
    int startedPages;
    final Random jitter=new Random(1);
    final AtomicBoolean retryQueued=new AtomicBoolean();
    final AtomicBoolean frameQueued=new AtomicBoolean();
    long presentedAt;
    boolean pendingLiveAck;
    boolean waitingForDecision(){return pendingLiveAck;}
    final Engine engine=new Engine();
    final Algorithms algorithms=new Algorithms();
    final Presence presence=new Presence();
    static class MainThread {void post(Runnable action){action.run();}}
    final MainThread main=new MainThread();
    final ScheduledExecutorService actor=Executors.newSingleThreadScheduledExecutor();
    ReceiptRecoveryTest(PlatformClient client,Store store){this.client=client;this.store=store;session=store.active();}
    void emit(String value){lastStatus=value;}
    void syncStep(String value){syncStep=value;}
    void complete(Done done,String error){done.done(error);}
    boolean markLoginExpired(Throwable error){return false;}
    String safe(Throwable error){return error.getMessage();}
    String syncMode(){return "STANDARD";}
    void ensureSharedLibrary(){}
    int heartbeatCalls;
    long networkEpoch;
    Object networkIdentity=new Object();
    boolean switchDuringHeartbeat;
    boolean mockHealthyHeartbeat,exitCommand;
    long renewAt;boolean renewalDue;
    void renewLoginIfNeeded(){}
    void heartbeat(boolean allow){
        if(!mockHealthyHeartbeat)throw new AssertionError("staff heartbeat should be deferred");
        if(switchDuringHeartbeat){
            switchDuringHeartbeat=false;heartbeatCalls++;
            networkEpoch++;retry();
            throw new IllegalStateException("old network failed after handover");
        }
        heartbeatCalls++;ready=allow;platformSynced=true;lastHeartbeat=SystemClock.elapsedRealtime();
        if(newPhoto)pendingPeople=true;
        if(exitCommand)try{pauseForExit();}catch(Exception e){throw new AssertionError(e);}
    }
    int prepareYields,cleanupPages;
    boolean prepare(){
        prepareCalls++;
        if(prepareCalls<=prepareYields)return false;
        session.put("resetDone",true);
        return true;
    }
    void syncPeople(boolean cleanupOnly){if(cleanupOnly){cleanupPages++;emptyCleanupPage=mockEmptyCleanup;}else startedPages++;}
    __METHODS__
    static void check(boolean good,String message){if(!good)throw new AssertionError(message);}
    static void mergingWhileOnline(boolean failedRead)throws Exception {
        Store store=new Store();PlatformClient client=new PlatformClient();
        ReceiptRecoveryTest r=new ReceiptRecoveryTest(client,store);
        CountDownLatch holdActor=new CountDownLatch(1),completed=new CountDownLatch(1);
        store.proceed=new CountDownLatch(1);store.confirmed=true;store.interruptAfterCommit=true;
        store.session.put("resetDone",true);store.failRead=failedRead;
        r.mockHealthyHeartbeat=true;r.authorized=r.platformSynced=r.ready=true;
        r.lastHeartbeat=SystemClock.elapsedRealtime();r.uploadSessionId="original";r.uploadCursor=99;
        client.loseAck=true;
        char[] password={'p'};
        try{
            check(r.startCamera(true),"fixture not ready before restore");
            r.actor.submit(()->holdActor.await(5,TimeUnit.SECONDS));
            r.recordBackup(new android.net.Uri(),password,true,"https://fixture.test","fixture",false,(error,skipped)->{
                check(error!=null&&error.contains("partial merge"),"partial failure hidden");
                completed.countDown();
            });
            check(r.restoringRecords&&!r.ready()&&!r.scanning&&!r.startCamera(true),"home reopened while restore queued");
            holdActor.countDown();
            check(store.merging.await(5,TimeUnit.SECONDS),"worker did not begin merge");
            char[] duplicate={'x'};
            r.recordBackup(new android.net.Uri(),duplicate,true,"https://fixture.test","fixture",false,
                (error,skipped)->check(error!=null,"overlapping restore admitted"));
            check(duplicate[0]==0&&r.restoringRecords,"duplicate released active guard");
            r.actor.submit(()->{
                r.ready=true; // Old heartbeat, after the user returned home.
                check(!r.ready()&&!r.startCamera(false),"late heartbeat reopened camera");
                r.tick();
                check(r.cleanupPages==1&&client.uploads==0,"merge interfered with revocation or uploaded partial rows");
            }).get(5,TimeUnit.SECONDS);
            CompletableFuture<String> exit=new CompletableFuture<>();
            r.exit("original",exit::complete);
            check(exit.get(5,TimeUnit.SECONDS)!=null&&client.releaseCalls==0&&client.drainCalls==0
                &&"ACTIVE".equals(store.session.getString("state")),"exit changed original account during merge");
            store.proceed.countDown();
            check(completed.await(5,TimeUnit.SECONDS),"missing partial restore callback");
            r.actor.submit(()->{}).get();
            check(password[0]==0&&!r.ready()&&!r.startCamera(true)&&store.reads>0,"partial merge skipped protected reread");
            if(failedRead){
                check(r.restoringRecords&&client.uploads==0&&r.heartbeatCalls==0,"failed read allowed stale readiness");
                store.failRead=false;r.retry();r.actor.submit(()->{}).get();
            }
            check(!r.restoringRecords&&r.pendingEvents==1&&client.uploads==1&&client.eventAcks==1
                &&store.saved!=null&&!store.confirmed&&!r.ready(),"lost ACK failed to retain original pending event");
            client.loseAck=false;r.networkEpoch++;r.readyNetworkEpoch=r.networkEpoch;
            r.retry();r.actor.submit(()->{}).get();
            check(store.confirmed&&r.pendingEvents==0&&client.uploads==1&&client.eventAcks==2&&r.heartbeatCalls>0,
                "reconnect did not confirm the original receipt exactly once");
            check(r.hasReview()&&!r.startCamera(true),"unreviewed PASS allowed a new visitor");
            r.finishReview("original-event",error->check(error==null,"cannot finish restored review"));
            r.actor.submit(()->{}).get();
            check(r.ready()&&!r.scanning&&r.startCamera(true),"did not require manual restart after reconciliation");
        }finally{holdActor.countDown();store.proceed.countDown();r.actor.shutdownNow();}
    }
    public static void main(String[] args)throws Exception {
        mergingWhileOnline(false);
        mergingWhileOnline(true);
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
        ReceiptRecoveryTest restarted=new ReceiptRecoveryTest(client,store);restarted.upload();
        check(store.confirmed&&client.uploads==1&&client.eventAcks==2,"restart did not resume from saved receipt");
        check(restarted.hasReview()&&"PASS".equals(restarted.reviewOutcome().optString("result"))
            &&restarted.reviewOutcome().optBoolean("confirmed"),"recovered PASS was hidden from review");
        restarted.loginExpired=true;restarted.settingsOpen=true;
        store.state("original","DRAINING");
        restarted.tick();
        check(restarted.hasSession&&restarted.hasReview()&&client.releaseCalls==0&&restarted.lastStatus.contains("核对"),
            "draining exit released a recovered PASS without review");
        restarted.authorized=true;restarted.settingsOpen=false;restarted.mockEmptyCleanup=true;
        restarted.nextTick=0;restarted.tick();
        check(restarted.cleanupPages==1&&client.releaseCalls==0,"review blocked cleanups or enabled release");
        check(restarted.nextTick==SystemClock.elapsedRealtime()+5000,"empty cleanups spun while waiting for manual review");
        restarted.tick();
        check(restarted.cleanupPages==1&&client.releaseCalls==0,"review backoff ignored");
        restarted.finishReview("original-event",error->check(error==null,"review failed"));
        restarted.actor.submit(()->{}).get();
        check(!restarted.hasSession&&client.releaseCalls==1&&restarted.prepareCalls==1,"reviewed original session failed to exit without staff login/SDK");
        restarted.actor.shutdownNow();runtime.actor.shutdownNow();

        // Journal polling must not race the bounded retry for a shown decision.
        Store heldStore=new Store();PlatformClient heldClient=new PlatformClient();
        ReceiptRecoveryTest held=new ReceiptRecoveryTest(heldClient,heldStore);
        try{
            heldStore.saved=PlatformClient.response(heldStore.event,"original-receipt","PASS");
            held.latestOutcome=heldStore.saved;held.pendingEvents=1;held.pendingLiveAck=true;
            held.presentedAt=SystemClock.now;heldClient.loseAck=true;
            held.tick();
            check(heldClient.eventAcks==0&&held.pendingEvents==1,"ordinary journal raced fast ACK");
            held.presentedAt-=6000;
            held.tick();
            check(heldClient.eventAcks==1&&held.pendingEvents==1&&!held.ready,"outage never returned to journal recovery");
        }finally{held.actor.shutdownNow();}

        for (boolean expired:new boolean[]{false,true}){
            Store coldStore=new Store();PlatformClient coldClient=new PlatformClient();
            coldStore.session.put("libraryMode","SHARED");coldStore.confirmed=true;
            ReceiptRecoveryTest cold=new ReceiptRecoveryTest(coldClient,coldStore);
            try{
                cold.loginExpired=expired;
                if(expired){
                    coldClient.probeFailure=404;cold.tick();
                    check(cold.hasSession&&!cold.exitingSession()&&coldClient.exitProbes==1,"old platform lost session");
                    coldClient.probeFailure=0;coldClient.exitOwner="other";
                    cold.nextTick=0;cold.nextExitProbe=0;cold.tick();
                    check(!cold.exitingSession()&&coldClient.exitProbes==2,"old session command used");
                    cold.nextTick=0;cold.nextExitProbe=0;
                }
                coldClient.exitOwner="original";
                cold.tick();
                check(cold.exitingSession()&&cold.heartbeatCalls==0&&cold.prepareCalls==0,"missing original session cold command");
                int probes=coldClient.exitProbes;
                cold.nextTick=0;cold.tick();
                check(!cold.hasSession&&coldClient.drainCalls==1&&coldClient.releaseCalls==1&&coldClient.exitProbes==probes,"expired login did not complete drain");
            }finally{cold.actor.shutdownNow();}
        }

        Store delayedStore=new Store();PlatformClient delayedClient=new PlatformClient();
        delayedStore.session.put("state","DRAINING").put("libraryMode","SHARED");
        delayedStore.confirmed=true;delayedClient.rejectRelease=true;
        ReceiptRecoveryTest delayed=new ReceiptRecoveryTest(delayedClient,delayedStore);
        try{
            delayed.tick();
            check(delayed.hasSession&&delayedClient.releaseCalls==1&&delayedClient.drainCalls==1
                &&delayed.nextTick>=SystemClock.elapsedRealtime()+15000,"unlicensed exit polled continuously");
            delayed.tick();check(delayedClient.releaseCalls==1,"drain timer ignored");
            delayedClient.rejectRelease=false;delayed.authorized=true;delayed.nextTick=0;delayed.tick();
            check(!delayed.hasSession&&delayedClient.releaseCalls==2,"activation did not resume release");
        }finally{delayed.actor.shutdownNow();}
        Store exitingStore=new Store();PlatformClient exitingClient=new PlatformClient();
        ReceiptRecoveryTest remote=new ReceiptRecoveryTest(exitingClient,exitingStore);
        try{
            exitingStore.confirmed=true;exitingStore.session.put("libraryMode","SHARED").put("resetDone",true);
            remote.authorized=true;remote.scanning=true;remote.ready=true;remote.personnelInFlight=true;
            remote.pendingPeople=true;remote.mockHealthyHeartbeat=true;remote.exitCommand=true;
            remote.exit("prior-login",error->check(error!=null,"stale confirmation accepted"));
            check(remote.scanning&&remote.ready&&!remote.exitingSession(),"stale dialog interrupted another login");
            remote.tick();
            check(remote.exitingSession()&&!remote.scanning&&!remote.ready&&remote.startedPages==0,"exit command started another page");
            remote.nextTick=0;remote.tick();
            check(exitingClient.drainCalls==0&&exitingClient.releaseCalls==0,"release overtook in-flight personnel work");
            remote.personnelInFlight=false;remote.nextTick=0;remote.tick();
            check(!remote.hasSession&&exitingClient.drainCalls==1&&exitingClient.releaseCalls==1,"in-flight completion did not resume release");
        }finally{remote.actor.shutdownNow();}

        // A transient ACK failure should not wait for the ordinary 15–20 second poll.
        Store quickStore=new Store();PlatformClient quickClient=new PlatformClient();
        ReceiptRecoveryTest quick=new ReceiptRecoveryTest(quickClient,quickStore);
        try{
            quickStore.saved=PlatformClient.response(quickStore.event,"original-receipt","PASS");
            quick.latestOutcome=quickStore.saved;quick.pendingEvents=1;
            quick.retrySavedAcknowledgement("wrong-session","original-event",3);
            quick.retrySavedAcknowledgement("original","wrong-event",3);
            quickStore.session.put("generation",2L);
            quick.retrySavedAcknowledgement("original","original-event",3);
            check(quickClient.eventAcks==0,"stale event/session retried");
            quickStore.session.put("generation",0L);
            quick.scheduleAcknowledgementRetry(quickStore.event,new PlatformClient.ApiException(503),0);
            quick.actor.schedule(()->{},1000,TimeUnit.MILLISECONDS).get(3,TimeUnit.SECONDS);
            check(quickStore.confirmed&&quickClient.eventAcks==1&&quickClient.uploads==0&&quick.latestOutcome.optBoolean("confirmed")
                &&quick.pendingEvents==0&&!quick.hasReview(),"short retry did not confirm exactly one original ACK");
            quick.retryPendingAcknowledgement("original-event");quick.actor.submit(()->{}).get();
            check(quickClient.eventAcks==1,"delayed tap repeated an already confirmed ACK");
        }finally{quick.actor.shutdownNow();}

        client=new PlatformClient();store=new Store();
        store.confirmed=true;store.state("original","PAUSING");store.session.put("resetDone",true);
        ReceiptRecoveryTest pausing=new ReceiptRecoveryTest(client,store);
        pausing.loginExpired=true;
        pausing.tick();
        check(!pausing.hasSession&&client.releaseCalls==1&&client.drainCalls==1&&pausing.prepareCalls==0,"expired reset-completed session did not exit");
        pausing.actor.shutdownNow();

        client=new PlatformClient();store=new Store();store.confirmed=true;store.state("original","PAUSING");store.session.put("libraryMode","SHARED");
        ReceiptRecoveryTest unlicensedExit=new ReceiptRecoveryTest(client,store);
        unlicensedExit.tick();
        check(!unlicensedExit.hasSession&&client.drainCalls==1&&client.releaseCalls==1&&unlicensedExit.prepareCalls==0,
            "shared-library session with no pending work had to initialize the SDK before releasing");
        unlicensedExit.actor.shutdownNow();

        client=new PlatformClient();store=new Store();
        ReceiptRecoveryTest unavailable=new ReceiptRecoveryTest(client,store);
        unavailable.pendingEvents=1;unavailable.mockHealthyHeartbeat=true;
        unavailable.tick();
        check(store.confirmed&&client.uploads==1&&unavailable.hasReview()&&unavailable.prepareCalls==0,"SDK unavailable blocked original event recovery");
        unavailable.actor.shutdownNow();
        client=new PlatformClient();store=new Store();store.confirmed=true;
        ReceiptRecoveryTest restored=new ReceiptRecoveryTest(client,store);
        restored.loginExpired=true;
        java.util.concurrent.CountDownLatch merged=new java.util.concurrent.CountDownLatch(1);
        restored.recordBackup(new android.net.Uri(),new char[]{'p'},true,"https://fixture.test","fixture",false,(e,incomplete)->{
            check(e==null&&incomplete==0,"restore failed");merged.countDown();
        });
        check(merged.await(5,java.util.concurrent.TimeUnit.SECONDS),"restore timed out");
        restored.actor.submit(()->{}).get();
        check(store.confirmed&&client.uploads==1&&client.eventAcks==1&&restored.pendingEvents==0,"restore did not wake expired-login recovery");
        restored.actor.shutdownNow();

        for(int scenario=0;scenario<3;scenario++){
            client=new PlatformClient();store=new Store();
            ReceiptRecoveryTest queued=new ReceiptRecoveryTest(client,store);
            client.failFirstAck=true;
            client.missingLookup=scenario==1;
            client.disagree=scenario==2;
            for(long seq=1;seq<=21;seq++){
                JSONObject row=new JSONObject().put("sessionId","original").put("eventId","journal-"+seq).put("sequence",seq);
                store.journal.put(seq,row.put("savedResponse",PlatformClient.response(row,"cached","PASS")));
            }
            try{queued.upload();check(scenario==0,"conflict disappeared");}
            catch(PlatformClient.ApiException e){check(scenario!=0&&e.status==409,"refresh failed");}
            check(client.lookups==1&&client.uploads==0&&client.askedForAck.contains(20L),"single stale receipt blocked later records");
            if(scenario!=0){
                check(store.journal.get(1L).optJSONObject("savedResponse").optString("result").equals("PASS"),
                    "missing or contradictory platform history overwrote preserved PASS");
            }
            queued.upload();
            check(client.askedForAck.contains(21L),"bounded journal pages did not advance beyond the conflict");
            queued.actor.shutdownNow();
        }
        client=new PlatformClient();store=new Store();store.confirmed=true;store.session.put("resetDone",true);
        ReceiptRecoveryTest expired=new ReceiptRecoveryTest(client,store);
        expired.authorized=true;expired.loginExpired=true;
        expired.tick();
        check(expired.cleanupPages==1&&client.releaseCalls==0,"expired staff login blocked revoke-only work");
        expired.actor.shutdownNow();

        client=new PlatformClient();store=new Store();store.confirmed=true;
        ReceiptRecoveryTest partial=new ReceiptRecoveryTest(client,store);
        partial.authorized=true;partial.loginExpired=true;partial.prepareYields=1;
        partial.exit("original",error->{});
        partial.actor.submit(()->{}).get();
        check(partial.hasSession&&partial.exitingSession()&&partial.prepareCalls==1,"first exit step was not captured");
        partial.nextTick=0;partial.tick();
        check(!partial.hasSession&&client.releaseCalls==1&&partial.prepareCalls==2,"initial reset did not resume after staff expiration");
        partial.actor.shutdownNow();

        client=new PlatformClient();store=new Store();
        ReceiptRecoveryTest blocked=new ReceiptRecoveryTest(client,store);
        blocked.authorized=true;blocked.pendingEvents=1;store.session.put("resetDone",true);
        client.failFirstAck=true;client.missingLookup=true;
        store.journal.put(1L,store.event.put("savedResponse",PlatformClient.response(store.event,"cached","PASS")));
        blocked.tick();
        check(blocked.cleanupPages==1&&client.releaseCalls==0&&store.pendingCount("original")==1,
            "receipt conflict blocked revoke-only work or cleared the original record");
        blocked.actor.shutdownNow();
        for(int status:new int[]{429,503}){
            client=new PlatformClient();store=new Store();store.session.put("resetDone",true);
            ReceiptRecoveryTest selectiveOutage=new ReceiptRecoveryTest(client,store);
            selectiveOutage.authorized=true;selectiveOutage.pendingEvents=1;
            client.recoveryStatus=status;
            selectiveOutage.tick();
            check(client.uploads==1&&selectiveOutage.cleanupPages==1&&client.releaseCalls==0
                &&selectiveOutage.pendingEvents==1&&!store.confirmed&&!selectiveOutage.ready,
                "receipt-only failure blocked cleanup or dropped the pending event");
            selectiveOutage.actor.shutdownNow();
        }
        client=new PlatformClient();store=new Store();
        ReceiptRecoveryTest damaged=new ReceiptRecoveryTest(client,store);
        store.journal.put(1L,new JSONObject().put("eventId","journal-1").put("sequence",1L).put("localPayloadUnreadable",true));
        store.journal.put(2L,new JSONObject().put("sessionId","original").put("eventId","journal-2").put("sequence",2L)
            .put("localReceiptUnreadable",true).put("localReceiptResult","PASS"));
        try{damaged.upload();throw new AssertionError("unreadable payload was discarded");}
        catch(PlatformClient.ApiException e){check(e.status==409,"wrong damaged payload outcome");}
        check(client.lookups==1&&client.uploads==0&&client.askedForAck.equals(Collections.singletonList(2L))
            &&store.journal.containsKey(1L)&&!store.journal.containsKey(2L),
            "damaged payload sent to platform, or later damaged receipt was not recovered with read-only lookup");
        damaged.actor.shutdownNow();

        client=new PlatformClient();store=new Store();
        ReceiptRecoveryTest archive=new ReceiptRecoveryTest(client,store);
        store.event.put("localReceiptLookup",true).put("localArchivedReceipt",true).put("localReceiptResult","PASS");
        archive.upload();
        check(store.confirmed&&!archive.hasReview()&&client.lookups==1&&client.eventAcks==1&&client.uploads==0,
            "an already confirmed archive turned into a new on-site admission or review");
        archive.actor.shutdownNow();

        client=new PlatformClient();store=new Store();
        ReceiptRecoveryTest restoredPass=new ReceiptRecoveryTest(client,store);
        client.missingLookup=true;
        store.journal.put(1L,store.event.put("localReceiptLookup",true).put("localReceiptResult","PASS"));
        try{restoredPass.upload();throw new AssertionError("missing original decision was silently recreated");}
        catch(PlatformClient.ApiException e){check(e.status==409,"unexpected missing receipt result");}
        check(client.lookups==1&&client.uploads==0&&store.journal.containsKey(1L),"restored record with original receipt must be lookup-only");
        restoredPass.actor.shutdownNow();
        client=new PlatformClient();store=new Store();
        ReceiptRecoveryTest malformed=new ReceiptRecoveryTest(client,store);
        client.malformedThrough=21;
        for(long seq=1;seq<=22;seq++){
            store.journal.put(seq,new JSONObject().put("sessionId","original").put("eventId","format-"+seq).put("sequence",seq));
        }
        for(int pass=0;pass<2;pass++){
            try{malformed.upload();throw new AssertionError("format failure was hidden");}
            catch(PlatformClient.ApiException error){
                check(error.status==409&&error.getMessage().contains("请联系管理员"),"format failure did not enter row review");
            }
        }
        check(client.askedForAck.equals(Collections.singletonList(22L))&&store.journal.size()==21
            &&store.journal.containsKey(1L)&&store.journal.containsKey(21L),"over 20 malformed rows starved later valid receipt or were discarded");
        malformed.actor.shutdownNow();

        client=new PlatformClient();store=new Store();
        ReceiptRecoveryTest budgeted=new ReceiptRecoveryTest(client,store);
        for(long seq=1;seq<=3;seq++){
            store.journal.put(seq,new JSONObject().put("sessionId","original").put("eventId","slow-"+seq).put("sequence",seq));
        }
        client.recoveryDelayMs=2000;
        budgeted.pendingEvents=3;
        budgeted.authorized=true;
        budgeted.tick();
        check(budgeted.pendingEvents==2&&!budgeted.ready&&budgeted.heartbeatCalls==0&&budgeted.prepareCalls==0
            &&budgeted.syncFailures==0,"slow journal work waited for background photos or heartbeat");
        check(client.askedForAck.equals(Collections.singletonList(1L))&&store.journal.size()==2,"slow upload monopolized the actor");
        client.recoveryStatus=429;
        try{budgeted.upload();throw new AssertionError("retryable overload was swallowed");}
        catch(PlatformClient.ApiException error){check(error.status==429&&budgeted.uploadCursor==1,"retryable overload advanced cursor");}
        client.recoveryStatus=0;
        budgeted.upload();
        budgeted.upload();
        check(client.askedForAck.equals(Arrays.asList(1L,2L,3L))&&store.journal.isEmpty(),"budgeted round did not resume after overload");
        budgeted.actor.shutdownNow();

        client=new PlatformClient();store=new Store();store.confirmed=true;
        ReceiptRecoveryTest handover=new ReceiptRecoveryTest(client,store);
        try{
            handover.mockHealthyHeartbeat=true;handover.switchDuringHeartbeat=true;
            handover.retry();
            handover.actor.submit(()->{}).get();
            handover.actor.submit(()->{}).get();
            check(handover.heartbeatCalls==2&&handover.syncFailures==0&&handover.platformSynced,
                "second handover lost during old heartbeat");
        }finally{handover.actor.shutdownNow();}

        client=new PlatformClient();store=new Store();store.confirmed=true;store.failCleanup=true;
        ReceiptRecoveryTest maintenance=new ReceiptRecoveryTest(client,store);
        maintenance.authorized=true;maintenance.platformSynced=true;maintenance.rosterReady=true;maintenance.ready=true;
        maintenance.lastHeartbeat=SystemClock.elapsedRealtime();maintenance.mockHealthyHeartbeat=true;
        maintenance.tick();
        check(maintenance.ready&&maintenance.heartbeatCalls==1&&maintenance.syncFailures==0&&maintenance.lastSyncError.contains("原记录已保留")
            &&store.confirmed,"housekeeping error unexpectedly disabled successful online reconciliation");
        store.failCleanup=false;maintenance.nextTick=0;maintenance.tick();
        check(maintenance.ready&&maintenance.heartbeatCalls==2&&maintenance.lastSyncError.isEmpty(),"maintenance warning should clear after successful retention pass");
        maintenance.actor.shutdownNow();

        store=new Store();store.confirmed=true;
        ReceiptRecoveryTest sleepy=new ReceiptRecoveryTest(new PlatformClient(),store);
        sleepy.authorized=sleepy.ready=sleepy.platformSynced=sleepy.rosterReady=sleepy.pendingPeople=true;
        sleepy.mockHealthyHeartbeat=true;sleepy.session.put("resetDone",true);
        sleepy.lastHeartbeat=SystemClock.now;
        try{
            sleepy.deferredProbeAt=SystemClock.now+600;
            sleepy.tick();
            check(sleepy.startedPages==0&&sleepy.nextTick==sleepy.deferredProbeAt,"lost deferred feed deadline");
            // A cached positive ready flag survives sleep, its heartbeat does not.
            SystemClock.now+=31000;sleepy.exitCommand=true;
            check(sleepy.ready&&!sleepy.ready(),"fixture did not expire heartbeat");
            sleepy.tick();
            check(sleepy.exitingSession()&&sleepy.startedPages==0,"first wake-up pull preceded the exit heartbeat");
        }finally{sleepy.actor.shutdownNow();SystemClock.now-=31000;}

        store=new Store();store.confirmed=true;
        ReceiptRecoveryTest emptyQueue=new ReceiptRecoveryTest(new PlatformClient(),store);
        emptyQueue.authorized=emptyQueue.platformSynced=emptyQueue.rosterReady=emptyQueue.mockHealthyHeartbeat=true;
        emptyQueue.lastHeartbeat=SystemClock.now;
        emptyQueue.tick();
        check(emptyQueue.ready&&emptyQueue.heartbeatCalls==1&&emptyQueue.startedPages==0,
            "completed restore without pending people must request exactly one current approval");
        emptyQueue.actor.shutdownNow();
        store=new Store();store.confirmed=true;
        ReceiptRecoveryTest manual=new ReceiptRecoveryTest(new PlatformClient(),store);
        manual.authorized=manual.ready=manual.platformSynced=manual.rosterReady=manual.mockHealthyHeartbeat=true;
        manual.session.put("resetDone",true);
        manual.lastHeartbeat=SystemClock.now;
        manual.nextTick=SystemClock.now+19000;
        TerminalSyncSchedule.periodic=false;
        try{
            manual.syncNow("wrong");manual.actor.submit(()->{}).get();
            check(manual.heartbeatCalls==0,"wrong owner");
            manual.syncNow("original");manual.actor.submit(()->{}).get();
            check(manual.heartbeatCalls==1&&!manual.scanning,"one fresh heartbeat without starting a scan");
            manual.syncNow("original");manual.actor.submit(()->{}).get();
            check(manual.heartbeatCalls==1,"rapid taps are coalesced");
            SystemClock.now+=1600;
            manual.newPhoto=true;
            manual.syncNow("original");manual.actor.submit(()->{}).get();
            check(manual.heartbeatCalls==2&&manual.startedPages==1,"manual sync discovers a new photo on the same turn");
        }finally{TerminalSyncSchedule.periodic=true;manual.actor.shutdownNow();}
        store=new Store();store.confirmed=true;
        ReceiptRecoveryTest scanner=new ReceiptRecoveryTest(new PlatformClient(),store);
        scanner.authorized=scanner.ready=scanner.platformSynced=scanner.rosterReady=scanner.scanning=true;
        scanner.mockHealthyHeartbeat=scanner.newPhoto=true;
        scanner.uiProfile.put("verificationDuringSync",true);
        scanner.lastHeartbeat=SystemClock.now;
        scanner.nextTick=SystemClock.now+19000;
        try{
            SystemClock.now+=4999;scanner.tick();
            check(scanner.heartbeatCalls==0,"frequent frames must not trigger heartbeats");
            SystemClock.now++;scanner.syncFailures=1;scanner.tick();
            check(scanner.heartbeatCalls==0,"scanning must not override network backoff");
            scanner.syncFailures=0;scanner.matchPending=true;scanner.tick();
            check(scanner.heartbeatCalls==0,"an accepted live match should get the next actor turn");
            scanner.matchPending=false;scanner.tick();
            check(scanner.heartbeatCalls==1&&scanner.startedPages==1&&scanner.ready,
                "new staff photo must start in the same heartbeat turn while scanning");
        }finally{scanner.actor.shutdownNow();SystemClock.now=scanner.lastHeartbeat-5000;}

        store=new Store();client=new PlatformClient();
        ReceiptRecoveryTest unlicensed=new ReceiptRecoveryTest(client,store);
        unlicensed.mockHealthyHeartbeat=true;
        unlicensed.tick();
        check(unlicensed.platformSynced&&unlicensed.heartbeatCalls==1&&unlicensed.prepareCalls==0&&!unlicensed.ready,
            "unlicensed session could not sync its platform information, or requested native work");
        unlicensed.actor.shutdownNow();
        client=new PlatformClient();store=new Store();SystemClock.now=5000;
        ReceiptRecoveryTest home=new ReceiptRecoveryTest(client,store);
        check(home.platformDay().equals("2026-12-12")&&home.platformDay(6).equals("2026-12-06"),"report ignored platform day");
        for(int i=0;i<50;i++){
            home.todayCache.load(client,"original",false);
            home.recentCache.load(client,"original",true);
        }
        check(client.summaryReads==1&&client.recentReads==1,"duplicate home refresh saturated reporting");
        SystemClock.now+=1000;
        check("2026-12-13".equals(home.recentCache.load(client,"original",true).optString("day")),"yesterday's list after midnight");
        home.todayCache.load(client,"original",false);
        home.eventRevision++;
        home.todayCache.load(client,"original",false);home.recentCache.load(client,"original",true);
        home.todayCache.load(client,"another",false);home.recentCache.load(client,"another",true);
        SystemClock.now+=15000;
        home.todayCache.load(client,"another",false);home.recentCache.load(client,"another",true);
        check(client.summaryReads==5&&client.recentReads==5,"stale data across day, ACK, session or TTL");
        home.networkEpoch++;
        home.todayCache.load(client,"another",false);home.recentCache.load(client,"another",true);
        home.uiProfile.put("scenicId",9L);
        home.todayCache.load(client,"another",false);home.recentCache.load(client,"another",true);
        check(client.summaryReads==7&&client.recentReads==7,"reused another connection or scenic scope");
        home.session.put("generation",2L);
        client.duringRecent=()->home.networkEpoch++;
        try{home.recentCache.load(client,"original",true);throw new AssertionError("old connection filled cache");}
        catch(IllegalStateException changed){}
        client.duringRecent=null;
        home.recentCache.load(client,"original",true);
        check(client.recentReads==9,"handover did not get fresh records");
        client.loseAck=true;
        String originalScope=home.recordScope();
        try{home.upload();throw new AssertionError("lost first ACK swallowed");}
        catch(java.io.IOException expected){}
        String waitingScope=home.recordScope();
        check(!originalScope.equals(waitingScope)&&store.saved!=null&&!store.confirmed,"new durable receipt did not invalidate scope");
        for(int i=0;i<20;i++){
            try{home.upload();throw new AssertionError("lost retry swallowed");}
            catch(java.io.IOException expected){}
            home.recentCache.load(client,"original",true);
        }
        check(waitingScope.equals(home.recordScope())&&client.recentReads==10&&client.uploads==1&&!store.confirmed,
            "failed retries repeatedly dropped recent cache or acknowledged the record");
        client.loseAck=false;
        home.upload();
        home.recentCache.load(client,"original",true);
        check(store.confirmed&&!waitingScope.equals(home.recordScope())&&client.recentReads==11&&client.uploads==1,
            "successful ACK did not refresh records inside cache TTL");
        home.actor.shutdownNow();
        System.out.println("PASS: original receipt recovery, ACK retry, archived reviews, damaged rows, expired-session restore, platform day, report cache and heartbeat without SDK");
    }
}
'''
with tempfile.TemporaryDirectory() as work:
    java = Path(work) / "ReceiptRecoveryTest.java"
    java.write_text(harness.replace("__METHODS__", methods), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", work, str(java), str(runtime.with_name("TerminalDrainCoordinator.java")),
                    str(runtime.with_name("TerminalMessages.java")),str(runtime.with_name("TerminalPlatformClock.java")),
                    str(runtime.with_name("TerminalSdkContract.java"))], check=True)
    subprocess.run(["java", "-cp", work, "com.lingluren.yikatong.terminal.ReceiptRecoveryTest"], check=True, timeout=20)
