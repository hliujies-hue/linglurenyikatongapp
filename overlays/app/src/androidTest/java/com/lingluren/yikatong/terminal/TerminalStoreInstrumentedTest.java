package com.lingluren.yikatong.terminal;
import android.test.InstrumentationTestCase;
import android.content.Context;
import org.json.JSONObject;
/** Tests use an isolated database; they never alter the signed-in account or its queue. */
public final class TerminalStoreInstrumentedTest extends InstrumentationTestCase {
 private Context context; private TerminalStore store; private String name;
 @Override protected void setUp() throws Exception {super.setUp();context=getInstrumentation().getTargetContext();name="terminal-test-"+System.nanoTime()+".db";store=new TerminalStore(context,name);}
 @Override protected void tearDown() throws Exception {if(store!=null)store.close();if(context!=null&&name!=null)context.deleteDatabase(name);super.tearDown();}
 private JSONObject session(String id) throws Exception {return new JSONObject().put("protocolVersion",2).put("sessionId",id).put("sessionToken",repeat("b",64)).put("generation",1).put("fingerprint","journal-test-phone-1").put("state","ACTIVE").put("resetRequired",true);}
 private JSONObject sharedSession(String id,String origin,String library) throws Exception {return session(id).put("origin",origin).put("libraryMode","SHARED").put("libraryId",library);}
 private static String repeat(String s,int n){StringBuilder b=new StringBuilder();while(n-->0)b.append(s);return b.toString();}
 private JSONObject receipt(JSONObject event) throws Exception{return new JSONObject().put("persisted",true).put("eventId",event.getString("eventId")).put("sequence",event.getLong("sequence")).put("receipt",repeat("c",48)).put("result","PASS").put("open",true).put("duplicate",false);}
 private JSONObject backupRecords(String origin,String fp)throws Exception {
  java.util.ArrayList<JSONObject> pages=new java.util.ArrayList<>();
  store.backupPages(origin,fp,store.active().getString("sessionId"),false,pages::add);
  assertEquals(1,pages.size());return pages.get(0);
 }
 public void testBoundedBackupIncludesUnpresentedReceiptAndPendingOnly() throws Exception {
  String id=repeat("a",48),origin="https://example.com",fp="journal-test-phone-1";
  store.bind(session(id).put("origin",origin));
  JSONObject first=store.eventForPresentation(42,"",System.currentTimeMillis());
  store.receipt(first,receipt(first));store.confirmed(first);
  JSONObject second=store.event(43,"");store.receipt(second,receipt(second));store.confirmed(second);
  for(int i=0;i<65;i++)store.event(44+i,"");
  java.util.HashSet<Long> ids=new java.util.HashSet<>();
  store.backupPages(origin,fp,id,true,page->{
   org.json.JSONArray rows=page.getJSONArray("events");
   assertTrue(rows.length()<=32);
   for(int i=0;i<rows.length();i++)assertTrue(ids.add(rows.getJSONObject(i).getLong("sequence")));
  });
  assertEquals(66,ids.size());assertTrue(ids.contains(1L));assertFalse(ids.contains(2L));
  char[] password="example-test-only".toCharArray();
  java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
  assertEquals(0,store.backupTo(out,password,origin,fp,id,false));
  byte[] data=out.toByteArray();
  try{
   store.restoreFrom(new java.io.ByteArrayInputStream(data,0,data.length-20),password,origin,fp,id,context.getCacheDir());
   fail("missing end marker");
  }catch(java.io.IOException expected){}
  assertEquals(65L,store.pendingCount(id));
  assertEquals(0,store.restoreFrom(new java.io.ByteArrayInputStream(data),password,origin,fp,id,context.getCacheDir())[0]);
 }
 public void testFullBackupDefersRetentionWithoutBlockingNewEventsOrAcks() throws Exception {
  String id=repeat("a",48),origin="https://example.com",fp="journal-test-phone-1";
  store.bind(session(id).put("origin",origin));
  for(int i=1;i<=65;i++){
   JSONObject event=store.event(i,"");
   store.receipt(event,receipt(event));store.confirmed(event);
  }
  store.getWritableDatabase().delete("events","sequence=2",null); // Earlier retention left a gap.
  JSONObject pending=store.event(66,"");
  long future=System.currentTimeMillis()+8L*86400000;
  java.util.List<Long> seen=new java.util.ArrayList<>();
  java.util.concurrent.ExecutorService actor=java.util.concurrent.Executors.newSingleThreadExecutor();
  try{
   assertEquals(0,store.backupPages(origin,fp,id,false,page->{
    org.json.JSONArray rows=page.getJSONArray("events");
    assertTrue(rows.length()<=32);
    for(int i=0;i<rows.length();i++)seen.add(rows.getJSONObject(i).getLong("sequence"));
    if(seen.size()==32){
     actor.submit(()->{
      store.cleanup(future);
      store.receipt(pending,receipt(pending));store.confirmed(pending);
      store.event(67,"");
      return null;
     }).get(10,java.util.concurrent.TimeUnit.SECONDS);
    }
   }));
  }finally{actor.shutdownNow();}
  assertEquals(65,seen.size());
  for(int i=0;i<seen.size();i++)assertEquals(i==0?1L:i+2L,seen.get(i).longValue());
  assertEquals("",store.metadata("last_cleanup",""));
  store.cleanup(future);
  assertEquals(1L,android.database.DatabaseUtils.queryNumEntries(store.getReadableDatabase(),"events"));
  assertEquals(67L,store.pending(id).get(0).getLong("sequence"));
 }
 public void testMissingUnexportedRowRejectsBackupAndReleasesRetention() throws Exception {
  String id=repeat("a",48),origin="https://example.com",fp="journal-test-phone-1";
  store.bind(session(id).put("origin",origin));
  for(int i=1;i<=33;i++){
   JSONObject event=store.event(i,"");
   store.receipt(event,receipt(event));store.confirmed(event);
  }
  try{
   store.backupPages(origin,fp,id,false,page->{
    assertEquals(1,store.getWritableDatabase().delete("events","sequence=33",null));
   });
   fail("missing last row was accepted");
  }catch(IllegalStateException changed){assertTrue(changed.getMessage().contains("数量已变更"));}
  store.cleanup(System.currentTimeMillis()+8L*86400000);
  assertEquals(0L,android.database.DatabaseUtils.queryNumEntries(store.getReadableDatabase(),"events"));
 }
 public void testInterruptedMergeKeepsCommittedPagePendingForOriginalSession() throws Exception {
  String id=repeat("a",48),origin="https://example.com",fp="journal-test-phone-1";
  store.bind(session(id).put("origin",origin));
  for(int i=1;i<=33;i++)store.event(i,"NO_MATCH");
  char[] password="example-test-only".toCharArray();
  java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
  store.backupTo(out,password,origin,fp,id,false);
  store.getWritableDatabase().delete("events","sequence<=32",null);
  store.getWritableDatabase().execSQL("UPDATE events SET event_id='conflicting-event' WHERE sequence=33");
  for(int retry=0;retry<2;retry++){
   try{
    store.restoreFrom(new java.io.ByteArrayInputStream(out.toByteArray()),password,origin,fp,id,context.getCacheDir());
    fail("conflict accepted");
   }catch(IllegalStateException conflict){
    assertTrue(conflict.getMessage().contains(retry==0?"已合并 32 条":"冲突"));
   }
   assertEquals(33L,store.pendingCount(id));
   assertEquals(1L,store.pending(id).get(0).getLong("sequence"));
   assertEquals(33L,store.active().getLong("lastSequence"));
   assertEquals(id,store.active().getString("sessionId"));
  }
 }
 public void testUnpresentedLocalDenialIsDurableAndBlocksOnlyUntilDisplay() throws Exception {
  String id=repeat("a",48);store.bind(session(id));
  JSONObject event=store.eventForPresentation(0,"NO_MATCH",1700000000000L);
  String eventId=event.getString("eventId");
  assertEquals(eventId,store.review(id).getString("eventId"));
  try{
   store.eventForPresentation(0,"NO_MATCH",1700000001000L);
   fail("new result overwrote unpresented denial");
  }catch(IllegalStateException expected){}
  assertEquals(1L,store.active().getLong("lastSequence"));
  store.receipt(event,receipt(event).put("result","DENIED").put("reason","NO_MATCH").put("open",false).put("displayText","人员不存在"));
  store.confirmed(event);
  store.close();store=new TerminalStore(context,name);
  JSONObject review=store.review(id);
  assertEquals(eventId,review.getString("eventId"));
  assertEquals(event.getLong("sequence"),review.getLong("sequence"));
  assertTrue(review.getBoolean("localDenial"));
  assertEquals("NO_MATCH",review.getString("reason"));
  assertEquals("人员不存在",review.getString("displayText"));
  assertTrue(review.getBoolean("confirmed"));
  store.clearReview(id,eventId);
  JSONObject next=store.eventForPresentation(0,"NO_MATCH",1700000002000L);
  assertEquals(2L,next.getLong("sequence"));
  store.getWritableDatabase().delete("events","event_id=?",new String[]{next.getString("eventId")});
  assertEquals(next.getString("eventId"),store.review(id).getString("eventId"));
  assertTrue(store.review(id).getBoolean("localPayloadUnreadable"));
 }
 public void testPhotoRejectionSurvivesRestartAndLibraryReset() throws Exception {
  store.libraryId("https://one.test");store.rejectPhoto("https://one.test",7,"photo:v1","no face");
  store.close();store=new TerminalStore(context,name);
  assertEquals("no face",store.rejectedPhoto("https://one.test",7,"photo:v1"));
  assertEquals("",store.rejectedPhoto("https://one.test",7,"photo:v2"));
  assertEquals("",store.rejectedPhoto("https://two.test",7,"photo:v1"));
  assertEquals("",store.rejectedPhoto("https://one.test",8,"photo:v1"));
  String two="https://two.test",one="https://one.test",id=repeat("a",48);
  store.bind(sharedSession(id,two,store.libraryIdForBind(two)));store.state(id,"RELEASED");
  store.bind(sharedSession(repeat("d",48),one,store.libraryIdForBind(one)));
  assertEquals("no face",store.rejectedPhoto("https://one.test",7,"photo:v1"));
 }
 public void testReauthenticationPreservesJournalFeaturesAndDrainState() throws Exception {
  String id=repeat("a",48);store.bind(session(id).put("username","staff").put("origin","https://example.test").put("accessToken","old"));
  store.resetDone(id);store.saveFace(7,"original-hash",new byte[512]);JSONObject event=store.event(7,"NETWORK_UNAVAILABLE");
  store.receipt(event,receipt(event));String pending=store.pending(id).get(0).toString();
  for(String state:new String[]{"ACTIVE","PAUSING","DRAINING"}){
   store.state(id,state);store.updateAccessToken(id,"renewed-"+state,"Staff");store.close();store=new TerminalStore(context,name);
   assertEquals("Staff",store.active().getString("username"));
   JSONObject active=store.active();assertEquals("renewed-"+state,active.getString("accessToken"));assertEquals(state,active.getString("state"));
   assertEquals(id,active.getString("sessionId"));assertEquals(repeat("b",64),active.getString("sessionToken"));assertEquals(1L,active.getLong("generation"));
   assertTrue(active.getBoolean("resetDone"));assertEquals(1L,active.getLong("lastSequence"));assertEquals(1L,store.pendingCount(id));
   assertEquals(pending,store.pending(id).get(0).toString());assertNotNull(store.faceFeature(7,"original-hash"));
  }
  try{store.updateAccessToken(repeat("d",48),"wrong-session","Staff");fail("updated another session");}catch(IllegalStateException expected){}
  try{store.updateAccessToken(id,"","Staff");fail("saved empty token");}catch(IllegalArgumentException expected){}
  assertEquals("renewed-DRAINING",store.active().getString("accessToken"));assertEquals(pending,store.pending(id).get(0).toString());
 }
 public void testVerificationRefusalSurvivesRecoveryWithoutOverwritingReceipt() throws Exception {
  String id=repeat("a",48),origin="https://example.test",phone="journal-test-phone-1";
  store.bind(session(id).put("origin",origin));
  JSONObject event=store.eventForPresentation(42,"PLATFORM_TIMEOUT",1700000000000L);
  JSONObject before=backupRecords(origin,phone);
  store.recordVerificationFailure(event,"TERMINAL_BUSY");
  store.close();store=new TerminalStore(context,name);
  assertEquals(0,store.restoreRecords(before,origin,phone));
  JSONObject pending=store.pending(id).get(0);
  assertEquals("TERMINAL_BUSY",pending.getString("verifyFailure"));
  assertEquals("PLATFORM_TIMEOUT",pending.getString("failure"));
  assertEquals(event.getString("eventId"),pending.getString("eventId"));
  assertEquals(event.getLong("sequence"),pending.getLong("sequence"));
  assertEquals(event.getString("occurredAt"),pending.getString("occurredAt"));
  assertEquals(1L,store.pendingCount(id));
  store.receipt(pending,receipt(pending).put("duplicate",true).put("open",false));
  try{store.recordVerificationFailure(pending,"TERMINAL_RATE_LIMIT");fail("overwrote original receipt");}
  catch(IllegalStateException expected){}
  assertEquals("PASS",store.review(id).getString("result"));
  assertFalse(TerminalProtocol.canOpen(store.pending(id).get(0).getJSONObject("savedResponse")));
  store.confirmed(pending);
  assertEquals(0L,store.pendingCount(id));
 }
 public void testUnpresentedDecisionSurvivesRestartAndKeepsOriginalReceipt() throws Exception {
  String id=repeat("a",48);store.bind(session(id));
  JSONObject event=store.event(42,"PLATFORM_TIMEOUT",0);
  String eventId=event.getString("eventId");
  assertEquals("1970-01-01T00:00:00.000Z",event.getString("occurredAt"));
  assertEquals(eventId,store.review(id).getString("eventId"));
  assertEquals("",store.review(id).optString("result"));
  JSONObject recovered=receipt(event).put("duplicate",true).put("open",false);
  store.receipt(event,recovered);store.confirmed(event);
  store.close();store=new TerminalStore(context,name);
  assertEquals("PASS",store.review(id).getString("result"));
  assertTrue(store.review(id).getBoolean("confirmed"));
  assertFalse(TerminalProtocol.canOpen(recovered));
  store.cleanup(System.currentTimeMillis()+8L*86400000);
  assertEquals(eventId,store.review(id).getString("eventId"));
  store.clearReview(id,"unrelated-event");
  assertEquals(eventId,store.review(id).getString("eventId"));
  store.clearReview(id,eventId);
  assertFalse(store.review(id).has("eventId"));
  assertEquals(1L,store.active().getLong("lastSequence"));
 }
 public void testJournalSurvivesRestartAndNeverReplaysAdmission() throws Exception {
  String id=repeat("a",48);store.bind(session(id));JSONObject event=store.event(42,"PLATFORM_TIMEOUT");assertEquals(1,event.getLong("sequence"));
  store.close();store=new TerminalStore(context,name);assertEquals(1,store.pendingCount(id));JSONObject saved=store.pending(id).get(0);assertEquals(event.toString(),saved.toString());
  JSONObject response=receipt(saved);store.receipt(saved,response);store.close();store=new TerminalStore(context,name);assertNotNull(store.pending(id).get(0).getJSONObject("savedResponse"));store.confirmed(saved);assertEquals(0,store.pendingCount(id));
  assertEquals(2,store.event(42,"NETWORK_UNAVAILABLE").getLong("sequence"));response.put("duplicate",true);assertFalse(TerminalProtocol.canOpen(response));
 }
 public void testReceiptAndSwitchBarrier() throws Exception {
  String id=repeat("a",48);store.bind(session(id));JSONObject e=store.event(7,"NO_MATCH");JSONObject wrong=receipt(e).put("sequence",2);
  try{store.receipt(e,wrong);fail("accepted wrong receipt");}catch(IllegalStateException expected){}
  try{store.bind(session(repeat("d",48)));fail("overwrote pending session");}catch(IllegalStateException expected){}
  store.state(id,"PAUSING");store.bind(session(id));assertEquals("PAUSING",store.active().getString("state"));
  try{store.event(7,"NO_MATCH");fail("captured during exit");}catch(IllegalStateException expected){}
 }
 public void testCleanupPreservesUnconfirmedAndSequence() throws Exception {
  String id=repeat("a",48);store.bind(session(id));JSONObject a=store.event(1,"NO_MATCH"),b=store.event(2,"NO_MATCH");store.receipt(a,receipt(a));store.confirmed(a);
  store.cleanup(System.currentTimeMillis()+8L*86400000);assertEquals(1,store.pendingCount(id));assertEquals(b.getString("eventId"),store.pending(id).get(0).getString("eventId"));assertEquals(3,store.event(3,"NO_MATCH").getLong("sequence"));
 }
 public void testMalformedCleanupMarkerKeepsAllRowsAndResetsSchedule() throws Exception {
  String id=repeat("a",48);store.bind(session(id));
  JSONObject confirmed=store.event(1,""),pending=store.event(2,"");
  store.receipt(confirmed,receipt(confirmed));store.confirmed(confirmed);
  long now=System.currentTimeMillis()+8L*86400000;
  store.metadata("last_cleanup","not a timestamp",true);
  store.cleanup(now);
  assertEquals(Long.toString(now),store.metadata("last_cleanup",""));
  assertEquals(2L,android.database.DatabaseUtils.queryNumEntries(store.getReadableDatabase(),"events"));
  store.cleanup(now+8L*86400000);
  assertEquals(1L,android.database.DatabaseUtils.queryNumEntries(store.getReadableDatabase(),"events"));
  assertEquals(pending.getString("eventId"),store.pending(id).get(0).getString("eventId"));
 }
 public void testFeatureReuseRequiresSamePersonAndHashAfterRestart() throws Exception {
  byte[] feature=new byte[512];feature[0]=42;store.saveFace(7,"hash-one",feature);
  store.close();store=new TerminalStore(context,name);
  assertEquals(42,store.faceFeature(7,"hash-one")[0]);
  assertNull(store.faceFeature(7,"hash-two"));assertNull(store.faceFeature(8,"hash-one"));
  store.deleteFace(7);assertNull(store.faceFeature(7,"hash-one"));
 }

