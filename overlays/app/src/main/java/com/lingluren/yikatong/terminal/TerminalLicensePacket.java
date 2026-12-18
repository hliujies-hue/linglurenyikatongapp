package com.lingluren.yikatong.terminal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** This envelope is separate from the platform's encrypted inventory copy.
 * The SDK ID stays on the phone. Neither the printed asset number nor the
 * changing Android installation ID participates in local decryption. */
final class TerminalLicensePacket {
    private static final char[] HEX="0123456789abcdef".toCharArray();
    final String locator;
    private final SecretKeySpec key;

    TerminalLicensePacket(String app, String device) throws GeneralSecurityException {
        String id=device==null?"":device.trim().toUpperCase(Locale.ROOT);
        if(id.length()<8||id.matches("0+|F+|UNKNOWN|NOT_AVAILABLE")||app==null||app.isEmpty())
            throw new GeneralSecurityException("本机授权标识不可用");
        String source=app+"\n"+id;
        locator=hex(hash("ykt-license-locator-v1\n"+source));
        key=new SecretKeySpec(hash("ykt-license-key-v1\n"+source),"AES");
    }

    private static byte[] hash(String text) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String hex(byte[] bytes) {
        StringBuilder text=new StringBuilder(bytes.length*2);
        for(byte value:bytes)text.append(HEX[(value&255)>>>4]).append(HEX[value&15]);
        return text.toString();
    }

    static String checksum(String code) throws GeneralSecurityException {
        return hex(hash("ykt-license-v1:"+TerminalActivationGate.normalizeCode(code)));
    }

    String seal(String code) throws GeneralSecurityException {
        byte[] iv=new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,iv));
        cipher.updateAAD(locator.getBytes(StandardCharsets.US_ASCII));
        return hex(iv)+hex(cipher.doFinal(TerminalActivationGate.normalizeCode(code).getBytes(StandardCharsets.US_ASCII)));
    }

    String open(String envelope,String expected) throws GeneralSecurityException {
        if(envelope==null||!envelope.matches("[0-9a-f]{94}")||expected==null||!expected.matches("[0-9a-f]{64}"))
            throw new GeneralSecurityException("授权备份格式不正确");
        byte[] bytes=new byte[47];
        for(int i=0;i<bytes.length;i++)bytes[i]=(byte)Integer.parseInt(envelope.substring(2*i,2*i+2),16);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,bytes,0,12));
        cipher.updateAAD(locator.getBytes(StandardCharsets.US_ASCII));
        String code=TerminalActivationGate.normalizeCode(new String(cipher.doFinal(bytes,12,35),StandardCharsets.US_ASCII));
        if(!MessageDigest.isEqual(checksum(code).getBytes(StandardCharsets.US_ASCII),expected.getBytes(StandardCharsets.US_ASCII)))
            throw new GeneralSecurityException("授权备份与本机不匹配");
        return code;
    }

    static final class Reply {
        final String state,number,envelope,checksum;
        Reply(String state,String number,String envelope,String checksum){
            this.state=state;
            this.number=number!=null&&number.matches("SQ[0-9]{8,20}")?number:"";
            this.envelope=envelope;
            this.checksum=checksum;
        }
    }
}
