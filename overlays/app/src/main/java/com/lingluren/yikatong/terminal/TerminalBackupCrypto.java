package com.lingluren.yikatong.terminal;

import java.io.*;
import java.security.SecureRandom;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Authenticated, password-protected record archive. No plaintext is written to external storage. */
final class TerminalBackupCrypto {
    private static final int LIMIT=32*1024*1024;
    private static final int V2=0x594b5432,MAX_PART=2*1024*1024;
    interface PartReader { void accept(byte[] plain) throws Exception; }

    // A unique salt per archive and a counter per part authenticate both order and EOF.
    private static Cipher frame(int mode,SecretKeySpec key,byte[] prefix,int counter)throws Exception {
        if(counter<0)throw new IOException("备份分段过多");
        byte[] iv=java.nio.ByteBuffer.allocate(12).put(prefix).putInt(counter).array();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode,key,new GCMParameterSpec(128,iv));
        cipher.updateAAD(new byte[]{89,75,84,50});
        return cipher;
    }
    static final class Writer {
        private final DataOutputStream out;
        private final SecretKeySpec key;
        private final byte[] prefix=new byte[8];
        private int index;
        Writer(OutputStream target,char[] password)throws Exception {
            byte[] salt=new byte[16];
            SecureRandom random=new SecureRandom();random.nextBytes(salt);random.nextBytes(prefix);
            key=derive(password,salt);
            out=new DataOutputStream(target);
            out.writeInt(V2);out.write(salt);out.write(prefix);
        }
        void write(byte[] plain)throws Exception {
            if(plain.length==0||plain.length>MAX_PART)throw new IOException("备份记录大小异常");
            try{send(plain);}finally{java.util.Arrays.fill(plain,(byte)0);}
        }
        private void send(byte[] plain)throws Exception {
            byte[] encoded=frame(Cipher.ENCRYPT_MODE,key,prefix,index++).doFinal(plain);
            out.writeInt(encoded.length);out.write(encoded);
        }
        void finish()throws Exception {
            if(index==0)throw new IOException("备份缺少会话信息");
            send(new byte[0]);out.flush();
        }
    }
    static void read(InputStream source,char[] password,PartReader callback)throws Exception {
        BufferedInputStream buffered=new BufferedInputStream(source);
        DataInputStream in=new DataInputStream(buffered);
        in.mark(4);
        if(in.readInt()!=V2){
            in.reset();
            byte[] legacy=decrypt(in,password);
            try{callback.accept(legacy);}finally{java.util.Arrays.fill(legacy,(byte)0);}
            return;
        }
        byte[] salt=new byte[16],prefix=new byte[8];
        in.readFully(salt);in.readFully(prefix);
        SecretKeySpec key=derive(password,salt);
        for(int index=0;;index++){
            int size=in.readInt();
            if(size<16||size>MAX_PART+16)throw new IOException("备份分段长度异常");
            byte[] encoded=new byte[size];in.readFully(encoded);
            byte[] plain;
            try{plain=frame(Cipher.DECRYPT_MODE,key,prefix,index).doFinal(encoded);}
            catch(BadPaddingException e){throw new IOException("备份密码错误或文件已损坏");}
            if(plain.length==0){
                if(index==0||in.read()!=-1)throw new IOException("备份文件结构异常");
                return;
            }
            try{callback.accept(plain);}finally{java.util.Arrays.fill(plain,(byte)0);}
        }
    }
    static void encrypt(byte[] plain,char[] password,OutputStream target) throws Exception {
        if(plain.length>LIMIT)throw new IOException("记录备份超过32MB，请联系管理员归档");
        byte[] salt=new byte[16],iv=new byte[12];SecureRandom random=new SecureRandom();random.nextBytes(salt);random.nextBytes(iv);
        DataOutputStream out=new DataOutputStream(target);out.writeInt(0x594b5431);out.write(salt);out.write(iv);
        out.write(cipher(Cipher.ENCRYPT_MODE,password,salt,iv).doFinal(plain));out.flush();
    }
    static byte[] decrypt(InputStream source,char[] password) throws Exception {
        DataInputStream in=new DataInputStream(source);if(in.readInt()!=0x594b5431)throw new IOException("不是受支持的核验记录备份");
        byte[] salt=new byte[16],iv=new byte[12];in.readFully(salt);in.readFully(iv);
        ByteArrayOutputStream data=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int n;
        while((n=in.read(buffer))!=-1){if(data.size()+n>LIMIT+16)throw new IOException("备份文件过大");data.write(buffer,0,n);}
        try{return cipher(Cipher.DECRYPT_MODE,password,salt,iv).doFinal(data.toByteArray());}
        catch(javax.crypto.BadPaddingException e){throw new IOException("备份密码错误或文件已损坏");}
    }
    private static Cipher cipher(int mode,char[] password,byte[] salt,byte[] iv)throws Exception {
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(mode,derive(password,salt),new GCMParameterSpec(128,iv));c.updateAAD(new byte[]{89,75,84,49});return c;
    }
    private static SecretKeySpec derive(char[] password,byte[] salt)throws Exception {
        if(password.length<12)throw new IllegalArgumentException("备份密码至少12位");
        PBEKeySpec spec=new PBEKeySpec(password,salt,150000,256);byte[] key=null;
        try{key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();return new SecretKeySpec(key,"AES");}
        finally{spec.clearPassword();if(key!=null)java.util.Arrays.fill(key,(byte)0);}
    }
}
