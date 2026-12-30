"""Boundary tests for uploaded photos. No member photo, camera or SDK inference."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
src = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
engine = (src / "TerminalFaceEngine.java").read_text(encoding="utf8")
upsert = engine[engine.index("    public void upsert("):engine.index("    public void delete(")]
assert engine.count("TerminalPhotoQuality.") == 1
assert "saveTemplate(store,user,hash,portraitFeature(photo))" in upsert
assert upsert.index("faces.length!=1") < upsert.index("TerminalPhotoQuality.rejection(") < upsert.index("return feature(image,faces[0])")
trial = upsert[upsert.index("    void checkPortrait("):]
assert "saveTemplate(" not in trial and "store." not in trial and "Arrays.fill(probe" in trial
assert "byte[] probe=portraitFeature(photo)" in trial
assert "if(rejection!=null)throw new PhotoRejectedException(rejection)" in upsert
assert "if(!quality(f))" in engine and "live.silentLive(" in engine and "getLiveThreshold()" in engine

harness = """
package com.lingluren.yikatong.terminal;
import com.baidu.idl.main.facesdk.FaceInfo;
import com.baidu.idl.main.facesdk.model.BDFaceOcclusion;
import com.example.datalibrary.threshold.BaseConfig;
import static com.lingluren.yikatong.terminal.TerminalPhotoQuality.*;
class PortraitChecks {
    static FaceInfo f;
    static BaseConfig c;
    static int count;
    static void reset(){
        c=new BaseConfig();f=new FaceInfo();f.illum=.9f;f.bluriness=.2f;
        f.occlusion=new BDFaceOcclusion();
    }
    static void check(String expected){
        String actual=rejection(f,c);count++;
        if(!java.util.Objects.equals(actual,expected))throw new AssertionError(count+" "+actual+" expected "+expected);
        reset();
    }
    public static void main(String[] args) {
        reset();check(null);
        f.yaw=30;f.pitch=-30;f.roll=30;f.illum=.8f;f.bluriness=.8f;
        f.occlusion.leftCheek=f.occlusion.chin=f.occlusion.nose=.8f;check(null);
        f.roll=-35;check(null);f.roll=35.01f;check(POSE);
        f.yaw=30.01f;check(POSE);f.pitch=-30.01f;check(POSE);
        f.illum=.75f;check(null);f.illum=.74999f;check(LIGHT);
        f.occlusion.leftCheek=.85f;check(null);f.occlusion.rightCheek=.85f;check(null);
        f.occlusion.chin=.85f;check(null);f.occlusion.chin=.85001f;check(OCCLUSION);
        f.occlusion.rightCheek=.9f;check(OCCLUSION);
        f.occlusion.leftEye=.8001f;check(OCCLUSION);f.occlusion.rightEye=.8001f;check(OCCLUSION);
        f.occlusion.nose=.8001f;check(OCCLUSION);f.occlusion.mouth=.8001f;check(OCCLUSION);
        f.bluriness=.80001f;check(BLUR);f.occlusion=null;check(OCCLUSION);
        f.illum=.76f;f.roll=32;check(POSE);
        f.illum=.76f;f.occlusion.chin=.82f;check(LIGHT);
        f.roll=33;f.occlusion.rightCheek=.84f;check(POSE);
        f.occlusion.leftCheek=.81f;f.occlusion.rightCheek=.82f;check(OCCLUSION);
        f.occlusion.leftCheek=.81f;f.occlusion.mouth=.61f;check(OCCLUSION);
        f.occlusion.chin=.81f;f.bluriness=.51f;check(OCCLUSION);
        f.occlusion.chin=.81f;f.yaw=21;check(OCCLUSION);
        f.roll=Float.NaN;check(POSE);f.illum=Float.NaN;check(LIGHT);
        f.bluriness=Float.POSITIVE_INFINITY;check(BLUR);
        f.occlusion.leftCheek=Float.NaN;check(OCCLUSION);
        f.occlusion.chin=-1;check(OCCLUSION);
        c.setGesture(28);f.roll=29;check(POSE);c.setGesture(40);f.roll=39;check(null);
        c.setChinContour(.65f);f.occlusion.chin=.68f;check(OCCLUSION);
        c.setChinContour(.9f);f.occlusion.chin=.9f;check(null);
        c.setIllumination(.9f);f.illum=.85f;check(LIGHT);
        c.setBlur(.7f);f.roll=31;check(POSE);
        // Every score combination accepted at the old defaults must still pass.
        for(float angle:new float[]{-30,0,30})for(float blur:new float[]{0,.5f,.8f})
            for(float light:new float[]{.8f,.95f,1})for(int mask=0;mask<128;mask++){
                f.yaw=f.roll=f.pitch=angle;f.illum=light;f.bluriness=blur;
                BDFaceOcclusion o=f.occlusion;
                if((mask&1)>0)o.leftEye=.8f;if((mask&2)>0)o.rightEye=.8f;
                if((mask&4)>0)o.nose=.8f;if((mask&8)>0)o.mouth=.8f;
                if((mask&16)>0)o.leftCheek=.8f;if((mask&32)>0)o.rightCheek=.8f;
                if((mask&64)>0)o.chin=.8f;check(null);
            }
        System.out.println("PASS "+count+" portrait checks including legacy defaults and custom limits");
    }
}
"""
sdk = "com.baidu.idl.main.facesdk"
face = f"package {sdk};public class FaceInfo {{public float yaw,pitch,roll,bluriness,illum;public {sdk}.model.BDFaceOcclusion occlusion;}}"
occ = f"package {sdk}.model;public class BDFaceOcclusion {{public float leftEye,rightEye,nose,mouth,leftCheek,rightCheek,chin;}}"
with tempfile.TemporaryDirectory() as temp:
    out = Path(temp)
    for name, text in [("PortraitChecks", harness), ("FaceInfo", face), ("BDFaceOcclusion", occ)]:
        (out / (name + ".java")).write_text(text, encoding="utf8")
    config = root / "demo-local/datalibrary/src/main/java/com/example/datalibrary/threshold/BaseConfig.java"
    if not config.exists():
        # Source-only checkout without the operator's separately installed Demo.
        config = out / "BaseConfig.java"
        fields = ["Illumination", "Blur", "LeftEye", "RightEye", "Nose", "Mouth", "LeftCheek", "RightCheek", "ChinContour"]
        bean = "package com.example.datalibrary.threshold; public class BaseConfig {"
        for field in fields + ["Gesture"]:
            typ, default = ("int","30") if field == "Gesture" else ("float",".8f")
            bean += f"private {typ} v{field}={default};public {typ} get{field}(){{return v{field};}}public void set{field}({typ} v){{v{field}=v;}}"
        config.write_text(bean+"}", encoding="utf8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", out, src/"TerminalPhotoQuality.java",config,
                    out/"PortraitChecks.java",out/"FaceInfo.java",out/"BDFaceOcclusion.java"],check=True)
    subprocess.run(["java","-cp",out,"com.lingluren.yikatong.terminal.PortraitChecks"],check=True)
