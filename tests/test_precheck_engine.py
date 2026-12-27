"""Offline JVM test of the production frame paths using synthetic SDK responses."""
from pathlib import Path
import subprocess
import tempfile

base = Path(__file__).resolve().parents[1] / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
src = (base / "TerminalFaceEngine.java").read_text(encoding="utf-8")


def section(start, stop):
    first = src.index(start)
    return src[first:src.index(stop, first)]


# Keep the production readiness guard, quality checks, liveness, precheck and
# identification path together. Only the device models and storage are doubles.
engine = (
    section("public final class TerminalFaceEngine", "    private interface Init")
    + section("    public boolean ready()", "    public void init(")
    + section("    private static boolean finite(", "    public void reset(")
    + section("    private FaceInfo[] detect(", "    public static final class PhotoRejectedException")
    + src[src.index("    public static final class Match {"):]
)
assert "String precheck(" in engine and "Match identify(" in engine

harness = r"""
package com.lingluren.yikatong.terminal;
import java.util.List;

public class PrecheckEngineTest {
    static __ENGINE__

    static final byte[] FRAME=new byte[32*24*3/2];
    static final BaseConfig limits=new BaseConfig();
    static final TerminalStore store=new TerminalStore();
    static final TerminalFaceEngine engine=new TerminalFaceEngine();
    static class android {
        static class os {
            static class Looper {static Looper getMainLooper(){return new Looper();}}
            static class Handler {
                Handler(Looper ignored){}
                void removeCallbacks(Runnable r){}
                void postDelayed(Runnable r,long ms){throw new AssertionError("unexpected unknown retention");}
            }
            static class SystemClock {static long elapsedRealtime(){return 1000;}}
        }
    }
    static class BDFaceSDKCommon {
        enum DetectType { DETECT_VIS }
        enum AlignType { BDFACE_ALIGN_TYPE_RGB_ACCURATE }
        enum BDFaceImageType { BDFACE_IMAGE_TYPE_YUV_NV21 }
        enum FeatureType { BDFACE_FEATURE_TYPE_LIVE_PHOTO }
        enum LiveType { BDFACE_SILENT_LIVE_TYPE_RGB }
    }
    static class BDFaceImageInstance {
        static int made,closed;
        boolean released;
        BDFaceImageInstance(byte[] frame,int h,int w,BDFaceSDKCommon.BDFaceImageType type,int rotation,int mirror){
            assert frame==FRAME && w==32 && h==24 && rotation==90 && mirror==0;
            assert type==BDFaceSDKCommon.BDFaceImageType.BDFACE_IMAGE_TYPE_YUV_NV21;
            made++;
        }
        void destory(){assert !released; released=true; closed++;}
    }
    static class BDFaceDetectListConf {boolean usingDetect,usingAlign,usingQuality,usingHeadPose;}
    static class BDFaceOcclusion {float leftEye,rightEye,nose,mouth,leftCheek,rightCheek,chin;}
    static class FaceInfo {
        float yaw,pitch,roll,bluriness,illum=150;
        BDFaceOcclusion occlusion=new BDFaceOcclusion();
        float[] landmarks=new float[4];
    }
    static class BaseConfig {
        float rgb=.8f,minimum=80;
        float getRgbLiveScore(){return rgb;} float getLiveThreshold(){return minimum;}
        float getGesture(){return 20;} float getBlur(){return .5f;}
        float getIllumination(){return 40;} float getLeftEye(){return .5f;}
        float getRightEye(){return .5f;} float getNose(){return .5f;}
        float getMouth(){return .5f;} float getLeftCheek(){return .5f;}
        float getRightCheek(){return .5f;} float getChinContour(){return .5f;}
    }
    static class SingleBaseConfig {static BaseConfig getBaseConfig(){return limits;}}
    static class FaceDetect {
        FaceInfo[] faces;
        boolean fail;
        FaceInfo[] detect(Object type,Object align,BDFaceImageInstance image,Object ignored,BDFaceDetectListConf conf){
            assert !image.released && conf.usingDetect && conf.usingAlign && conf.usingQuality && conf.usingHeadPose;
            if(fail)throw new IllegalStateException("detect");
            return faces;
        }
    }
    static class FaceLive {
        int calls; float score=.95f; boolean fail;
        float silentLive(BDFaceSDKCommon.LiveType type,BDFaceImageInstance image,float[] points,float threshold){
            assert type==BDFaceSDKCommon.LiveType.BDFACE_SILENT_LIVE_TYPE_RGB;
            assert !image.released && points==engine.detect.faces[0].landmarks && threshold==limits.rgb;
            calls++;
            if(fail)throw new IllegalStateException("live");
            return score;
        }
    }
    static class FaceFeature {
        int calls;
        float feature(Object type,BDFaceImageInstance image,float[] points,byte[] output){
            calls++;
            assert !image.released && points==engine.detect.faces[0].landmarks;
            output[0]=77;
            return output.length/4;
        }
    }
    static class Feature {int getId(){return 7;} float getScore(){return 95;}}
    static class FaceSearch {
        int calls;
        byte[] probe;
        List<Feature> search(Object type,float minimum,int count,byte[] bytes,boolean exact){
            assert minimum==limits.minimum && count==1 && bytes[0]==77;
            calls++;probe=bytes;
            return List.of(new Feature());
        }
        float compare(Object type,byte[] a,byte[] b,boolean flag){throw new AssertionError("unexpected comparison");}
    }
    static class TerminalStore {
        int reads;
        long userForFace(int id){assert id==7; reads++;return 107;}
    }
    static void balanced(){
        assert BDFaceImageInstance.closed==BDFaceImageInstance.made : "image leaked";
    }
    static String check(int expectedLiveCalls){
        int entered=engine.live.calls,made=BDFaceImageInstance.made;
        String result=engine.precheck(FRAME,32,24,90);
        assert engine.live.calls==entered+expectedLiveCalls;
        assert BDFaceImageInstance.made==made+1;
        assert engine.feature.calls==0 && engine.search.calls==0 && store.reads==0;
        assert result!=null && !result.contains("通行") && !result.contains("NO_MATCH") && !result.contains("人员不存在");
        balanced();
        return result;
    }
    static void fails(Runnable op,String expected){
        try{op.run();throw new AssertionError("expected failure "+expected);}
        catch(IllegalStateException e){assert e.getMessage().contains(expected):e.getMessage();}
        balanced();
    }
    static TerminalFaceEngine.Match identify(){return engine.identify(store,FRAME,32,24,90,false);}
    public static void main(String[] args){
        engine.detect=new FaceDetect();
        engine.live=new FaceLive();
        engine.feature=new FaceFeature();
        engine.search=new FaceSearch();
        fails(()->check(0),"尚未就绪");
        assert BDFaceImageInstance.made==0;
        engine.restore=new TerminalIndexRestore(1282,TerminalSdkContract.FEATURE_BYTES);
        assert engine.loading() && !engine.ready();
        fails(PrecheckEngineTest::identify,"尚未就绪");
        FaceInfo face=new FaceInfo();
        assert check(0).equals("NO_FACE");
        engine.detect.faces=new FaceInfo[]{};
        assert check(0).equals("NO_FACE");
        engine.detect.faces=new FaceInfo[]{face,new FaceInfo()};
        assert check(0).equals("GUIDE_SINGLE_FACE");
        engine.detect.faces=new FaceInfo[]{face};
        face.yaw=30; assert check(0).equals("GUIDE_POSE"); face.yaw=0;
        face.bluriness=.6f; assert check(0).equals("GUIDE_BLUR"); face.bluriness=0;
        face.illum=20; assert check(0).equals("GUIDE_LIGHT"); face.illum=150;
        face.occlusion.leftEye=.9f; assert check(0).equals("GUIDE_OCCLUSION");
        face.occlusion=null; assert check(0).equals("GUIDE_OCCLUSION"); face.occlusion=new BDFaceOcclusion();
        engine.live.score=.5f; assert check(1).equals("LIVENESS_FAILED");
        engine.live.score=Float.NaN; assert check(1).equals("LIVENESS_FAILED");
        engine.live.score=Float.POSITIVE_INFINITY; assert check(1).equals("LIVENESS_FAILED");
        int attempts=engine.live.calls;
        for(float bad:new float[]{0,-1,1.1f,Float.NaN,Float.POSITIVE_INFINITY}){
            limits.rgb=bad;
            fails(()->check(0),"活体阈值");
        }
        assert engine.live.calls==attempts;
        limits.rgb=.8f; engine.live.score=.8f;
        engine.detect.fail=true; fails(()->check(0),"detect"); engine.detect.fail=false;
        engine.live.fail=true; fails(()->check(1),"live"); engine.live.fail=false;
        assert check(1).equals("PRECHECK_OK");
        assert engine.loading() && !engine.ready();
        fails(PrecheckEngineTest::identify,"尚未就绪");

        // Precheck must never authorize a later frame. Simulate a different
        // visitor after the real index and platform have become ready.
        engine.restore=null; engine.ready=true;
        assert check(1).equals("PRECHECK_OK");
        engine.live.score=.2f;
        int before=engine.live.calls;
        assert identify().failure.equals("LIVENESS_FAILED") && engine.live.calls==before+1;
        assert engine.search.calls==0 && engine.feature.calls==0 && store.reads==0;
        face.occlusion.nose=.8f;
        assert identify().failure.equals("GUIDE_OCCLUSION") && engine.live.calls==before+1;
        face.occlusion.nose=0;
        engine.live.score=.99f; limits.minimum=Float.NaN;
        fails(PrecheckEngineTest::identify,"识别阈值");
        limits.minimum=80;
        TerminalFaceEngine.Match match=identify();
        assert match.present && match.user==107 && match.failure.isEmpty();
        assert engine.search.calls==1 && engine.feature.calls==1 && store.reads==1;
        assert engine.search.probe[0]==0 : "probe must be erased";
        balanced();
        System.out.println("PASS: precheck guides and releases frames without identity, complete index rechecks live visitor");
    }
}
""".replace("__ENGINE__", engine)

with tempfile.TemporaryDirectory(prefix="ykt-engine-") as tmp:
    java = Path(tmp) / "PrecheckEngineTest.java"
    java.write_text(harness, encoding="utf-8")
    deps = [base / (name + ".java") for name in ("TerminalIndexRestore", "TerminalSdkContract", "TerminalUnknownFrames")]
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-d", tmp, *deps, java],
                   check=True, timeout=45)
    subprocess.run(["java", "-ea", "-cp", tmp, "com.lingluren.yikatong.terminal.PrecheckEngineTest"],
                   check=True, timeout=15)