 public void testResumedSessionCannotReplaceLostJournal() throws Exception {
  try{store.bind(session(repeat("a",48)).put("resumed",true).put("libraryMode","SHARED"));fail("lost journal silently resumed");}catch(IllegalStateException expected){}
  assertNull(store.active());
 }
 public void testLibraryPersistsAcrossLogoutRestartAndNewAccount() throws Exception {
  String origin="https://platform.example",id=repeat("a",48),library=store.libraryId(origin);
  store.bind(session(id).put("origin",origin).put("libraryMode","SHARED").put("libraryId",library));
  store.saveFace(7,"stable-hash",new byte[512]);store.resetDone(id);store.state(id,"RELEASED");
  store.close();store=new TerminalStore(context,name);
  assertEquals(library,store.libraryId(origin));assertEquals(1L,store.faces());assertNull(store.active());
  store.bind(session(repeat("d",48)).put("origin",origin).put("libraryMode","SHARED").put("libraryId",library));
  assertNotNull(store.faceFeature(7,"stable-hash"));assertFalse(store.active().getBoolean("resetDone"));
  try{store.libraryIdForBind("https://other.example");fail("changed platform with active session");}catch(IllegalStateException expected){}
  assertEquals(1L,store.faces());
  store.state(repeat("d",48),"RELEASED");
  String other="https://other.example";
  String newLibrary=store.libraryIdForBind(other);
  assertEquals(1L,store.faces());
  store.bind(sharedSession(repeat("e",48),other,newLibrary));
  assertEquals(0L,store.faces());assertFalse(library.equals(store.libraryId(other)));
 }
 public void testCrossPlatformBindRollsBackLibraryAndKeepsStableReplayId() throws Exception {
  String old="https://old.example",next="https://new.example",oldId=repeat("a",48);
  String oldLibrary=store.libraryIdForBind(old);
  store.bind(sharedSession(oldId,old,oldLibrary));
  store.saveFace(7,"old-hash",new byte[512]);
  JSONObject event=store.event(7,"NO_MATCH");
  store.receipt(event,receipt(event));store.confirmed(event);
  store.state(oldId,"RELEASED");
  String newLibrary=store.libraryIdForBind(next);
  assertEquals(oldLibrary,store.libraryIdForBind(old));
  assertNotNull(store.faceFeature(7,"old-hash"));
  store.close();store=new TerminalStore(context,name);
  assertEquals(newLibrary,store.libraryIdForBind(next));
  try {
   store.bind(sharedSession(oldId,next,newLibrary));
   fail("accepted duplicate session ID");
  }catch(android.database.sqlite.SQLiteConstraintException expected){}
  assertNull(store.active());
  assertEquals(old,store.metadata("library_origin",""));
  assertEquals(oldLibrary,store.metadata("library_id",""));
  assertEquals(newLibrary,store.libraryIdForBind(next));
  assertNotNull(store.faceFeature(7,"old-hash"));
  store.bind(sharedSession(repeat("d",48),next,newLibrary).put("resumed",true).put("initialBindReplay",true));
  assertEquals(next,store.active().getString("origin"));
  assertEquals(newLibrary,store.active().getString("libraryId"));
  assertEquals(0L,store.faces());
  assertEquals(1L,android.database.DatabaseUtils.longForQuery(store.getReadableDatabase(),
      "SELECT COUNT(*) FROM events WHERE session_id=? AND event_id=? AND confirmed_at IS NOT NULL",new String[]{oldId,event.getString("eventId")}));
 }
 public void testSharedUpgradeKeepsJournalAndRequestsReadinessAck() throws Exception {
  String id=repeat("a",48);store.bind(session(id));store.resetDone(id);JSONObject e=store.event(7,"NO_MATCH");
  String library=store.libraryId("https://platform.example");
  store.bind(session(id).put("libraryMode","SHARED").put("libraryId",library));
  assertFalse(store.active().getBoolean("resetDone"));assertEquals(1L,store.active().getLong("lastSequence"));
  assertEquals(e.getString("eventId"),store.pending(id).get(0).getString("eventId"));
 }
 public void testDashboardSeparatesConfirmedPendingAndAccountHistory() throws Exception {
  String id=repeat("a",48);store.bind(session(id));
  JSONObject pass=store.event(7,""),denied=store.event(0,"NO_MATCH");store.event(8,"NETWORK_UNAVAILABLE");
  store.receipt(pass,receipt(pass));store.confirmed(pass);
  store.receipt(denied,receipt(denied).put("result","DENY").put("reason","NO_MATCH").put("open",false));
  JSONObject data=store.dashboard(id);assertEquals(3,data.getInt("today"));assertEquals(1,data.getInt("passed"));assertEquals(1,data.getInt("denied"));assertEquals(1,data.getInt("awaiting"));assertEquals(2,data.getInt("pending"));
  assertEquals(0,store.dashboard(repeat("d",48)).getInt("today"));
  assertEquals(3,data.getJSONArray("items").length());
 }
 public void testDashboardHandlesDamagedReceiptAndSingleCountsPendingLookup() throws Exception {
  String id=repeat("a",48);store.bind(session(id));
  JSONObject damaged=store.event(42,""),lookup=store.event(43,""),cached=store.event(44,""),ordinary=store.event(45,"");
  store.receipt(damaged,receipt(damaged));store.confirmed(damaged);
  store.receipt(lookup,receipt(lookup));
  store.receipt(cached,receipt(cached));
  store.getWritableDatabase().execSQL("UPDATE events SET response=? WHERE event_id=?",new Object[]{"enc1:corrupt",damaged.getString("eventId")});
  store.getWritableDatabase().execSQL("UPDATE events SET response=NULL,recovery_lookup=1 WHERE event_id=?",new Object[]{lookup.getString("eventId")});
  store.getWritableDatabase().execSQL("UPDATE events SET recovery_lookup=1 WHERE event_id=?",new Object[]{cached.getString("eventId")});

  JSONObject data=store.dashboard(id);
  assertEquals(4,data.getInt("today"));assertEquals(0,data.getInt("passed"));assertEquals(4,data.getInt("awaiting"));
  assertEquals(0,data.getInt("denied"));assertEquals(3,data.getInt("pending"));
  assertEquals(4,data.getJSONArray("items").length());
  JSONObject displayedDamaged=data.getJSONArray("items").getJSONObject(3);
  assertTrue(displayedDamaged.getString("text").contains("记录暂不可读"));
  assertFalse(displayedDamaged.getBoolean("confirmed"));
  JSONObject displayedCached=data.getJSONArray("items").getJSONObject(1);
  assertFalse(displayedCached.optBoolean("pass"));assertFalse(displayedCached.getBoolean("confirmed"));
  assertTrue(displayedCached.getString("text").contains("等待核对原平台回执"));
  assertEquals(3,store.pending(id).size());
  assertTrue(store.pending(id).get(0).getBoolean("localReceiptLookup"));
  assertTrue(store.pending(id).get(1).getBoolean("localReceiptLookup"));
  assertEquals(ordinary.getString("eventId"),store.pending(id).get(2).getString("eventId"));
  store.receipt(cached,receipt(cached));store.confirmed(cached);
  JSONObject verified=store.dashboard(id);
  assertEquals(1,verified.getInt("passed"));assertEquals(3,verified.getInt("awaiting"));assertEquals(2,verified.getInt("pending"));
 }
 public void testDamagedOrMismatchedReceiptNeedsOriginalPlatformLookup() throws Exception {
  String id=repeat("a",48),origin="https://example.com",fp="journal-test-phone-1";
  store.bind(session(id).put("origin",origin));
  JSONObject first=store.eventForPresentation(42,"",System.currentTimeMillis()),second=store.event(43,"");
  store.receipt(first,receipt(first));store.confirmed(first);store.receipt(second,receipt(second));
  JSONObject backup=backupRecords(origin,fp);
  String eventId=first.getString("eventId");
  store.getWritableDatabase().execSQL("UPDATE events SET response=(SELECT response FROM events WHERE event_id=?) WHERE event_id=?",
      new Object[]{second.getString("eventId"),eventId});
  assertEquals(1,store.dashboard(id).getInt("passed"));
  assertTrue(store.review(id).getBoolean("previouslyConfirmed"));
  assertTrue(store.review(id).getBoolean("localReceiptUnreadable"));
  assertFalse(store.review(id).has("result"));
  assertEquals(1,store.restoreRecords(backup,origin,fp));
  assertEquals(0,store.restoreRecords(backup,origin,fp));
  assertEquals(1L,android.database.DatabaseUtils.longForQuery(store.getReadableDatabase(),
      "SELECT COUNT(*) FROM event_recovery_archive WHERE event_id=?",new String[]{eventId}));
  JSONObject pending=store.pending(id).get(0);
  assertEquals(eventId,pending.getString("eventId"));assertTrue(pending.getBoolean("localReceiptLookup"));
  store.receipt(first,receipt(first));store.confirmed(first);
  assertEquals("PASS",store.review(id).getString("result"));assertEquals(2,store.dashboard(id).getInt("passed"));
 }
 public void testRecordArchiveMergeAndScope()throws Exception {
  String id=repeat("a",48),origin="https://example.com",fp="journal-test-phone-1";
  store.bind(session(id).put("origin",origin));JSONObject e=store.event(42,"NO_MATCH");store.receipt(e,receipt(e));store.confirmed(e);
  JSONObject archive=backupRecords(origin,fp);assertEquals(0,store.restoreRecords(archive,origin,fp));
  try{store.restoreRecords(archive,origin,"other-device");fail("cross-device restore");}catch(IllegalStateException expected){}
  store.getWritableDatabase().delete("events","session_id=?",new String[]{id});assertEquals(1,store.restoreRecords(archive,origin,fp));assertEquals(1,store.pendingCount(id));assertEquals(0,store.restoreRecords(archive,origin,fp));
  assertTrue(store.pending(id).get(0).optBoolean("localArchivedReceipt"));
  JSONObject repeated=backupRecords(origin,fp);
  assertTrue(repeated.getJSONArray("events").getJSONObject(0).optBoolean("archivedConfirmed"));
  assertEquals(2,store.event(43,"NO_MATCH").getLong("sequence"));
 }
 public void testDamagedRecordCanBeRestoredWithoutDiscardingOriginal() throws Exception {
  String id=repeat("a",48),origin="https://example.com",fp="journal-test-phone-1";
  store.bind(session(id).put("origin",origin));
  JSONObject first=store.event(42,"PLATFORM_TIMEOUT");
  store.receipt(first,receipt(first));
  store.event(43,"NO_MATCH");
  JSONObject original=backupRecords(origin,fp);
  String eventId=first.getString("eventId");
  android.content.ContentValues corrupted=new android.content.ContentValues();
  corrupted.put("payload","enc1:corrupt");
  store.getWritableDatabase().update("events",corrupted,"event_id=?",new String[]{eventId});
  JSONObject partial=backupRecords(origin,fp);
  assertEquals(1,partial.getInt("incompleteRecords"));
  assertEquals(1,partial.getJSONArray("events").length());
  assertEquals(1,store.restoreRecords(original,origin,fp));
  assertEquals(1L,android.database.DatabaseUtils.longForQuery(store.getReadableDatabase(),
      "SELECT COUNT(*) FROM event_recovery_archive WHERE event_id=?",new String[]{eventId}));
  assertEquals(eventId,store.pending(id).get(0).getString("eventId"));
  assertFalse(store.pending(id).get(0).has("savedResponse"));
  assertTrue(store.pending(id).get(0).optBoolean("localReceiptLookup"));
  assertEquals("PASS",store.pending(id).get(0).optString("localReceiptResult"));
  assertEquals("",store.review(id).optString("result"));
  assertEquals(0,store.restoreRecords(original,origin,fp));
  assertEquals(2L,store.active().getLong("lastSequence"));
 }
 public void testFaceBatchUsesKeysetAndPreservesIdGaps() throws Exception {
  int first=store.saveFace(10,"first",new byte[512]);
  int deleted=store.saveFace(11,"removed",new byte[512]);
  int last=store.saveFace(12,"last",new byte[512]);store.deleteFace(11);
  try(android.database.Cursor rows=store.faceBatch(0,1)){assertTrue(rows.moveToNext());assertEquals(first,rows.getInt(0));assertEquals(512,rows.getBlob(1).length);assertFalse(rows.moveToNext());}
  try(android.database.Cursor rows=store.faceBatch(first,128)){assertTrue(rows.moveToNext());assertEquals(last,rows.getInt(0));assertTrue(last>deleted);assertFalse(rows.moveToNext());}
  try(android.database.Cursor rows=store.faceBatch(last,128)){assertFalse(rows.moveToNext());}
  assertEquals(2L,store.faces());
 }

