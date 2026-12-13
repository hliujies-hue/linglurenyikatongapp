package com.lingluren.yikatong.terminal;
import java.io.*;
import java.util.Arrays;
public class TerminalBackupCryptoTest {
 public static void main(String[] args)throws Exception {
  char[] password="test-record-password-123".toCharArray();byte[] plain="核验流水与回执".getBytes("UTF-8");ByteArrayOutputStream out=new ByteArrayOutputStream();TerminalBackupCrypto.encrypt(plain,password,out);byte[] encoded=out.toByteArray();
  if(!Arrays.equals(plain,TerminalBackupCrypto.decrypt(new ByteArrayInputStream(encoded),password)))throw new AssertionError("round trip");
  reject(encoded,"incorrect-password-123".toCharArray());byte[] damaged=encoded.clone();damaged[damaged.length-1]^=1;reject(damaged,password);
  reject(Arrays.copyOf(encoded,encoded.length-5),password);damaged=encoded.clone();damaged[0]^=1;reject(damaged,password);
  if(!TerminalMessages.friendly("Unable to resolve host x: No address associated with hostname").contains("域名无法解析"))throw new AssertionError("DNS");
  if(!"年票未生效".equals(TerminalMessages.friendly("年票未生效")))throw new AssertionError("business text changed");
  TerminalBackupCrypto.read(new ByteArrayInputStream(encoded),password,bytes->{if(!Arrays.equals(plain,bytes))throw new AssertionError("legacy");});
  out.reset();TerminalBackupCrypto.Writer writer=new TerminalBackupCrypto.Writer(out,password);
  writer.write(plain.clone());writer.write(plain.clone());writer.finish();byte[] parts=out.toByteArray();
  rejectParts(parts,"incorrect-password-123".toCharArray());
  rejectParts(Arrays.copyOf(parts,parts.length-20),password);
  rejectParts(Arrays.copyOf(parts,parts.length+1),password);
  byte[] changed=parts.clone();changed[46]^=1;rejectParts(changed,password);
  changed=parts.clone();System.arraycopy(parts,28,changed,28+20+plain.length,20+plain.length);rejectParts(changed,password);
  File big=File.createTempFile("terminal-stream",".test");
  try{
   try(OutputStream output=new BufferedOutputStream(new FileOutputStream(big))){
    writer=new TerminalBackupCrypto.Writer(output,password);
    for(int i=0;i<6250;i++){byte[] block=new byte[8192];block[0]=(byte)i;writer.write(block);}
    writer.finish();
   }
   int[] seen={0};
   try(InputStream input=new FileInputStream(big)){
    TerminalBackupCrypto.read(input,password,bytes->{if(bytes.length!=8192||bytes[0]!=(byte)seen[0]++)throw new AssertionError("wrong part");});
   }
   if(seen[0]!=6250||big.length()<32*1024*1024)throw new AssertionError("large archive");
   System.out.println("PASS: YKT2 "+big.length()+" bytes, "+seen[0]+" bounded parts, legacy read, authenticated EOF and order");
  }finally{big.delete();}
  System.out.println("PASS: backup encryption, wrong password, tampering, truncation, format and network feedback");
 }
 static void rejectParts(byte[] value,char[] password)throws Exception {
  try{TerminalBackupCrypto.read(new ByteArrayInputStream(value),password,bytes->{});throw new AssertionError("accepted invalid archive");}
  catch(IOException expected){}
 }
 static void reject(byte[] value,char[] password)throws Exception {try{TerminalBackupCrypto.decrypt(new ByteArrayInputStream(value),password);throw new AssertionError("accepted invalid archive");}catch(IOException expected){}}
}
