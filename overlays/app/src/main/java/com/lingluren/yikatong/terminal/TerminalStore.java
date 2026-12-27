package com.lingluren.yikatong.terminal;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Private, durable session journal. UI exposes current-session outcomes only, without identities or photographs. */
public final class TerminalStore extends SQLiteOpenHelper {
    // Both modes require lookup-only reconciliation. A completed archive must not
    // manufacture a fresh on-site review when a historical PASS is looked up.
    private static final int LOOKUP_RECEIPT=1,LOOKUP_ARCHIVE=2;
    interface MigrationListener {void progress(String table,long migrated);}
    private MigrationListener migration;
    void migrationListener(MigrationListener listener){migration=listener;}
    private final TerminalStorageCrypto crypto;
    private boolean facePagesAvailable;
    private TerminalFacePageCache facePages;
    public TerminalStore(Context context) { this(context,"terminal-v2.db"); }
    TerminalStore(Context context,String database) { super(context,database,null,3);crypto=new TerminalStorageCrypto(context.getApplicationContext(),database); }
    @Override public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true);try(Cursor secure=db.rawQuery("PRAGMA secure_delete=ON",null)){secure.moveToFirst();} }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE sessions(id TEXT PRIMARY KEY, snapshot TEXT NOT NULL, state TEXT NOT NULL, last_sequence INTEGER NOT NULL DEFAULT 0, reset_done INTEGER NOT NULL DEFAULT 0,active_slot INTEGER UNIQUE DEFAULT 1)");
        db.execSQL("CREATE TABLE events(session_id TEXT NOT NULL REFERENCES sessions(id),sequence INTEGER NOT NULL,event_id TEXT NOT NULL UNIQUE,payload TEXT NOT NULL,response TEXT,response_result TEXT,response_reason TEXT,confirmed_at INTEGER,recovery_lookup INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL,PRIMARY KEY(session_id,sequence))");
        db.execSQL("CREATE INDEX event_pending ON events(session_id,confirmed_at,sequence)");
        db.execSQL("CREATE TABLE faces(local_id INTEGER PRIMARY KEY AUTOINCREMENT,user_id INTEGER NOT NULL UNIQUE,target_hash TEXT NOT NULL,feature BLOB NOT NULL)");
        db.execSQL("CREATE TABLE metadata(name TEXT PRIMARY KEY,value TEXT NOT NULL)");
        createRecoveryArchive(db);
    }
    private static void createRecoveryArchive(SQLiteDatabase db){
        db.execSQL("CREATE TABLE event_recovery_archive(session_id TEXT NOT NULL,sequence INTEGER NOT NULL,event_id TEXT NOT NULL,original TEXT NOT NULL,repaired_at INTEGER NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        if(newVersion!=3||oldVersion<1||oldVersion>2)throw new IllegalStateException("不支持的记录库版本，请联系平台，禁止清除应用数据");
        if(oldVersion==1){
            db.execSQL("ALTER TABLE events ADD COLUMN response_result TEXT");
            db.execSQL("ALTER TABLE events ADD COLUMN response_reason TEXT");
        }
        db.execSQL("ALTER TABLE events ADD COLUMN recovery_lookup INTEGER NOT NULL DEFAULT 0");
        createRecoveryArchive(db);
    }
    @Override public void onOpen(SQLiteDatabase db){
        super.onOpen(db);
        // Older databases can predate the pending index even after a schema migration.
        db.execSQL("CREATE INDEX IF NOT EXISTS event_pending ON events(session_id,confirmed_at,sequence)");
        db.execSQL("CREATE TABLE IF NOT EXISTS crypto_state(name TEXT PRIMARY KEY,value INTEGER NOT NULL)");
        boolean existing=DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM crypto_state WHERE name='key'",null)>0;
        crypto.initialize(existing);
        db.execSQL("INSERT OR IGNORE INTO crypto_state(name,value) VALUES('key',1)");
        if(DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM crypto_state WHERE name='complete'",null)==0){
            migrateTable(db,"sessions",new String[]{"snapshot"});
            migrateTable(db,"events",new String[]{"payload","response"});
            migrateTable(db,"faces",new String[]{"feature"});
            migrateTable(db,"metadata",new String[]{"value"});
            db.execSQL("INSERT INTO crypto_state(name,value) VALUES('complete',1)");
        }
        if(DatabaseUtils.longForQuery(db,"SELECT COUNT(*) FROM crypto_state WHERE name='compacted'",null)==0){
            // Drop free pages containing pre-upgrade plaintext. No user data is deleted.
            try(Cursor checkpoint=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)){if(checkpoint.moveToFirst()&&checkpoint.getInt(0)!=0)throw new IllegalStateException("加密迁移日志仍被占用，请关闭应用后重试；原记录已保留");}
            db.execSQL("VACUUM");
            try(Cursor checkpoint=db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)",null)){if(checkpoint.moveToFirst()&&checkpoint.getInt(0)!=0)throw new IllegalStateException("加密迁移日志整理未完成，请重启应用重试；原记录已保留");}
            db.execSQL("INSERT INTO crypto_state(name,value) VALUES('compacted',1)");
        }
        // Optional, rebuildable data only. Opening a v3 store never depends on
        // creating this table and no session, event or face data is migrated.
        try{
            db.execSQL("CREATE TABLE IF NOT EXISTS face_pages_v1(slot INTEGER PRIMARY KEY,page INTEGER NOT NULL,sealed BLOB NOT NULL)");
            facePagesAvailable=true;
        }catch(android.database.SQLException unavailable){facePagesAvailable=false;}
    }
    private void migrateTable(SQLiteDatabase db,String table,String[] columns){
        long after=0;
        try(Cursor checkpoint=db.rawQuery("SELECT value FROM crypto_state WHERE name=?",new String[]{table})){if(checkpoint.moveToFirst())after=checkpoint.getLong(0);}
        while(true){
            int count=0;db.beginTransaction();
            try(Cursor rows=db.rawQuery("SELECT rowid AS migration_id,* FROM "+table+" WHERE rowid>? ORDER BY rowid LIMIT 128",new String[]{Long.toString(after)})){
                while(rows.moveToNext()){
                    long id=rows.getLong(0);ContentValues values=new ContentValues();
                    for(String column:columns){
                        int col=rows.getColumnIndexOrThrow(column);if(rows.isNull(col))continue;
                        if("feature".equals(column)){
                            String aad="feature:"+rows.getLong(rows.getColumnIndexOrThrow("user_id"))+":"+rows.getString(rows.getColumnIndexOrThrow("target_hash"));
                            values.put(column,crypto.encrypt(rows.getBlob(col),aad));
                        }else{
                            String value=rows.getString(col),aad="value".equals(column)?"metadata:"+rows.getString(rows.getColumnIndexOrThrow("name")):column;
                            values.put(column,crypto.seal(value,aad));
                            if("response".equals(column))try{JSONObject reply=new JSONObject(value);values.put("response_result",reply.optString("result"));values.put("response_reason",reply.optString("reason"));}catch(Exception e){throw new IllegalStateException("旧版核验回执格式损坏，迁移已暂停；请保留应用数据",e);}
                        }
                    }
                    db.update(table,values,"rowid=?",new String[]{Long.toString(id)});after=id;count++;
                }
                ContentValues checkpoint=new ContentValues();checkpoint.put("name",table);checkpoint.put("value",after);db.insertWithOnConflict("crypto_state",null,checkpoint,SQLiteDatabase.CONFLICT_REPLACE);
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            if(migration!=null&&count>0)migration.progress(table,after);
            if(count<128)return;
        }
    }
    private String seal(String value,String field){getWritableDatabase();return crypto.seal(value,field);}
    private byte[] encrypt(byte[] value,String field){getWritableDatabase();return crypto.encrypt(value,field);}
    public JSONObject active() throws Exception {
        try(Cursor c=getReadableDatabase().rawQuery("SELECT snapshot,state,last_sequence,reset_done FROM sessions WHERE state<>'RELEASED'",null)) {
            if(!c.moveToFirst())return null;
            return new JSONObject(crypto.open(c.getString(0),"snapshot")).put("state",c.getString(1)).put("lastSequence",c.getLong(2)).put("resetDone",c.getInt(3)==1);
        }
    }
    public JSONObject presenceProof(String origin) throws Exception {
        try(Cursor c=getReadableDatabase().rawQuery("SELECT snapshot FROM sessions ORDER BY rowid DESC",null)) {
            while(c.moveToNext()){JSONObject value=new JSONObject(crypto.open(c.getString(0),"snapshot"));if(TerminalEndpointPolicy.samePlatform(origin,value.optString("origin")))return value;}
            return null;
        }
    }
    public String libraryId(String origin) throws Exception {
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            String owner=metadata("library_origin","");
            if(!owner.isEmpty()&&!TerminalEndpointPolicy.samePlatform(owner,origin))throw new IllegalStateException("人员库属于其他平台，请完成平台切换初始化");
            String id=metadata("library_id","");
            if(id.isEmpty()){id=newLibraryId();metadata("library_id",id,true);}
            if(owner.isEmpty())metadata("library_origin",origin,true);
            db.setTransactionSuccessful();return id;
        }finally{db.endTransaction();}
    }
    public boolean libraryBelongsTo(String origin) throws Exception {
        String owner=metadata("library_origin","");
        if(!owner.isEmpty())return TerminalEndpointPolicy.samePlatform(owner,origin);
        try(Cursor c=getReadableDatabase().rawQuery("SELECT snapshot FROM sessions ORDER BY rowid DESC LIMIT 1",null)){
            return !c.moveToFirst()||TerminalEndpointPolicy.samePlatform(origin,new JSONObject(crypto.open(c.getString(0),"snapshot")).optString("origin"));
        }
    }
    private static String newLibraryId(){
        return UUID.randomUUID().toString().replace("-","")+UUID.randomUUID().toString().replace("-","");
    }
    private static String pendingLibraryKey(String origin){return "pending_library_id:"+origin;}
    public String libraryIdForBind(String origin) throws Exception {
        if(libraryBelongsTo(origin))return libraryId(origin);
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try{
            if(active()!=null)throw new IllegalStateException("原账号尚未退出");
            // Persist the proposed ID before the request so a lost bind result can be retried.
            String key=pendingLibraryKey(origin),id=metadata(key,"");
            if(id.isEmpty()){id=newLibraryId();metadata(key,id,true);}
            db.setTransactionSuccessful();return id;
        }finally{db.endTransaction();}
    }
    public JSONObject bind(JSONObject session) throws Exception {
        TerminalProtocol.validateSession(session);
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try {
            JSONObject old=active();
            if(old!=null&&!old.getString("sessionId").equals(session.getString("sessionId")))throw new IllegalStateException("原账号未完成同步退出，不能覆盖");
            if(old==null && ((session.optBoolean("resumed") && !session.optBoolean("initialBindReplay")) || !session.getBoolean("resetRequired") || session.optLong("lastSequence",0)!=0 || !"ACTIVE".equals(session.getString("state"))))
                throw new IllegalStateException("平台仍有原会话，但本机记录缺失；请联系平台核对，禁止清除应用数据");
            String origin=session.optString("origin");
            if(!origin.isEmpty()&&"SHARED".equals(session.optString("libraryMode"))&&!libraryBelongsTo(origin)){
                if(old!=null)throw new IllegalStateException("原账号尚未退出");
                String key=pendingLibraryKey(origin),newId=session.getString("libraryId");
                if(newId.isEmpty()||!newId.equals(metadata(key,"")))throw new IllegalStateException("平台返回的人员库与待绑定标识不一致");
                // Install the new library and its session in the same transaction.
                clearFaces();
                metadata("library_origin",origin,true);
                metadata("library_id",newId,true);
                db.delete("metadata","name=?",new String[]{key});
            }
            ContentValues v=new ContentValues();v.put("snapshot",seal(session.toString(),"snapshot"));v.put("state",old!=null&&!"ACTIVE".equals(old.getString("state"))?old.getString("state"):session.getString("state"));
            if(old==null){v.put("id",session.getString("sessionId"));db.insertOrThrow("sessions",null,v);}
            else {
                if(!old.optString("libraryMode").equals(session.optString("libraryMode")))v.put("reset_done",0);
                db.update("sessions",v,"id=?",new String[]{session.getString("sessionId")});
            }
            JSONObject bound=active();
            if(bound==null||!session.getString("sessionId").equals(bound.getString("sessionId")))throw new IllegalStateException("本机会话保存失败");
            db.setTransactionSuccessful();return bound;
        }finally{db.endTransaction();}
    }
    public void updateAccessToken(String sessionId,String token,String account) throws Exception {
        updateAccessToken(sessionId,token,account,"");
    }
    public void updateAccessToken(String sessionId,String token,String account,String grant) throws Exception {
        if(token==null||token.isEmpty())throw new IllegalArgumentException("平台未返回登录凭证");
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try {
            JSONObject current=active();
            if(current==null||!sessionId.equals(current.getString("sessionId")))throw new IllegalStateException("账号会话已变更，请重新打开验证窗口");
            // Keep the authenticated spelling and credential together. Do not rebind or reset the journal.
            if(!grant.isEmpty()&&(!"ACTIVE".equals(current.getString("state"))||!account.equals(current.getString("username"))))
                throw new IllegalStateException("当前设备已退出或更换账号");
            current.put("accessToken",token).put("username",account).put("loginGrant",grant);
            ContentValues values=new ContentValues();values.put("snapshot",seal(current.toString(),"snapshot"));
            if(db.update("sessions",values,"id=?",new String[]{sessionId})!=1)throw new IllegalStateException("登录凭证保存失败");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    public void state(String id,String state) { ContentValues v=new ContentValues();v.put("state",state);if("RELEASED".equals(state))v.putNull("active_slot");getWritableDatabase().update("sessions",v,"id=?",new String[]{id}); }
    public void resetDone(String id) { ContentValues v=new ContentValues();v.put("reset_done",1);getWritableDatabase().update("sessions",v,"id=?",new String[]{id}); }
    public JSONObject event(long userId,String failure) throws Exception {
        return event(userId,failure,System.currentTimeMillis());
    }
    public JSONObject event(long userId,String failure,long occurredAt) throws Exception {
        return event(userId,failure,occurredAt,false);
    }
    public JSONObject eventForPresentation(long userId,String failure,long occurredAt) throws Exception {
        return event(userId,failure,occurredAt,true);
    }
    private JSONObject event(long userId,String failure,long occurredAt,boolean presentResult) throws Exception {
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try {
            JSONObject session=active();
            if(session==null||!"ACTIVE".equals(session.getString("state")))throw new IllegalStateException("已暂停核验");
            String sessionId=session.getString("sessionId");
            if(presentResult&&!metadata("event_review:"+sessionId,"").isEmpty())
                throw new IllegalStateException("请先查看上一笔核验结果");
            long sequence=session.getLong("lastSequence")+1;
            if(sequence>1000000000L)throw new IllegalStateException("记录序号已达上限，请完成同步后重新登录");
            long now=occurredAt;SimpleDateFormat fmt=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.US);fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
            JSONObject out=TerminalProtocol.ref(session).put("sequence",sequence).put("eventId",UUID.randomUUID().toString()).put("userId",userId).put("occurredAt",fmt.format(new Date(occurredAt))).put("failure",failure);
            ContentValues v=new ContentValues();v.put("session_id",session.getString("sessionId"));v.put("sequence",sequence);v.put("event_id",out.getString("eventId"));v.put("payload",seal(out.toString(),"payload"));v.put("created_at",now);db.insertOrThrow("events",null,v);
            if(presentResult||"PLATFORM_TIMEOUT".equals(failure))requireReview(sessionId,out.getString("eventId"));
            v=new ContentValues();v.put("last_sequence",sequence);db.update("sessions",v,"id=?",new String[]{session.getString("sessionId")});
            db.setTransactionSuccessful();return out;
        }finally{db.endTransaction();}
    }
    // The original request must survive an interruption at any point. Keep
    // its identity and fallback intact, and never rewrite a settled receipt.
    void recordVerificationFailure(JSONObject event,String reason) throws Exception {
        if(!"PLATFORM_TIMEOUT".equals(event.optString("failure"))||reason.isEmpty())throw new IllegalArgumentException("核验拒绝原因无效");
        String[] key={event.getString("sessionId"),event.getString("sequence"),event.getString("eventId")};
        String where="session_id=? AND sequence=? AND event_id=? AND confirmed_at IS NULL AND response IS NULL AND response_result IS NULL AND recovery_lookup=0";
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try{
            try(Cursor row=db.rawQuery("SELECT payload FROM events WHERE "+where,key)){
                if(!row.moveToFirst()||!event.toString().equals(crypto.open(row.getString(0),"payload")))
                    throw new IllegalStateException("原核验记录已变更，未覆盖原记录");
            }
            JSONObject updated=new JSONObject(event.toString()).put("verifyFailure",reason);
            ContentValues values=new ContentValues();values.put("payload",seal(updated.toString(),"payload"));
            if(db.update("events",values,where,key)!=1)throw new IllegalStateException("核验拒绝原因保存失败，原记录保留");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    void requireReview(String sessionId,String eventId){
        String key="event_review:"+sessionId;
        ContentValues row=new ContentValues();row.put("name",key);row.put("value",seal(eventId,"metadata:"+key));
        if(getWritableDatabase().insertWithOnConflict("metadata",null,row,SQLiteDatabase.CONFLICT_REPLACE)==-1)
            throw new IllegalStateException("本机核验状态保存失败");
    }
    void clearReview(String sessionId,String eventId){
        String key="event_review:"+sessionId;
        if(eventId.equals(metadata(key,"")))getWritableDatabase().delete("metadata","name=?",new String[]{key});
    }
    JSONObject review(String sessionId) throws Exception {
        String id=metadata("event_review:"+sessionId,"");
        if(id.isEmpty())return new JSONObject();
        try(Cursor row=getReadableDatabase().rawQuery("SELECT payload,response,confirmed_at,recovery_lookup FROM events WHERE session_id=? AND event_id=?",new String[]{sessionId,id})){
            JSONObject review=new JSONObject().put("eventId",id);
            if(!row.moveToFirst())return review.put("localPayloadUnreadable",true);
            JSONObject event;
            try{
                event=new JSONObject(crypto.open(row.getString(0),"payload"));
            }catch(Exception unreadable){
                return review.put("localPayloadUnreadable",true);
            }
            String failure=event.optString("failure");
            review.put("sequence",event.optLong("sequence")).put("occurredAt",event.optString("occurredAt")).put("matchedFace",event.optLong("userId")>0)
                .put("localDenial","NO_MATCH".equals(failure)||"LIVENESS_FAILED".equals(failure));
            if(row.getInt(3)!=0||row.isNull(1))return review;
            JSONObject response=storedReceipt(event,row.getString(1));
            if(response==null){
                return review.put("localReceiptUnreadable",true).put("previouslyConfirmed",!row.isNull(2));
            }
            return review.put("result",response.getString("result")).put("reason",response.optString("reason"))
                .put("displayText",response.optString("displayText")).put("persisted",true).put("confirmed",!row.isNull(2));
        }
    }
    public List<JSONObject> pending(String id) throws Exception {return pending(id,0);}
    public List<JSONObject> pending(String id,long afterSequence) throws Exception {
        List<JSONObject> out=new ArrayList<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT sequence,event_id,payload,response,response_result,response_reason,recovery_lookup FROM events WHERE session_id=? AND confirmed_at IS NULL AND sequence>? ORDER BY sequence LIMIT 20",new String[]{id,Long.toString(afterSequence)})){
            while(c.moveToNext()){
                JSONObject event;
                try{
                    event=new JSONObject(crypto.open(c.getString(2),"payload"));
                    if(!id.equals(event.optString("sessionId"))||c.getLong(0)!=event.optLong("sequence")
                            ||!c.getString(1).equals(event.optString("eventId")))
                        throw new IllegalStateException("核验记录与本机编号不一致");
                }catch(Exception unreadable){
                    out.add(new JSONObject().put("sequence",c.getLong(0)).put("eventId",c.getString(1)).put("localPayloadUnreadable",true));
                    continue;
                }
                if(c.getInt(6)!=0){
                    event.put("localReceiptLookup",true).put("localReceiptResult",c.getString(4)).put("localReceiptReason",c.getString(5));
                    if(c.getInt(6)==LOOKUP_ARCHIVE)event.put("localArchivedReceipt",true);
                }else if(!c.isNull(3)||!c.isNull(4)&&!c.getString(4).isEmpty()){
                    JSONObject response=storedReceipt(event,c.getString(3));
                    if(response!=null)event.put("savedResponse",response);
                    else{
                        event.put("localReceiptUnreadable",true).put("localReceiptResult",c.getString(4)).put("localReceiptReason",c.getString(5));
                    }
                }
                out.add(event);
            }
        }
        return out;
    }
    public long pendingCount(String id){return DatabaseUtils.longForQuery(getReadableDatabase(),"SELECT COUNT(*) FROM events WHERE session_id=? AND confirmed_at IS NULL",new String[]{id});}
    public void receipt(JSONObject event,JSONObject response) throws Exception {
        TerminalProtocol.validateReceipt(event,response);
        ContentValues v=new ContentValues();v.put("response",seal(response.toString(),"response"));v.put("recovery_lookup",0);v.put("response_result",response.optString("result"));v.put("response_reason",response.optString("reason"));
        if(getWritableDatabase().update("events",v,"session_id=? AND sequence=? AND event_id=?",new String[]{event.getString("sessionId"),event.getString("sequence"),event.getString("eventId")})!=1)throw new IllegalStateException("核验回执保存失败，禁止通行");
    }
    public void confirmed(JSONObject event) throws Exception {
        ContentValues v=new ContentValues();v.put("confirmed_at",System.currentTimeMillis());
        if(getWritableDatabase().update("events",v,"session_id=? AND sequence=? AND event_id=? AND recovery_lookup=0 AND response IS NOT NULL",new String[]{event.getString("sessionId"),event.getString("sequence"),event.getString("eventId")})!=1)throw new IllegalStateException("确认回执保存失败");
    }
    // This lock coordinates retention with exports only. Never hold a SQLite
    // transaction across file I/O or wait on an export from the journal actor.
    private final ReentrantReadWriteLock retention=new ReentrantReadWriteLock();
    public void cleanup(long now) {
        if(!retention.writeLock().tryLock())return;
        try{cleanupBatch(now);}
        finally{retention.writeLock().unlock();}
    }
    private void cleanupBatch(long now) {
        long last;
        try{last=Long.parseLong(metadata("last_cleanup","0"));}
        catch(IllegalStateException|NumberFormatException unreadable){last=-1;}
        if(last<0||last>now){
            // Re-establish the retention schedule without expiring records on this pass.
            metadata("last_cleanup",Long.toString(now),true);
            return;
        }
        if(now-last<7L*86400000)return;
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();try {
            JSONObject current;
            try{current=active();}catch(Exception e){throw new IllegalStateException("读取本机会话失败，已保留历史记录",e);}
            String review=current==null?"":metadata("event_review:"+current.optString("sessionId"),"");
            // Spread a long retention pass across sync ticks. Never evict a
            // pending ACK, a lookup in progress, or the active review.
            int removed=db.delete("events","rowid IN (SELECT rowid FROM events WHERE confirmed_at IS NOT NULL AND recovery_lookup=0 AND created_at<=? AND event_id<>? LIMIT 256)",new String[]{Long.toString(now-7L*86400000),review});
            if(removed<256)metadata("last_cleanup",Long.toString(now),true);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    // Durable negative result; scoped to platform, person and immutable photo revision.
    // Keep it across logout, feature reset and receipt retries. A new photo has a new key.
    private String rejectedPhotoKey(String origin,long user,String revision) throws Exception {
        String identity=origin+"\n"+user+"\n"+revision;
        byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder key=new StringBuilder("photo_rejected:");
        for(byte b:digest)key.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        return key.toString();
    }
    public String rejectedPhoto(String origin,long user,String revision) throws Exception {
        return metadata(rejectedPhotoKey(origin,user,revision),"");
    }
    public void rejectPhoto(String origin,long user,String revision,String reason) throws Exception {
        String name=rejectedPhotoKey(origin,user,revision);
        ContentValues values=new ContentValues();values.put("name",name);values.put("value",seal(reason,"metadata:"+name));
        if(getWritableDatabase().insertWithOnConflict("metadata",null,values,SQLiteDatabase.CONFLICT_REPLACE)==-1)throw new IllegalStateException("无法保存照片拒绝结果，请检查本机存储");
    }
    public String metadata(String name,String fallback){try(Cursor c=getReadableDatabase().rawQuery("SELECT value FROM metadata WHERE name=?",new String[]{name})){return c.moveToFirst()?crypto.open(c.getString(0),"metadata:"+name):fallback;}}
    public void metadata(String name,String value,boolean write){
        ContentValues v=new ContentValues();v.put("name",name);v.put("value",seal(value,"metadata:"+name));
        if("library_origin".equals(name)||"library_id".equals(name))clearFacePages();
        if(getWritableDatabase().insertWithOnConflict("metadata",null,v,SQLiteDatabase.CONFLICT_REPLACE)==-1)throw new IllegalStateException("本机状态保存失败");
    }
    private void discardFaceRestore(){
        if(facePages!=null){facePages.discard();facePages=null;}
    }
    @Override public synchronized void close(){discardFaceRestore();super.close();}
    void endFaceRestore(){
        if(facePages!=null){facePages.finish();facePages=null;}
    }
    private void clearFacePages(){
        discardFaceRestore();
        removeFacePages(null,null);
    }
    private void removeFacePages(String where,String[] args){
        SQLiteDatabase db=getWritableDatabase();
        if(!facePagesAvailable)return;
        try{db.delete("face_pages_v1",where,args);}
        catch(android.database.SQLException unusable){
            // Only the disposable cache may be discarded. A failed purge must
            // not turn a user or library deletion into an apparent success.
            db.execSQL("DROP TABLE IF EXISTS face_pages_v1");
            facePagesAvailable=false;
        }
    }
    public void clearFaces(){clearFacePages();getWritableDatabase().delete("faces",null,null);}
    public long faces(){return DatabaseUtils.queryNumEntries(getReadableDatabase(),"faces");}
    private TerminalFacePageCache beginFaceRestore(SQLiteDatabase db){
        if(!facePagesAvailable)return null;
        try(Cursor binding=db.rawQuery("SELECT (SELECT value FROM metadata WHERE name='library_origin'),(SELECT value FROM metadata WHERE name='library_id')",null)){
            if(!binding.moveToFirst()||binding.isNull(0)||binding.isNull(1)
                ||!binding.getString(0).startsWith("enc1:")||!binding.getString(1).startsWith("enc1:"))return null;
            return new TerminalFacePageCache(binding.getString(0),binding.getString(1),new TerminalFacePageCache.Storage(){
                private int written;
                public byte[] read(int page){
                    try(Cursor c=db.rawQuery("SELECT sealed FROM face_pages_v1 WHERE slot=? AND page=? AND length(sealed)<=18000",
                            new String[]{String.valueOf(page%TerminalFacePageCache.SLOTS),String.valueOf(page)})){
                        return c.moveToFirst()?c.getBlob(0):null;
                    }
                }
                public void write(int page,byte[] sealed){
                    // Keep space available for the durable journal on small devices.
                    if(written++%32==0&&new java.io.File(db.getPath()).getUsableSpace()<256L*1024*1024)
                        throw new IllegalStateException("存储空间不足，跳过加载缓存");
                    ContentValues v=new ContentValues();
                    v.put("slot",page%TerminalFacePageCache.SLOTS);v.put("page",page);v.put("sealed",sealed);
                    if(db.insertWithOnConflict("face_pages_v1",null,v,SQLiteDatabase.CONFLICT_REPLACE)==-1)
                        throw new IllegalStateException("无法写入加载缓存");
                }
                public byte[] encrypt(byte[] plain,String field){return crypto.encrypt(plain,field);}
                public byte[] decrypt(byte[] sealed,String field){return crypto.decrypt(sealed,field);}
            });
        }catch(RuntimeException|java.security.NoSuchAlgorithmException unavailable){return null;}
    }
    public Cursor faceBatch(int afterId,int limit){
        if(afterId<0||limit<1||limit>128)throw new IllegalArgumentException("无效的人员加载批次");
        SQLiteDatabase db=getReadableDatabase();
        if(afterId==0){discardFaceRestore();facePages=beginFaceRestore(db);}
        final TerminalFacePageCache pages=facePages;
        return new android.database.CursorWrapper(db.rawQuery("SELECT local_id,feature,user_id,target_hash FROM faces WHERE local_id>? ORDER BY local_id LIMIT ?",new String[]{String.valueOf(afterId),String.valueOf(limit)})){
            @Override public byte[] getBlob(int column){
                if(column!=1)return super.getBlob(column);
                if(pages==null)return crypto.decrypt(super.getBlob(1),"feature:"+getLong(2)+":"+getString(3));
                return pages.feature(getInt(0),getLong(2),getString(3),super.getBlob(1));
            }
        };
    }
    public int faceId(long user){try(Cursor c=getReadableDatabase().rawQuery("SELECT local_id FROM faces WHERE user_id=?",new String[]{Long.toString(user)})){return c.moveToFirst()?c.getInt(0):0;}}
    public long userForFace(int id){try(Cursor c=getReadableDatabase().rawQuery("SELECT user_id FROM faces WHERE local_id=?",new String[]{Integer.toString(id)})){return c.moveToFirst()?c.getLong(0):0;}}
    public int saveFace(long user,String hash,byte[] feature){
        ContentValues v=new ContentValues();v.put("user_id",user);v.put("target_hash",hash);v.put("feature",encrypt(feature,"feature:"+user+":"+hash));
        discardFaceRestore();
        int id=faceId(user);if(id==0){long next=getWritableDatabase().insertOrThrow("faces",null,v);if(next>Integer.MAX_VALUE)throw new IllegalStateException("本地人脸编号达到上限");return (int)next;}
        removeFacePage(id);
        getWritableDatabase().update("faces",v,"local_id=?",new String[]{Integer.toString(id)});return id;
    }
    private static final String BACKUP_QUERY="SELECT sequence,event_id,payload,response,confirmed_at,created_at,recovery_lookup,response_result,response_reason FROM events WHERE session_id=?";
    interface BackupPage { void accept(JSONObject page)throws Exception; }
    int backupPages(String origin,String fingerprint,String expectedSession,boolean pendingOnly,BackupPage consumer)throws Exception {
        retention.readLock().lock();
        try{return exportPages(origin,fingerprint,expectedSession,pendingOnly,consumer);}
        finally{retention.readLock().unlock();}
    }
    private int exportPages(String origin,String fingerprint,String expectedSession,boolean pendingOnly,BackupPage consumer)throws Exception {
        JSONObject active=active();
        if(active==null||!expectedSession.equals(active.optString("sessionId")))throw new IllegalStateException("请先登录原账号后备份记录");
        if(!TerminalEndpointPolicy.samePlatform(origin,active.optString("origin"))||!fingerprint.equals(active.optString("fingerprint")))throw new IllegalStateException("设备或平台不一致");
        final long limit=active.getLong("lastSequence"),created=System.currentTimeMillis();
        // Old retention passes can leave gaps. Count actual rows, not sequence
        // numbers. Pending-only exports intentionally follow live acknowledgements.
        long expectedRows=pendingOnly?0:DatabaseUtils.longForQuery(getReadableDatabase(),
            "SELECT COUNT(*) FROM events WHERE session_id=? AND sequence<=?",new String[]{expectedSession,Long.toString(limit)});
        String pendingReview=metadata("event_review:"+expectedSession,"");
        // Read an unpresented result by its unique ID, even if already acknowledged.
        boolean reviewOnly=pendingOnly&&!pendingReview.isEmpty();
        long after=0,scannedRows=0;
        int totalIncomplete=0,totalRows=0;
        do{
            int incomplete=0,scanned=0;
            org.json.JSONArray rows=new org.json.JSONArray();
            String sql=reviewOnly?BACKUP_QUERY+" AND event_id=? AND sequence<=? LIMIT 1":
                BACKUP_QUERY+(pendingOnly?" AND confirmed_at IS NULL AND event_id<>?":"")+" AND sequence>? AND sequence<=? ORDER BY sequence LIMIT 32";
            String[] args=reviewOnly?new String[]{expectedSession,pendingReview,Long.toString(limit)}:
                pendingOnly?new String[]{expectedSession,pendingReview,Long.toString(after),Long.toString(limit)}:
                new String[]{expectedSession,Long.toString(after),Long.toString(limit)};
            try(Cursor c=getReadableDatabase().rawQuery(sql,args)){
                while(c.moveToNext()){
                    scanned++;
                    if(!reviewOnly)after=c.getLong(0);
                    String payload=readEventJSON(c.getString(2),"payload");
                    if(payload==null){incomplete++;continue;}
                    String response=c.isNull(3)?null:readEventJSON(c.getString(3),"response");
                    if(!c.isNull(3)&&response==null)incomplete++;
                    JSONObject row=new JSONObject().put("sequence",c.getLong(0)).put("eventId",c.getString(1)).put("payload",payload)
                        .put("response",response==null?JSONObject.NULL:response).put("confirmedAt",c.isNull(4)?JSONObject.NULL:c.getLong(4))
                        .put("createdAt",c.getLong(5)).put("hadReceipt",!c.isNull(3)||c.getInt(6)!=0)
                        .put("receiptResult",c.getString(7)).put("receiptReason",c.getString(8));
                    if(c.getInt(6)==LOOKUP_ARCHIVE)row.put("archivedConfirmed",true);
                    if(c.getString(1).equals(pendingReview))row.put("reviewPending",true);
                    rows.put(row);
                }
            }
            scannedRows+=scanned;
            totalRows+=rows.length();totalIncomplete+=incomplete;
            if(scanned>0||(after==0&&!reviewOnly)){
                consumer.accept(new JSONObject().put("format",1).put("origin",active.getString("origin")).put("fingerprint",fingerprint)
                    .put("sessionId",expectedSession).put("createdAt",created).put("events",rows).put("incompleteRecords",incomplete));
            }
            if(!reviewOnly&&scanned<32)break;
            reviewOnly=false;
        }while(after<limit);
        if(!pendingOnly&&scannedRows!=expectedRows)throw new IllegalStateException("备份期间记录数量已变更，请保留本机记录并重新备份");
        if(totalRows==0&&totalIncomplete>0)throw new IllegalStateException("当前会话没有可导出的记录，请保留本机数据并联系管理员");
        JSONObject current=active();
        if(current==null||!expectedSession.equals(current.optString("sessionId"))||current.getLong("lastSequence")<limit
            ||active.getLong("generation")!=current.getLong("generation")||!active.getString("sessionToken").equals(current.optString("sessionToken"))
            ||!fingerprint.equals(current.optString("fingerprint"))||!TerminalEndpointPolicy.samePlatform(origin,current.optString("origin")))
            throw new IllegalStateException("会话已变更，请重新备份");
        return totalIncomplete;
    }
    int backupTo(java.io.OutputStream out,char[] password,String origin,String fingerprint,String session,boolean pendingOnly)throws Exception {
        TerminalBackupCrypto.Writer writer=new TerminalBackupCrypto.Writer(out,password);
        int incomplete=backupPages(origin,fingerprint,session,pendingOnly,page->writer.write(page.toString().getBytes("UTF-8")));
        writer.finish();
        return incomplete;
    }
    // Validate through the authenticated end marker before applying any record. Only ciphertext
    // is staged in private cache. Keep write locks short and allow idempotent retries on interruption.
    int[] restoreFrom(java.io.InputStream source,char[] password,String origin,String fingerprint,String session,java.io.File cache)throws Exception {
        java.io.File copy=java.io.File.createTempFile("ykt-records-",".tmp",cache);
        int[] counts={0,0};
        try{
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(copy)){
                byte[] buffer=new byte[32768];int n;
                while((n=source.read(buffer))!=-1){
                    if(copy.getUsableSpace()<64L*1024*1024)throw new java.io.IOException("手机剩余空间不足，无法验证备份");
                    out.write(buffer,0,n);
                }
            }
            try(java.io.FileInputStream in=new java.io.FileInputStream(copy)){
                TerminalBackupCrypto.read(in,password,plain->{
                    JSONObject page=new JSONObject(new String(plain,"UTF-8"));
                    if(!session.equals(page.optString("sessionId")))throw new IllegalStateException("请使用原会话的备份");
                    page.getJSONArray("events");
                });
            }
            try(java.io.FileInputStream in=new java.io.FileInputStream(copy)){
                TerminalBackupCrypto.read(in,password,plain->{
                    JSONObject page=new JSONObject(new String(plain,"UTF-8"));
                    counts[0]+=restoreRecords(page,origin,fingerprint);
                    counts[1]+=page.optInt("incompleteRecords",0);
                });
            }
            return counts;
        }catch(Exception e){
            if(counts[0]>0)throw new IllegalStateException("已合并 "+counts[0]+" 条记录，其余记录未完成。请保留备份，核对后重试",e);
            throw e;
        }finally{if(!copy.delete())copy.deleteOnExit();}
    }
    private String readEventJSON(String sealed,String field){
        try{
            String plain=crypto.open(sealed,field);
            new JSONObject(plain);
            return plain;
        }catch(IllegalStateException|org.json.JSONException unreadable){return null;}
    }
    private static boolean matchesBackup(String original,String payload) throws Exception {
        if(original.equals(payload))return true;
        JSONObject current=new JSONObject(original);
        // An archive taken before the refusal has the exact original request.
        // Keep the newer fact in the journal, rejecting every other difference.
        return current.remove("verifyFailure")!=null&&current.toString().equals(payload);
    }
    public int restoreRecords(JSONObject archive,String origin,String fingerprint)throws Exception {
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try{
            JSONObject active=active();
            if(active==null)throw new IllegalStateException("请先登录原账号；本功能不恢复卸载后丢失的会话");
            String id=active.getString("sessionId");
            if(archive.optInt("format")!=1||!TerminalEndpointPolicy.samePlatform(origin,archive.optString("origin"))||!fingerprint.equals(archive.optString("fingerprint"))||
                !id.equals(archive.optString("sessionId"))||!TerminalEndpointPolicy.samePlatform(origin,active.optString("origin"))||!fingerprint.equals(active.optString("fingerprint")))
                throw new IllegalStateException("备份必须属于本设备、本平台及当前会话");
            org.json.JSONArray rows=archive.getJSONArray("events");
            int restored=0;
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                String payload=row.getString("payload"),eventId=row.getString("eventId");
                JSONObject event=new JSONObject(payload);
                long seq=row.getLong("sequence");
                if(seq<1||seq>active.getLong("lastSequence")||!id.equals(event.optString("sessionId"))||
                    seq!=event.optLong("sequence")||!eventId.equals(event.optString("eventId"))||
                    !fingerprint.equals(event.optString("fingerprint"))||active.getLong("generation")!=event.optLong("generation")||
                    !active.getString("sessionToken").equals(event.optString("sessionToken")))
                    throw new IllegalStateException("备份记录与原设备会话不匹配，未恢复任何记录");
                JSONObject backupReceipt=row.isNull("response")?null:new JSONObject(row.getString("response"));
                if(backupReceipt!=null)TerminalProtocol.validateReceipt(event,backupReceipt);
                boolean knownReceipt=backupReceipt!=null||!row.isNull("confirmedAt")||row.optBoolean("hadReceipt");
                boolean archived=(!row.isNull("confirmedAt")||row.optBoolean("archivedConfirmed"))&&!row.optBoolean("reviewPending");
                String backupResult=backupReceipt!=null?backupReceipt.optString("result"):row.optString("receiptResult");
                String backupReason=backupReceipt!=null?backupReceipt.optString("reason"):row.optString("receiptReason");
                String[] rowKey={id,Long.toString(seq)};
                try(Cursor existing=db.rawQuery("SELECT event_id,payload,response,response_result,response_reason,confirmed_at,recovery_lookup FROM events WHERE session_id=? AND sequence=?",rowKey)){
                    if(existing.moveToFirst()){
                        String original=readEventJSON(existing.getString(1),"payload");
                        if(!eventId.equals(existing.getString(0))||(original!=null&&!matchesBackup(original,payload)))
                            throw new IllegalStateException("备份与现有记录冲突，未覆盖原记录");
                        boolean hadReceipt=!existing.isNull(2)||!existing.isNull(5)||(!existing.isNull(3)&&!existing.getString(3).isEmpty());
                        if(original!=null&&(existing.getInt(6)!=0||!hadReceipt||storedReceipt(event,existing.getString(2))!=null))continue;
                        archiveDamagedRecord(db,existing,id,seq,eventId);
                        ContentValues repair=new ContentValues();
                        repair.put("payload",seal(original!=null?original:payload,"payload"));
                        repair.putNull("response");repair.putNull("confirmed_at");
                        String priorResult=existing.isNull(3)?"":existing.getString(3);
                        String priorReason=existing.isNull(4)?"":existing.getString(4);
                        if((!priorResult.isEmpty()&&!backupResult.isEmpty()&&!priorResult.equals(backupResult))||
                            (!priorReason.isEmpty()&&!backupReason.isEmpty()&&!priorReason.equals(backupReason)))
                            throw new IllegalStateException("原回执与备份结果不一致，未恢复任何记录");
                        repair.put("response_result",priorResult.isEmpty()?backupResult:priorResult);
                        repair.put("response_reason",priorReason.isEmpty()?backupReason:priorReason);
                        boolean lookup=knownReceipt||hadReceipt||existing.getInt(6)!=0;
                        boolean confirmedBeforeRepair=!existing.isNull(5)||existing.getInt(6)==LOOKUP_ARCHIVE;
                        repair.put("recovery_lookup",!lookup?0:confirmedBeforeRepair?LOOKUP_ARCHIVE:LOOKUP_RECEIPT);
                        if(db.update("events",repair,"session_id=? AND sequence=?",rowKey)!=1)
                            throw new IllegalStateException("原记录已变更，未恢复任何记录");
                        restored++;
                        continue;
                    }
                }
                ContentValues v=new ContentValues();v.put("session_id",id);v.put("sequence",seq);v.put("event_id",eventId);
                v.put("payload",seal(payload,"payload"));v.put("created_at",row.getLong("createdAt"));
                // If a platform receipt ever existed, lookup can only reconcile the original decision.
                if(knownReceipt){
                    v.put("recovery_lookup",archived?LOOKUP_ARCHIVE:LOOKUP_RECEIPT);
                    v.put("response_result",backupResult);v.put("response_reason",backupReason);
                    if(backupReceipt!=null)v.put("response",seal(backupReceipt.toString(),"response"));
                }
                db.insertOrThrow("events",null,v);
                restored++;
            }
            db.setTransactionSuccessful();
            return restored;
        }finally{db.endTransaction();}
    }
    private void archiveDamagedRecord(SQLiteDatabase db,Cursor current,String session,long sequence,String eventId) throws Exception {
        JSONObject original=new JSONObject().put("payload",current.getString(1)).put("response",current.getString(2))
            .put("result",current.getString(3)).put("reason",current.getString(4))
            .put("confirmedAt",current.isNull(5)?JSONObject.NULL:current.getLong(5)).put("recoveryLookup",current.getInt(6));
        ContentValues row=new ContentValues();row.put("session_id",session);row.put("sequence",sequence);row.put("event_id",eventId);
        row.put("original",seal(original.toString(),"event-recovery:"+eventId));row.put("repaired_at",System.currentTimeMillis());
        db.insertOrThrow("event_recovery_archive",null,row);
    }
    public JSONObject dashboard(String sessionID) throws Exception {
        java.util.Calendar day=java.util.Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai"));
        day.set(java.util.Calendar.HOUR_OF_DAY,0);day.set(java.util.Calendar.MINUTE,0);day.set(java.util.Calendar.SECOND,0);day.set(java.util.Calendar.MILLISECOND,0);
        JSONObject data=new JSONObject().put("localFaces",faces()).put("pending",pendingCount(sessionID));
        long today=0,passed=0,awaiting=0,notEffective=0,denied=0;
        java.util.HashSet<Long> pendingPeople=new java.util.HashSet<>();
        try(Cursor c=getReadableDatabase().rawQuery("SELECT payload,response,recovery_lookup FROM events WHERE session_id=? AND created_at>=?",new String[]{sessionID,Long.toString(day.getTimeInMillis())})){
            while(c.moveToNext()){
                today++;
                if(c.getInt(2)!=0||c.isNull(1)){awaiting++;continue;}
                JSONObject event=storedEvent(c.getString(0));
                JSONObject reply=storedReceipt(event,c.getString(1));
                if(reply==null){awaiting++;continue;}
                if("PASS".equals(reply.optString("result")))passed++;
                else if(notEffective(reply.optString("reason"))){
                    notEffective++;
                    long user=event.optLong("userId");
                    if(user>0)pendingPeople.add(user);
                }else denied++;
            }
        }
        data.put("today",today).put("passed",passed).put("awaiting",awaiting).put("notEffective",notEffective)
            .put("denied",denied).put("notEffectivePeople",pendingPeople.size());
        java.util.HashSet<String> shownPending=new java.util.HashSet<>();
        org.json.JSONArray items=new org.json.JSONArray();
        SimpleDateFormat format=new SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA);format.setTimeZone(day.getTimeZone());
        try(Cursor c=getReadableDatabase().rawQuery("SELECT payload,response,confirmed_at,created_at,recovery_lookup FROM events WHERE session_id=? ORDER BY sequence DESC",new String[]{sessionID})){
            while(items.length()<20 && c.moveToNext()){
                boolean needsLookup=c.getInt(4)!=0;
                JSONObject row=new JSONObject().put("time",format.format(new Date(c.getLong(3)))).put("confirmed",false);
                if(needsLookup)row.put("text","等待核对原平台回执");
                else if(c.isNull(1))row.put("text","等待平台处理 / 补传");
                else {
                    JSONObject event=storedEvent(c.getString(0)),reply=storedReceipt(event,c.getString(1));
                    if(reply==null){
                        items.put(row.put("text","本机记录暂不可读，请联系管理员核对"));
                        continue;
                    }
                    String reason=reply.optString("reason");long user=event.optLong("userId");
                    String dayKey=Long.toString((c.getLong(3)+8L*60*60*1000)/(24L*60*60*1000));
                    if(user>0 && !c.isNull(2) && notEffective(reason) && !shownPending.add(dayKey+":"+user))continue;
                    row.put("confirmed",!c.isNull(2)).put("pass","PASS".equals(reply.optString("result")))
                        .put("title",TerminalResultType.title(TerminalResultType.of(reply.optString("result"),reason,false)));
                    row.put("text","PASS".equals(reply.optString("result"))?"平台记录：核验通过":TerminalDecisionText.describe(event.optLong("userId")>0,reply.optString("reason"),reply.optString("displayText","未放行")));
                }
                items.put(row);
            }
        }
        return data.put("items",items);
    }
    private static boolean notEffective(String reason){
        return "NOT_EFFECTIVE".equals(reason)||"NOT_YET_EFFECTIVE".equals(reason);
    }
    private JSONObject storedEvent(String sealed){
        try{return new JSONObject(crypto.open(sealed,"payload"));}
        catch(IllegalStateException|org.json.JSONException unreadable){return null;}
    }
    private JSONObject storedReceipt(JSONObject event,String sealed){
        if(event==null||sealed==null)return null;
        try{
            JSONObject reply=new JSONObject(crypto.open(sealed,"response"));
            TerminalProtocol.validateReceipt(event,reply);
            String result=reply.optString("result");
            return "PASS".equals(result)||"DENY".equals(result)||"DENIED".equals(result)?reply:null;
        }catch(Exception unreadable){return null;}
    }
    public byte[] faceFeature(long user,String hash){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT feature FROM faces WHERE user_id=? AND target_hash=?",new String[]{Long.toString(user),hash})){
            return c.moveToFirst()?crypto.decrypt(c.getBlob(0),"feature:"+user+":"+hash):null;
        }
    }
    private void removeFacePage(int id){
        if(!facePagesAvailable||id<=0)return;
        int page=TerminalFacePageCache.pageFor(id);
        removeFacePages("slot=? AND page=?",new String[]{String.valueOf(page%TerminalFacePageCache.SLOTS),String.valueOf(page)});
    }
    public void deleteFace(long user){
        discardFaceRestore();
        removeFacePage(faceId(user));
        getWritableDatabase().delete("faces","user_id=?",new String[]{Long.toString(user)});
    }
}