 public void testLegacyPlaintextMigrationPreservesSessionEventsAndFeatures() throws Exception {
  store.close();context.deleteDatabase(name);
  android.database.sqlite.SQLiteDatabase db=context.openOrCreateDatabase(name,0,null);
  db.execSQL("CREATE TABLE sessions(id TEXT PRIMARY KEY,snapshot TEXT NOT NULL,state TEXT NOT NULL,last_sequence INTEGER NOT NULL DEFAULT 0,reset_done INTEGER NOT NULL DEFAULT 0,active_slot INTEGER UNIQUE DEFAULT 1)");
  db.execSQL("CREATE TABLE events(session_id TEXT NOT NULL REFERENCES sessions(id),sequence INTEGER NOT NULL,event_id TEXT NOT NULL UNIQUE,payload TEXT NOT NULL,response TEXT,confirmed_at INTEGER,created_at INTEGER NOT NULL,PRIMARY KEY(session_id,sequence))");
  db.execSQL("CREATE TABLE faces(local_id INTEGER PRIMARY KEY AUTOINCREMENT,user_id INTEGER NOT NULL UNIQUE,target_hash TEXT NOT NULL,feature BLOB NOT NULL)");
  db.execSQL("CREATE TABLE metadata(name TEXT PRIMARY KEY,value TEXT NOT NULL)");
  String id=repeat("a",48);JSONObject snapshot=session(id).put("accessToken","legacy-sensitive-token");
  JSONObject event=TerminalProtocol.ref(snapshot).put("sequence",1).put("eventId","test-legacy-event").put("userId",7).put("failure","NETWORK_UNAVAILABLE");
  db.execSQL("INSERT INTO sessions(id,snapshot,state,last_sequence) VALUES(?,?,?,1)",new Object[]{id,snapshot.toString(),"ACTIVE"});
  db.execSQL("INSERT INTO events(session_id,sequence,event_id,payload,created_at) VALUES(?,1,?,?,?)",new Object[]{id,"test-legacy-event",event.toString(),System.currentTimeMillis()});
  byte[] feature=new byte[512];java.util.Arrays.fill(feature,(byte)42);
  db.execSQL("INSERT INTO faces(user_id,target_hash,feature) VALUES(7,'hash',?)",new Object[]{feature});
  db.execSQL("INSERT INTO metadata(name,value) VALUES('library_id','legacy-library')");
  db.setVersion(1);db.close();store=new TerminalStore(context,name);
  assertEquals("legacy-sensitive-token",store.active().getString("accessToken"));
  assertEquals(1L,android.database.DatabaseUtils.longForQuery(store.getReadableDatabase(),
      "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name='event_pending'",null));
  assertEquals(event.toString(),store.pending(id).get(0).toString());assertEquals("legacy-library",store.metadata("library_id",""));
  assertTrue(java.util.Arrays.equals(feature,store.faceFeature(7,"hash")));
  try(android.database.Cursor c=store.getReadableDatabase().rawQuery("SELECT snapshot FROM sessions",null)){assertTrue(c.moveToFirst());assertTrue(c.getString(0).startsWith("enc1:"));assertFalse(c.getString(0).contains("legacy-sensitive-token"));}
  try(android.database.Cursor c=store.getReadableDatabase().rawQuery("SELECT feature FROM faces",null)){assertTrue(c.moveToFirst());assertFalse(java.util.Arrays.equals(feature,c.getBlob(0)));}
  store.close();store=new TerminalStore(context,name);assertEquals(1L,store.pendingCount(id));assertEquals("legacy-sensitive-token",store.active().getString("accessToken"));
  store.receipt(event,receipt(event));assertEquals(1L,store.dashboard(id).getLong("passed"));
 }
 public void testFeatureCipherRejectsWrongOwnerAndTampering() throws Exception {
  store.saveFace(1,"hash",new byte[512]);store.saveFace(2,"hash",new byte[512]);
  store.getWritableDatabase().execSQL("UPDATE faces SET feature=(SELECT feature FROM faces WHERE user_id=1) WHERE user_id=2");
  try{store.faceFeature(2,"hash");fail("accepted another person's encrypted template");}catch(IllegalStateException expected){assertTrue(expected.getMessage().contains("解密校验失败"));}
 }
 public void testCompletedMigrationCheckpointsDoNotDoubleEncrypt() throws Exception {
  store.saveFace(1,"hash",new byte[512]);
  android.database.sqlite.SQLiteDatabase db=store.getWritableDatabase();
  db.execSQL("UPDATE crypto_state SET value=1 WHERE name='faces'");
  db.execSQL("DELETE FROM crypto_state WHERE name='complete'");
  db.execSQL("INSERT INTO faces(user_id,target_hash,feature) VALUES(2,'hash',?)",new Object[]{new byte[512]});
  store.close();store=new TerminalStore(context,name);
  assertEquals(512,store.faceFeature(1,"hash").length);assertEquals(512,store.faceFeature(2,"hash").length);
 }
}
