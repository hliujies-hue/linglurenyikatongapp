package com.lingluren.yikatong.terminal;

import android.content.Context;
import com.example.authlibrary.BdFaceAuth;
import com.example.settinglibrary.utils.ConfigUtils;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** No TerminalRuntime, TerminalStore, online activation or roster operations in this process. */
final class PhotoTrialEngine implements PhotoTrialWire.Checker {
    private final TerminalFaceEngine engine=new TerminalFaceEngine();
    private final BdFaceAuth auth=new BdFaceAuth();
    private final TerminalLicenseChange license;
    private final File active;
    private boolean ready;

    PhotoTrialEngine(Context context) throws Exception {
        TerminalLicenseChange.protectLogs();
        license=new TerminalLicenseChange(context);
        active=license.active();
        if (license.interrupted() || license.pending())throw new IllegalStateException("本机授权正在变更，请先完成核验端授权。");
        CountDownLatch verified=new CountDownLatch(1);
        AtomicBoolean ok=new AtomicBoolean();
        auth.initLicenseOffLine(context,active.getAbsolutePath(),"activate_online_key",(code,text)->{
            if(code==0)ok.set(true);
            verified.countDown();
        });
        if(!verified.await(16,TimeUnit.SECONDS)||!ok.get())throw new IllegalStateException("未通过本机离线授权，请检查原核验端授权。");
        if(!new File(context.getFilesDir(),"Settings/gateFaceConfig.txt").isFile() ||
                !ConfigUtils.isConfigExit(context)||!ConfigUtils.initConfig(context))
            throw new IllegalStateException("未读取到核验端照片设置，请先打开原核验端。");
        engine.initPortraitModels(context);
        ready=true;
    }
    @Override public int check(byte[] jpeg) throws Exception {
        if(!ready || license.interrupted() || license.pending() || !active.equals(license.active()))return PhotoTrialWire.ENGINE;
        try {
            engine.checkPortrait(jpeg);
            return PhotoTrialWire.PASS;
        }catch(TerminalFaceEngine.PhotoRejectedException invalid) {
            String reason=invalid.getMessage();
            if(TerminalPhotoQuality.POSE.equals(reason))return PhotoTrialWire.POSE;
            if(TerminalPhotoQuality.BLUR.equals(reason))return PhotoTrialWire.BLUR;
            if(TerminalPhotoQuality.LIGHT.equals(reason))return PhotoTrialWire.LIGHT;
            if(TerminalPhotoQuality.OCCLUSION.equals(reason))return PhotoTrialWire.OCCLUDED;
            if(reason!=null && reason.contains("未检测到人脸"))return PhotoTrialWire.NO_FACE;
            if(reason!=null && reason.contains("多张人脸"))return PhotoTrialWire.MANY;
            return PhotoTrialWire.FILE;
        }
    }
}
