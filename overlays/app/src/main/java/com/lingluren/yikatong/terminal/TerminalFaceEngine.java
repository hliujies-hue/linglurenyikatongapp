package com.lingluren.yikatong.terminal;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import com.baidu.idl.main.facesdk.*;
import com.baidu.idl.main.facesdk.callback.Callback;
import com.baidu.idl.main.facesdk.model.*;
import com.example.datalibrary.model.GlobalSet;
import com.example.datalibrary.threshold.BaseConfig;
import com.example.datalibrary.threshold.SingleBaseConfig;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Calls the supplied Demo's actual 8.5 SDK. All access is serialized by TerminalRuntime. */
public final class TerminalFaceEngine {
    private FaceDetect detect;
    private FaceLive live;
    private FaceFeature feature;
    private FaceSearch search;
    private volatile boolean ready;
    private String diagnostics="等待相机画面";
    public String diagnostics(){return diagnostics;}
    private interface Init { void run(Callback callback); }
    private void await(Init op,String stage) throws Exception {
        CountDownLatch done=new CountDownLatch(1);int[] code={-1};
        op.run((c,message)->{code[0]=c;done.countDown();});
        if(!done.await(45,TimeUnit.SECONDS))throw new IllegalStateException(stage+"超时，请重启应用后重试");
        if(code[0]!=0)throw new IllegalStateException(stage+"失败（"+code[0]+"）");
    }
    private final TerminalIndexLedger indexLedger=new TerminalIndexLedger();
    private final TerminalIndexLedger.NativeIndex nativeIndex=new TerminalIndexLedger.NativeIndex(){public int push(int id,byte[] f){return search.pushPersonById(id,f);}public int delete(int id){return search.delPersonById(id);}};
    public boolean ready(){return ready;}
    public interface Progress {void update(long loaded,long total,long elapsed);}
    private volatile TerminalIndexRestore restore;
    private long restoreStarted;
    public boolean loading(){return restore!=null&&!ready;}
    public void invalidateLibrary(){ready=false;restore=null;}
    public void init(Context context,TerminalStore store,Progress progress) throws Exception {
        if(ready||loading())return;
        if(search==null){
            initPortraitModels(context);
            live=new FaceLive();
            await(cb->live.initModel(context,GlobalSet.LIVE_VIS_MODEL,"","","",GlobalSet.LIVE_NIR_MODEL,GlobalSet.LIVE_DEPTH_MODEL,cb),"活体模型加载");
            search=new FaceSearch();
        }
        search.setNeedJoinDB(false);search.setMaxUpdateSize(0);
        check(search.featureClear(),"检索库清空");indexLedger.clear();
        restore=new TerminalIndexRestore(store.faces(),TerminalSdkContract.FEATURE_BYTES);
        restoreStarted=android.os.SystemClock.elapsedRealtime();progress.update(0,restore.total(),0);
    }
    public void restoreBatch(TerminalStore store,Progress progress){
        if(restore==null||ready)return;
        try {
            restoreNextSlice(store);
            progress.update(restore.loaded(),restore.total(),android.os.SystemClock.elapsedRealtime()-restoreStarted);
            if(restore.done()){
                store.endFaceRestore();
                ready=true;
                restore=null;
            }
        } catch(RuntimeException|LinkageError failed){
            store.endFaceRestore();
            invalidateLibrary();
            throw failed;
        }
    }
    private void restoreNextSlice(TerminalStore store){
        restore.step((id,limit)->{
            final Cursor cursor=store.faceBatch(id,limit);
            return new TerminalIndexRestore.Rows(){
                public boolean next(){return cursor.moveToNext();}
                public int id(){return cursor.getInt(0);}
                public byte[] feature(){return cursor.getBlob(1);}
                public void close(){cursor.close();}
            };
        },(id,bytes)->indexLedger.restore(nativeIndex,id,bytes),android.os.SystemClock::elapsedRealtime,128,40);
    }
    // A trial process has its own engine, with no native index or member database.
    void initPortraitModels(Context context) throws Exception {
        detect=new FaceDetect();feature=new FaceFeature();
        applySettings();
        await(cb->detect.initModel(context,GlobalSet.DETECT_VIS_MODEL,GlobalSet.ALIGN_RGB_MODEL,BDFaceSDKCommon.DetectType.DETECT_VIS,BDFaceSDKCommon.AlignType.BDFACE_ALIGN_TYPE_RGB_ACCURATE,cb),"人脸检测模型加载");
        await(cb->detect.initQuality(context,GlobalSet.BLUR_MODEL,GlobalSet.OCCLUSION_MODEL,cb),"质量检测模型加载");
        await(cb->feature.initModel(context,GlobalSet.RECOGNIZE_IDPHOTO_MODEL,GlobalSet.RECOGNIZE_VIS_MODEL,GlobalSet.RECOGNIZE_NIR_MODEL,"",cb),"特征模型加载");
    }
    public void applySettings(){
        BaseConfig c=SingleBaseConfig.getBaseConfig();
        BDFaceSDKConfig config=new BDFaceSDKConfig();config.maxDetectNum=2;config.minFaceSize=c.getMinimumFace();config.notRGBFaceThreshold=c.getFaceThreshold();
        config.isCheckBlur=true;config.isOcclusion=true;config.isIllumination=true;config.isHeadPose=true;detect.loadConfig(config);
    }
    private void check(int code,String operation){if(code!=0){ready=false;restore=null;throw new IllegalStateException(operation+"失败（"+code+"），禁止确认人员任务");}}
    private static boolean finite(float n){return !Float.isNaN(n)&&!Float.isInfinite(n);}
    private void require(){if(!ready)throw new IllegalStateException("算法尚未就绪");}
    public void reset(TerminalStore store){require();check(search.featureClear(),"检索库重置");indexLedger.clear();store.clearFaces();}
    private FaceInfo[] detect(BDFaceImageInstance image){
        BDFaceDetectListConf flags=new BDFaceDetectListConf();flags.usingDetect=true;flags.usingAlign=true;flags.usingQuality=true;flags.usingHeadPose=true;
        return detect.detect(BDFaceSDKCommon.DetectType.DETECT_VIS,BDFaceSDKCommon.AlignType.BDFACE_ALIGN_TYPE_RGB_ACCURATE,image,null,flags);
    }
    private boolean quality(FaceInfo f){
        BaseConfig c=SingleBaseConfig.getBaseConfig();
        if(Math.abs(f.yaw)>c.getGesture()||Math.abs(f.roll)>c.getGesture()||Math.abs(f.pitch)>c.getGesture()||f.bluriness>c.getBlur()||f.illum<c.getIllumination())return false;
        BDFaceOcclusion o=f.occlusion;
        return o!=null && o.leftEye<=c.getLeftEye()&&o.rightEye<=c.getRightEye()&&o.nose<=c.getNose()&&o.mouth<=c.getMouth()&&o.leftCheek<=c.getLeftCheek()&&o.rightCheek<=c.getRightCheek()&&o.chin<=c.getChinContour();
    }
    private byte[] feature(BDFaceImageInstance image,FaceInfo face){
        byte[] bytes=new byte[TerminalSdkContract.FEATURE_BYTES];
        try {
            float size=feature.feature(BDFaceSDKCommon.FeatureType.BDFACE_FEATURE_TYPE_LIVE_PHOTO,image,face.landmarks,bytes);
            if(!TerminalSdkContract.featureSucceeded(size))throw new IllegalStateException("算法特征提取失败（返回值："+size+"），请检查算法状态");
            return bytes;
        } catch (RuntimeException|LinkageError failure) {
            java.util.Arrays.fill(bytes,(byte)0);throw failure;
        }
    }
    public static final class PhotoRejectedException extends Exception {
        PhotoRejectedException(String message){super(message);}
    }
    public boolean reuse(TerminalStore store,long user,String hash){
        require();byte[] cached=store.faceFeature(user,hash);
        if(cached==null||cached.length!=TerminalSdkContract.FEATURE_BYTES)return false;
        // init restores native membership after process death; retries reuse only successful IDs.
        try{
            check(indexLedger.restore(nativeIndex,store.faceId(user),cached),"缓存人员特征恢复");
            return true;
        }catch(RuntimeException|LinkageError failure){
            invalidateLibrary();
            throw failure;
        }
    }
    private void saveTemplate(TerminalStore store,long user,String hash,byte[] template){
        require();
        try{
            int id=store.saveFace(user,hash,template);
            check(indexLedger.replace(nativeIndex,id,template),"人员特征入库");
        }catch(RuntimeException|LinkageError failure){
            // SQLite may already contain the new hash while the SDK still
            // holds the old template at this ID. Reuse must wait for a rebuild.
            invalidateLibrary();
            throw failure;
        }
    }
    public void upsert(TerminalStore store,long user,String hash,byte[] photo) throws Exception {
        require();
        saveTemplate(store,user,hash,portraitFeature(photo));
    }
    void checkPortrait(byte[] photo) throws Exception {
        byte[] probe=portraitFeature(photo);
        java.util.Arrays.fill(probe,(byte)0);
    }
    private byte[] portraitFeature(byte[] photo) throws Exception {
        BitmapFactory.Options dimensions=new BitmapFactory.Options();dimensions.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(photo,0,photo.length,dimensions);
        if(dimensions.outWidth<80||dimensions.outHeight<80||(long)dimensions.outWidth*dimensions.outHeight>16000000)throw new PhotoRejectedException("照片尺寸无效，请重新上传清晰正面照");
        BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=1;
        while(Math.max(dimensions.outWidth,dimensions.outHeight)/options.inSampleSize>1600)options.inSampleSize*=2;
        Bitmap bitmap=BitmapFactory.decodeByteArray(photo,0,photo.length,options);if(bitmap==null)throw new PhotoRejectedException("照片无法解码，请重新上传JPG或PNG照片");
        BDFaceImageInstance image=null;
        try {
            image=new BDFaceImageInstance(bitmap);FaceInfo[] faces=detect(image);
            if(faces==null||faces.length==0)throw new PhotoRejectedException("照片未检测到人脸，请更换清晰正面照");
            if(faces.length!=1)throw new PhotoRejectedException("照片检测到多张人脸，请只保留本人");
            String rejection=TerminalPhotoQuality.rejection(faces[0],SingleBaseConfig.getBaseConfig());
            if(rejection!=null)throw new PhotoRejectedException(rejection);
            return feature(image,faces[0]);
        }finally{if(image!=null)image.destory();bitmap.recycle();}
    }
    public void delete(TerminalStore store,long user){
        require();int id=store.faceId(user);if(id==0)return;
        // Persist removal first: a process death cannot restore a revoked feature.
        try{
            store.deleteFace(user);
            check(indexLedger.remove(nativeIndex,id),"人员特征删除");
        }catch(RuntimeException|LinkageError failure){
            // A native exception can leave an indexed ID after its SQLite row
            // was removed. Rebuild before an empty lookup can confirm deletion.
            invalidateLibrary();
            throw failure;
        }
    }
    public static final class Match {
        public final boolean present;public final long user,unknown;public final String failure;
        Match(boolean present,long user,String failure){this(present,user,failure,0);}
        Match(boolean present,long user,String failure,long unknown){
            this.present=present;this.user=user;this.failure=failure;this.unknown=unknown;
        }
    }
    private final TerminalUnknownFrames unknownFrames=new TerminalUnknownFrames((a,b)->
        search.compare(BDFaceSDKCommon.FeatureType.BDFACE_FEATURE_TYPE_LIVE_PHOTO,a,b,false));
    private final android.os.Handler expiry=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable clearUnknown=unknownFrames::clear;
    public void forgetUnknown(){
        expiry.removeCallbacks(clearUnknown);
        unknownFrames.clear();
    }
    private Match checkFace(BDFaceImageInstance image,FaceInfo[] faces){
        if(faces==null||faces.length==0){diagnostics="未检测到人脸";return new Match(false,0,"");}
        diagnostics="正在检测人脸质量";
        if(faces.length!=1)return new Match(true,0,"GUIDE_SINGLE_FACE");
        FaceInfo f=faces[0];BaseConfig c=SingleBaseConfig.getBaseConfig();
        if(Math.abs(f.yaw)>c.getGesture()||Math.abs(f.roll)>c.getGesture()||Math.abs(f.pitch)>c.getGesture())return new Match(true,0,"GUIDE_POSE");
        if(f.bluriness>c.getBlur())return new Match(true,0,"GUIDE_BLUR");
        if(f.illum<c.getIllumination())return new Match(true,0,"GUIDE_LIGHT");
        if(!quality(f))return new Match(true,0,"GUIDE_OCCLUSION");
        float threshold=c.getRgbLiveScore();
        if(!finite(threshold)||threshold<=0||threshold>1)throw new IllegalStateException("活体阈值无效");
        float score=live.silentLive(BDFaceSDKCommon.LiveType.BDFACE_SILENT_LIVE_TYPE_RGB,image,f.landmarks,threshold);
        diagnostics=String.format(java.util.Locale.US,"RGB活体：%.3f / %.3f",score,threshold);
        if(!finite(score)||score<threshold)return new Match(true,0,"LIVENESS_FAILED");
        return null;
    }
    // Guidance only. No template, candidate, or decision survives a precheck.
    String precheck(byte[] nv21,int width,int height,int rotation){
        if(!loading()&&!ready)throw new IllegalStateException("算法尚未就绪");
        BDFaceImageInstance image=new BDFaceImageInstance(nv21,height,width,BDFaceSDKCommon.BDFaceImageType.BDFACE_IMAGE_TYPE_YUV_NV21,rotation,0);
        try{
            Match issue=checkFace(image,detect(image));
            return issue==null?"PRECHECK_OK":issue.present?issue.failure:"NO_FACE";
        }finally{image.destory();}
    }
    public Match identify(TerminalStore store,byte[] nv21,int width,int height,int rotation,boolean continuous) {
        require();BDFaceImageInstance image=new BDFaceImageInstance(nv21,height,width,BDFaceSDKCommon.BDFaceImageType.BDFACE_IMAGE_TYPE_YUV_NV21,rotation,0);
        try {
            FaceInfo[] faces=detect(image);
            Match issue=checkFace(image,faces);
            if(issue!=null)return issue;
            float minimum=SingleBaseConfig.getBaseConfig().getLiveThreshold();
            if(!finite(minimum)||minimum<=0||minimum>100)throw new IllegalStateException("识别阈值无效");
            byte[] probe=feature(image,faces[0]);
            try{
                List<? extends Feature> found=search.search(BDFaceSDKCommon.FeatureType.BDFACE_FEATURE_TYPE_LIVE_PHOTO,minimum,1,probe,true);
                if(found!=null&&!found.isEmpty()){
                    float similarity=found.get(0).getScore();
                    diagnostics+=String.format(java.util.Locale.US," · 匹配：%.2f / %.2f",similarity,minimum);
                    if(finite(similarity)&&similarity>=minimum){
                        long user=store.userForFace(found.get(0).getId());
                        if(user>0){
                            forgetUnknown();
                            diagnostics+=" · 本地人员已匹配";
                            return new Match(true,user,"");
                        }
                    }
                }
                diagnostics+=" · 未找到匹配人员";
                long token=0;
                if(continuous){
                    token=unknownFrames.observe(probe,minimum,android.os.SystemClock.elapsedRealtime());
                    expiry.removeCallbacks(clearUnknown);
                    expiry.postDelayed(clearUnknown,1500);
                }
                return new Match(true,0,"NO_MATCH",token);
            }finally{java.util.Arrays.fill(probe,(byte)0);}
        }finally{image.destory();}
    }
}
