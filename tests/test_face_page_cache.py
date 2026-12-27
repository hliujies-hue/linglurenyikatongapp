"""Run the shipping restore/cache/envelope logic in isolation and inspect the actual SQLite plans."""
from pathlib import Path
import re
import sqlite3
import subprocess
import tempfile
from time import perf_counter

src = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
store = (src / "TerminalStore.java").read_text(encoding="utf-8")
size = 200_000


def sql(prefix):
    return re.search(r'"(' + re.escape(prefix) + r'[^"]+)"', store).group(1)


with sqlite3.connect(":memory:") as db:
    db.execute(sql("CREATE TABLE faces"))
    db.execute(sql("CREATE TABLE IF NOT EXISTS face_pages_v1"))
    db.execute("""WITH RECURSIVE seq(i) AS (VALUES(1) UNION ALL SELECT i+1 FROM seq WHERE i<?)
                  INSERT INTO faces(user_id,target_hash,feature) SELECT i,'v-'||i,zeroblob(541) FROM seq""", (size,))
    rows = sql("SELECT local_id,feature,user_id,target_hash FROM faces")
    page = sql("SELECT sealed FROM face_pages_v1")
    db.execute("INSERT INTO face_pages_v1 VALUES(0,0,zeroblob(17437))")
    assert db.execute(page, (0, 0)).fetchone() and db.execute(page, (0, 6250)).fetchone() is None
    for select in (rows, page):
        plan = db.execute("EXPLAIN QUERY PLAN " + select, (0, 128)).fetchall()
        assert len(plan) == 1 and "SEARCH" in plan[0][3] and "INTEGER PRIMARY KEY" in plan[0][3], plan
        print("SQL", plan[0][3])
    start = perf_counter()
    after = queries = 0
    while after < size:
        data = db.execute(rows, (after, 128)).fetchall()
        assert len(data) == min(128, size - after)
        for record in data:
            after += 1
            assert record[0] == after and len(record[1]) == 541
        queries += 1
    print(f"SQLite {after} rows, {queries} keyset batches, {(perf_counter()-start)*1000:.1f} ms")
    db.execute("DELETE FROM faces WHERE local_id=2")
    assert [row[0] for row in db.execute(rows, (0, 2))] == [1, 3]
db.close()

