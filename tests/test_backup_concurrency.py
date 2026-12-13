"""Run the production Java export/retention lock and encryption with a synthetic cursor."""
from pathlib import Path
import subprocess
import tempfile

terminal = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
source = (terminal / "TerminalStore.java").read_text(encoding="utf-8")
methods = (
    source[source.index("    private final ReentrantReadWriteLock retention"):source.index("    private void cleanupBatch(")]
    + source[source.index("    private static final String BACKUP_QUERY"):source.index("    // Validate through the authenticated")]
)
harness = r"""
package com.lingluren.yikatong.terminal;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;

class BackupConcurrency {
    static final int LOOKUP_ARCHIVE=2;
    static class JSONObject extends HashMap<String,Object>{
        static final Object NULL=new Object();
        public JSONObject put(String k,Object v){super.put(k,v);return this;}
        String optString(String k){return (String)getOrDefault(k,"");}
        String getString(String k){return (String)get(k);}
        long getLong(String k){return ((Number)get(k)).longValue();}
    }
    static class org {static class json {
        static class JSONArray extends ArrayList<JSONObject>{
            void put(JSONObject value){add(value);}
            int length(){return size();}
        }
    }}
    static class Cursor implements AutoCloseable {
        final Iterator<Long> rows;
        long n;
        Cursor(List<Long> page){rows=page.iterator();}
        boolean moveToNext(){if(!rows.hasNext())return false;n=rows.next();return true;}
        long getLong(int col){return n;}
        String getString(int col){return col==1?"id-"+n:"body";}
        boolean isNull(int col){return col==3;}
        int getInt(int col){return 0;}
        public void close(){}
    }
    final NavigableSet<Long> rows=new ConcurrentSkipListSet<>();
    long last=67,cleanupCalls;
    BackupConcurrency(){for(long n=1;n<=last;n++)if(n!=2)rows.add(n);}
    BackupConcurrency getReadableDatabase(){return this;}
    static class DatabaseUtils {
        static long longForQuery(BackupConcurrency db,String sql,String[] args){
            return db.rows.headSet(Long.parseLong(args[1]),true).size();
        }
    }
    Cursor rawQuery(String sql,String[] args){
        long after=Long.parseLong(args[1]),limit=Long.parseLong(args[2]);
        return new Cursor(rows.subSet(after,false,limit,true).stream().limit(32).toList());
    }
    String readEventJSON(String value,String key){return value;}
    String metadata(String name,String value){return value;}
    JSONObject active(){return new JSONObject().put("sessionId","s").put("origin","https://example.com")
        .put("fingerprint","fp").put("lastSequence",last).put("sessionToken","t").put("generation",1);}
    void cleanupBatch(long now){cleanupCalls++;rows.clear();}
    __METHODS__
    static void check(boolean good,String reason){if(!good)throw new AssertionError(reason);}
    public static void main(String[] args)throws Exception{
        BackupConcurrency db=new BackupConcurrency();
        ExecutorService actor=Executors.newSingleThreadExecutor();
        try{
            List<Long> seen=new ArrayList<>();
            db.backupPages("https://example.com","fp","s",false,page->{
                for(JSONObject row:(org.json.JSONArray)page.get("events"))seen.add(row.getLong("sequence"));
                if(seen.size()==32){
                    actor.submit(()->{db.cleanup(1);db.rows.add(++db.last);}).get(2,TimeUnit.SECONDS);
                    check(db.cleanupCalls==0&&db.rows.contains(68L),"cleanup raced export or blocked journal");
                }
            });
            check(seen.equals(new ArrayList<>(db.rows.headSet(67L,true))),"missing or repeated rows, or leaked new event");
            db.cleanup(2);
            check(db.cleanupCalls==1,"success did not release retention");
        }finally{actor.shutdownNow();}

        BackupConcurrency changed=new BackupConcurrency();
        char[] password="fixture-passphrase".toCharArray();
        ByteArrayOutputStream out=new ByteArrayOutputStream(){
            @Override public synchronized void write(byte[] b,int pos,int len){
                super.write(b,pos,len);
                if(len>32)changed.rows.remove(67L); // Forced deletion outside normal retention.
            }
        };
        try{
            changed.backupTo(out,password,"https://example.com","fp","s",false);
            throw new AssertionError("missing row accepted");
        }catch(IllegalStateException expected){check(expected.getMessage().contains("数量已变更"),"wrong validation");}
        try{
            TerminalBackupCrypto.read(new ByteArrayInputStream(out.toByteArray()),password,part->{});
            throw new AssertionError("incomplete archive got an authenticated EOF");
        }catch(EOFException expected){}
        changed.cleanup(3);
        check(changed.cleanupCalls==1,"failure did not release retention");
        System.out.println("PASS: nonblocking cleanup deferral, bounded snapshot, missing row rejects encrypted EOF, lock released");
    }
}
"""
with tempfile.TemporaryDirectory() as work:
    java = Path(work) / "BackupConcurrency.java"
    java.write_text(harness.replace("__METHODS__", methods), encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", work, str(java), str(terminal / "TerminalBackupCrypto.java"),
                    str(terminal / "TerminalEndpointPolicy.java")], check=True)
    subprocess.run(["java", "-cp", work, "com.lingluren.yikatong.terminal.BackupConcurrency"], check=True, timeout=20)
