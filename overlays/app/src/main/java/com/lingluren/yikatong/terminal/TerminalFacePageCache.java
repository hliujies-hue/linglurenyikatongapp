package com.lingluren.yikatong.terminal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * One restore pass, one bounded page. Only a row obtained from the current
 * faces cursor can request a feature. No IDs are enumerated from the cache.
 * All page and row encryption uses the same installation-bound storage API.
 */
final class TerminalFacePageCache {
    static final int ROWS=32;
    static final int SLOTS=6250; // At most 200,000 templates, about 104 MiB of sealed payloads.
    private static final int FEATURE=TerminalSdkContract.FEATURE_BYTES;
    private static final int DIGEST=32;
    private static final int ENTRY=DIGEST+FEATURE;
    private static final int PAGE=ROWS*ENTRY;
    interface Storage {
        byte[] read(int page);
        void write(int page,byte[] sealed);
        byte[] encrypt(byte[] plain,String field);
        byte[] decrypt(byte[] sealed,String field);
    }
    private final Storage storage;
    private final MessageDigest digest;
    private final String prefix;
    private final ByteBuffer key=ByteBuffer.allocate(20);
    private int page=-1,seen;
    private byte[] buffer;
    private boolean dirty,readOnly,closed;

    TerminalFacePageCache(String sealedOrigin,String sealedLibrary,Storage storage) throws NoSuchAlgorithmException {
        this.storage=storage;
        digest=MessageDigest.getInstance("SHA-256");
        // Exact authenticated metadata ciphertexts, including IV and tag. A
        // rebind or key change causes a miss without two Keystore calls per slice.
        digest.update(sealedOrigin.getBytes(StandardCharsets.UTF_8));
        digest.update((byte)0);
        byte[] owner=digest.digest(sealedLibrary.getBytes(StandardCharsets.UTF_8));
        StringBuilder name=new StringBuilder("face-page/v1/");
        for(byte b:owner)name.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
        prefix=name.append('/').toString();
    }

    static int pageFor(int id){return (id-1)/ROWS;}

    // A cancelled or interrupted cursor cannot populate a subsequent library.
    synchronized void discard(){
        closed=true;
        if(buffer!=null)Arrays.fill(buffer,(byte)0);
        buffer=null;
    }

    synchronized void finish(){
        try{flush();}finally{discard();}
    }

    private void flush(){
        // A very sparse page costs more to maintain than to restore directly.
        if(!dirty||readOnly||buffer==null||Integer.bitCount(seen)<4)return;
        try{
            storage.write(page,storage.encrypt(buffer,prefix+page));
        }catch(RuntimeException unavailable){
            // No cache write is required for SDK readiness or an acknowledgement.
            readOnly=true;
        }
    }

    private void select(int next){
        if(page==next)return;
        flush();
        if(buffer!=null)Arrays.fill(buffer,(byte)0);
        page=next;
        dirty=false;
        seen=0;
        try{
            byte[] sealed=storage.read(page);
            if(sealed!=null){
                byte[] plain=storage.decrypt(sealed,prefix+page);
                if(plain.length==PAGE){buffer=plain;return;}
                Arrays.fill(plain,(byte)0);
            }
        }catch(RuntimeException unavailable){
            // An unreadable optional page is a miss. Source errors below propagate.
        }
        if(buffer==null)buffer=new byte[PAGE];
    }

    synchronized byte[] feature(int id,long user,String target,byte[] source){
        if(closed)throw new IllegalStateException("人员库已变更，请重新加载");
        if(id<=0||target==null||source==null)return storage.decrypt(source,"feature:"+user+":"+target);
        select(pageFor(id));
        int slot=(id-1)%ROWS,offset=slot*ENTRY;
        byte[] hash=target.getBytes(StandardCharsets.UTF_8);
        key.clear();
        key.putInt(id).putLong(user).putInt(hash.length).putInt(source.length);
        digest.update(key.array());
        digest.update(hash);
        byte[] row=digest.digest(source);
        seen|=1<<slot;
        if(MessageDigest.isEqual(row,Arrays.copyOfRange(buffer,offset,offset+DIGEST)))
            return Arrays.copyOfRange(buffer,offset+DIGEST,offset+ENTRY);

        // Misses are decrypted lazily, one requested row at a time. A new
        // time slice resumes this same page, even on a slow Keystore.
        byte[] plain=storage.decrypt(source,"feature:"+user+":"+target);
        if(plain!=null&&plain.length==FEATURE){
            System.arraycopy(row,0,buffer,offset,DIGEST);
            System.arraycopy(plain,0,buffer,offset+DIGEST,FEATURE);
            dirty=true;
        }
        return plain;
    }
}
