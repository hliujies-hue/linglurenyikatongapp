"""Test the USB frame protocol on the JVM, without any portrait or license."""
from pathlib import Path
import subprocess, tempfile
root=Path(__file__).resolve().parents[1]
package="com/lingluren/yikatong/terminal"
src=root/"photo-trial/java"/package
engine=(src/"PhotoTrialEngine.java").read_text(encoding="utf8")
for forbidden in ["initLicenseOnLine(", "TerminalRuntime.get(", "saveTemplate(", "new TerminalStore", ".upsert("]:
    assert forbidden not in engine
assert "auth.initLicenseOffLine(" in engine and "engine.checkPortrait(" in engine
assert "getPeerCredentials().getUid()!=2000" in (src/"PhotoTrialService.java").read_text(encoding="utf8")
for name in ("PhotoTrialService.java","PhotoTrialActivity.java","PhotoTrialWire.java"):
    text=(src/name).read_text(encoding="utf8")
    assert not any(part in text for part in ("试用码", "SecureRandom", "int pin", "PhotoTrialService.code"))
harness=r"""
package com.lingluren.yikatong.terminal;
import java.io.*;
public final class TestUSB implements PhotoTrialWire.Events {
 public void connected(){connected++;}
 public void checked(int status,int ms){checked++;}
 int connected,checked;
 byte[] photo;
 void run(int length, int result, boolean ping)throws Exception{
  ByteArrayOutputStream src=new ByteArrayOutputStream();
  DataOutputStream input=new DataOutputStream(src);
  if(ping)input.writeLong(0);
  input.writeInt(5);input.writeInt(length);input.writeInt(0xffd8ffd9);
  ByteArrayOutputStream dst=new ByteArrayOutputStream();
  try{
   PhotoTrialWire.serve(new DataInputStream(new ByteArrayInputStream(src.toByteArray())),
     new DataOutputStream(dst), b->{photo=b;if(result<0)throw new IllegalStateException();return result;},this);
   throw new AssertionError();
  }catch(IOException stop){}
  DataInputStream out=new DataInputStream(new ByteArrayInputStream(dst.toByteArray()));
  if(out.readInt()!=0x594b5432)throw new AssertionError();
  if(ping && (out.readLong()!=0 || out.readInt()!=0 || connected!=1))throw new AssertionError();
  if(!ping||length!=4){
   if(checked!=0||out.available()!=0)throw new AssertionError();
  }else{
   if(checked!=1||out.readInt()!=5||out.readInt()!=(result<0||result>8?8:result)||out.readInt()<0||out.available()!=0)throw new AssertionError();
   for(byte value:photo)if(value!=0)throw new AssertionError("retained photo");
  }
 }
 public static void main(String[] args)throws Exception{
  for(int result=-1;result<10;result++)new TestUSB().run(4,result,true);
  for(int size:new int[]{-1,0,1,5,300*1024+1})new TestUSB().run(size,0,true);
  new TestUSB().run(4,0,false);
  System.out.println("PASS 17 USB wire cases");
 }
}
"""
with tempfile.TemporaryDirectory() as folder:
    source=Path(folder)/"TestUSB.java"
    source.write_text(harness,encoding="utf8")
    subprocess.run(["javac","-encoding","UTF-8","-d",folder,src/"PhotoTrialWire.java",source],check=True)
    subprocess.run(["java","-cp",folder,package.replace("/",".")+".TestUSB"],check=True)