harness = r"""
package com.lingluren.yikatong.terminal;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import javax.crypto.*;

class PageTest implements TerminalFacePageCache.Storage {
    final SecretKey key;
    int sourceCalls, pageReads, pageOpens, pageWrites;
    boolean failRead,failWrite;
    long ticks;
    final byte[][] sealed=new byte[TerminalFacePageCache.SLOTS][];
    final int[] pages=new int[sealed.length];
    PageTest() throws Exception{
        KeyGenerator gen=KeyGenerator.getInstance("AES");gen.init(256);key=gen.generateKey();
    }
    public byte[] read(int page){
        pageReads++;
        if(failRead)throw new IllegalStateException("optional read");
        int slot=page%sealed.length;
        return pages[slot]==page?sealed[slot]:null;
    }
    public void write(int page,byte[] value){
        if(failWrite)throw new IllegalStateException("optional write");
        pageWrites++;
        int slot=page%sealed.length;
        pages[slot]=page;sealed[slot]=value;
    }
    public byte[] encrypt(byte[] value,String field){
        try{return TerminalStorageEnvelope.encrypt(key,value,field);}
        catch(Exception e){throw new AssertionError(e);}
    }
    public byte[] decrypt(byte[] value,String field){
        if(field.startsWith("feature:")){sourceCalls++;ticks+=13;}
        else{pageOpens++;ticks+=13;}
        try{return TerminalStorageEnvelope.decrypt(key,value,field);}
        catch(Exception e){throw new IllegalStateException("bad envelope",e);}
    }
    static byte[] plain(int id){return ByteBuffer.allocate(512).putInt(id).array();}
    static String aad(int id){return "feature:"+id+":v-"+id;}
    byte[] row(int id){return encrypt(plain(id),aad(id));}
    TerminalFacePageCache open()throws Exception{return new TerminalFacePageCache("platform","library",this);}
    static void rejects(Runnable op){
        try{op.run();throw new AssertionError("corrupt source accepted");}
        catch(IllegalStateException expected){}
    }
    void boundaries()throws Exception{
        byte[][] rows=new byte[34][];
        TerminalFacePageCache first=open();
        for(int i=1;i<=33;i++){
            rows[i]=row(i);
            assert Arrays.equals(first.feature(i,i,"v-"+i,rows[i]),plain(i));
            assert sourceCalls==i : "cold restore read ahead";
            assert pageReads==1+(i-1)/32 : "repeated read within page";
        }
        first.finish();
        assert pageWrites==1 : "sparse tail should not consume disk";
        rejects(()->first.feature(1,1,"v-1",rows[1]));
        TerminalFacePageCache hot=open();
        int before=sourceCalls;
        Arrays.fill(hot.feature(1,1,"v-1",rows[1]),(byte)1);
        assert Arrays.equals(hot.feature(1,1,"v-1",rows[1]),plain(1)) && sourceCalls==before;
        byte[] bad=rows[1].clone();bad[bad.length-1]^=1;
        rejects(()->hot.feature(1,1,"v-1",bad));
        rejects(()->hot.feature(1,9,"v-1",rows[1]));
        rejects(()->hot.feature(1,1,"v-2",rows[1]));
        assert Arrays.equals(hot.feature(2,1,"v-1",rows[1]),plain(1));
        assert sourceCalls==before+4 : "local id/user/target/ciphertext binding";
        assert Arrays.equals(hot.feature(1,1,"v-1",encrypt(plain(900),aad(1))),plain(900));
        hot.discard();
        for(TerminalFacePageCache other:new TerminalFacePageCache[]{
            new TerminalFacePageCache("new","library",this),new TerminalFacePageCache("platform","new",this)}){
            before=sourceCalls;
            assert Arrays.equals(other.feature(1,1,"v-1",rows[1]),plain(1));
            assert sourceCalls==before+1;
            other.finish();
        }
        sealed[0][23]^=1;
        TerminalFacePageCache corrupt=open();
        before=sourceCalls;
        for(int i=1;i<=4;i++)assert Arrays.equals(corrupt.feature(i,i,"v-"+i,rows[i]),plain(i));
        assert sourceCalls==before+4;
        failWrite=true;corrupt.finish();
        failRead=true;
        TerminalFacePageCache unavailable=open();
        for(int i=1;i<=33;i++)assert Arrays.equals(unavailable.feature(i,i,"v-"+i,rows[i]),plain(i));
        unavailable.finish();
        System.out.println("PASS owner, library, id, user, revision, full ciphertext, invalidation, tamper and cache I/O");
    }
    void run(FileInputStream file,int n,boolean warm)throws Exception{
        TerminalFacePageCache cache=open();
        sourceCalls=pageReads=pageOpens=pageWrites=0;ticks=0;
        TerminalIndexRestore restore=new TerminalIndexRestore(n,512);
        int[] counts=new int[3];
        long start=System.nanoTime();
        try(DataInputStream input=new DataInputStream(new BufferedInputStream(file))){
            while(!restore.done()){
                int decrypted=sourceCalls;
                restore.step((id,limit)->new TerminalIndexRestore.Rows(){
                    int index=id;
                    public boolean next(){return ++index<=n;}
                    public int id(){return index;}
                    public byte[] feature(){
                        byte[] value=new byte[541];
                        try{input.readFully(value);}catch(IOException e){throw new UncheckedIOException(e);}
                        return cache.feature(index,index,"v-"+index,value);
                    }
                    public void close(){counts[1]++;}
                },(id,value)->{
                    assert id==++counts[0] && Arrays.equals(value,plain(id));
                    return 0;
                },()->ticks,128,40);
                counts[2]=Math.max(counts[2],sourceCalls-decrypted);
                assert sourceCalls-decrypted<=4 : "page miss ignored time slice";
            }
            assert input.read()==-1;
        }
        cache.finish();
        int groups=n/TerminalFacePageCache.ROWS;
        assert counts[0]==n && pageReads==groups && sourceCalls==(warm?0:n);
        assert pageWrites==(warm?0:groups) && pageOpens==(warm?groups:0);
        System.out.printf(Locale.ROOT,
            "%s rows=%d reads=%d rowDecrypt=%d pageDecrypt=%d pageWrites=%d slices=%d maxColdRowsPerSlice=%d elapsedMs=%.1f%n",
            warm?"warm":"cold",n,pageReads,sourceCalls,pageOpens,pageWrites,counts[1],counts[2],(System.nanoTime()-start)/1e6);
    }
    public static void main(String[] args)throws Exception{
        new PageTest().boundaries();
        PageTest test=new PageTest();
        int n=200000;
        try(BufferedOutputStream out=new BufferedOutputStream(new FileOutputStream(args[0]))){
            for(int i=1;i<=n;i++)out.write(test.row(i));
        }
        test.run(new FileInputStream(args[0]),n,false);
        test.run(new FileInputStream(args[0]),n,true);
    }
}
"""
with tempfile.TemporaryDirectory(prefix="ykt-page-") as tmp:
    java = Path(tmp) / "PageTest.java"
    java.write_text(harness, encoding="utf-8")
    sources = [src / ("Terminal"+part+".java") for part in ("FacePageCache","StorageEnvelope","IndexRestore","SdkContract")]
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp, *sources, java], check=True, timeout=45)
    subprocess.run(["java", "-Xmx256m", "-ea", "-cp", tmp, "com.lingluren.yikatong.terminal.PageTest",
                    str(Path(tmp)/"synthetic.bin")], check=True, timeout=150)
