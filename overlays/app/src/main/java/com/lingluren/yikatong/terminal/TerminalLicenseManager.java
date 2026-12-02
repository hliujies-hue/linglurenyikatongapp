package com.lingluren.yikatong.terminal;

import android.content.Context;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import com.baidu.idl.main.facesdk.FaceAuth;
import com.baidu.idl.main.facesdk.callback.Callback;
import com.baidu.idl.main.facesdk.license.BDFaceLicenseAuthInfo;
import com.baidu.idl.main.facesdk.utils.PreferencesUtil;
import com.baidu.vis.facecollect.license.AndroidLicenser;
import com.example.authlibrary.BdFaceAuth;
import java.io.File;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Application-context owner survives Activity rotation; one vendor activation at a time. */
final class TerminalLicenseManager {
    private static final String SDK_ONLINE_KEY="activate_online_key";
    private static final int FACE_ALGORITHM_ID=3; // Same algorithm as BdFaceAuth.
    private static final int NO_LICENSE_FILE=1005; // Same result as the SDK's file reader.
    interface Listener {void changed(TerminalActivationGate.State state);}
    private static TerminalLicenseManager instance;
    static synchronized TerminalLicenseManager get(Context context){if(instance==null)instance=new TerminalLicenseManager(context.getApplicationContext());return instance;}
    private final Context context;
    private final TerminalActivationGate gate=new TerminalActivationGate();
    private final ScheduledExecutorService worker=Executors.newSingleThreadScheduledExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private BdFaceAuth auth;
    private volatile Listener listener;
    private volatile boolean fingerprintReady;
    private volatile String nativeAuthorization="等待检查";
    private volatile String authorizationSource="";
    private volatile String persistenceWarning="";
    private volatile long lastAttempt;
    private TerminalLicenseManager(Context context){this.context=context;}
    TerminalActivationGate.State state(){return gate.state();}
    boolean fingerprintReady(){return fingerprintReady;}
    String nativeAuthorization(){return nativeAuthorization;}
    String authorizationSource(){return authorizationSource;}
    String persistenceWarning(){return persistenceWarning;}
    long lastAttempt(){return lastAttempt;}
    private String savedCode(){
        String saved=context.getSharedPreferences("terminal_license",Context.MODE_PRIVATE).getString("successful_code", "");
        return saved.isEmpty()?PreferencesUtil.getString(SDK_ONLINE_KEY, ""):saved;
    }
    void attach(Listener value){listener=value;publish();}
    void detach(Listener value){if(listener==value)listener=null;}
    private void publish(){main.post(()->{Listener view=listener;if(view!=null)view.changed(gate.state());});}
    void startIfIdle(){if("IDLE".equals(gate.state().phase))tryAutomatic();}
    void refreshConfirmedAuthorization(){
        if(!"FAILED".equals(gate.state().phase))return;
        worker.execute(()->{
            if(!"FAILED".equals(gate.state().phase)||!nativeAuthorizationPassed())return;
            long request=gate.start();
            if(request!=0)acceptNativeAuthorization(request);
        });
    }
    boolean tryAutomatic(){return startWith(null);}
    boolean start(String raw){
        return startWith(TerminalActivationGate.normalizeCode(raw));
    }
    private boolean startWith(String code){
        long request=gate.start();if(request==0)return false;
        lastAttempt=System.currentTimeMillis();fingerprintReady=false;authorizationSource="";persistenceWarning="";
        TerminalRuntime.get(context).sdkAuthorization("CHECKING");publish();
        worker.execute(()->{
            try{
                PreferencesUtil.initPrefs(context);
                if(code==null&&nativeAuthorizationPassed()){
                    acceptNativeAuthorization(request);
                    return;
                }
                String online=code==null?savedCode():code;
                String batch=online.isEmpty()?PreferencesUtil.getString("activate_batch_key",""):"";
                if(online.isEmpty()&&batch.isEmpty())batch=PreferencesUtil.getString("activate_batchline_key","");
                File files=context.getFilesDir();
                if(code==null&&hasLicensePair(files)){
                    verifyStoredLicense(request,files,online,batch);
                    return;
                }
                if(code==null&&online.isEmpty()&&batch.isEmpty()&&!hasLocalAuthorization()){
                    complete(request,"",NO_LICENSE_FILE);
                    return;
                }
                prepare(request,online,batch);
            }catch(LinkageError e){complete(request,"",-2001);}
            catch(RuntimeException e){complete(request,"",-2002);}
        });
        return true;
    }
    private void verifyStoredLicense(long request,File files,String online,String batch){
        if(!gate.checkStoredLicense(request))return;
        publish();
        if(auth==null)auth=new BdFaceAuth();
        AtomicBoolean replied=new AtomicBoolean();
        auth.initLicenseOffLine(context,files.getAbsolutePath(),SDK_ONLINE_KEY,(error,message)->{
            if(replied.compareAndSet(false,true))worker.execute(()->finishStoredLicense(request,online,batch,error));
        });
    }
    private void finishStoredLicense(long request,String online,String batch,int error){
        if(gate.state().generation!=request||!gate.state().busy())return;
        if(error==0){
            authorizationSource="本机授权文件";
            String verifiedCode="";
            try{verifiedCode=PreferencesUtil.getString(SDK_ONLINE_KEY,"");}
            catch(RuntimeException unavailable){persistenceWarning=TerminalActivationGate.describe(-2003);}
            complete(request,verifiedCode,0);
        }else if(nativeAuthorizationPassed()){
            acceptNativeAuthorization(request);
        }else if((!online.isEmpty()||!batch.isEmpty()||hasLocalAuthorization())&&gate.retryAfterStoredCheck(request)){
            prepare(request,online,batch);
        }else{
            complete(request,"",error);
        }
    }
    private void prepare(long request,String code,String batch){
        if(gate.state().generation!=request||!gate.state().phase.equals("PREPARING"))return;
        try{
            if(auth==null)auth=new BdFaceAuth();
            String device=auth.getDeviceId(context); // Vendor LH path only; never Android ID, random IDs or copied fingerprints.
            fingerprintReady=device!=null&&!device.trim().isEmpty();
            int action=gate.fingerprint(request,fingerprintReady);publish();
            if(action==TerminalActivationGate.RETRY){worker.schedule(()->prepare(request,code,batch),1,TimeUnit.SECONDS);return;}
            if(action==TerminalActivationGate.FAILED){TerminalRuntime.get(context).sdkAuthorization("ERROR");return;}
            if(action!=TerminalActivationGate.READY)return;
            worker.schedule(()->{if(gate.slow(request))publish();},60,TimeUnit.SECONDS);
            Callback callback=(error,message)->worker.execute(()->complete(request,code,error));
            if(!code.isEmpty())auth.initLicenseOnLine(context,code,callback);
            else if(!batch.isEmpty())auth.initLicenseBatchLine(context,batch,callback);
            else restoreSdkLicense(request,device);
        }catch(LinkageError e){complete(request,code,-2001);}catch(RuntimeException e){complete(request,code,-2002);}
    }
    private void restoreSdkLicense(long request,String device){
        String candidate=sdkLicenseCandidate(device);
        if(!candidate.isEmpty()){
            auth.initLicenseOnLine(context,candidate,(error,message)->worker.execute(()->complete(request,candidate,error)));
            return;
        }
        auth.initLicenseOffLine(context,(error,message)->worker.execute(()->complete(request,"",error)));
    }
    private String sdkLicenseCandidate(String device){
        try{
            BDFaceLicenseAuthInfo info=new FaceAuth().getAuthInfo(context);
            if(info==null||info.deviceId==null||info.deviceId.isEmpty()||
                (device!=null&&!device.equalsIgnoreCase(info.deviceId))||
                !context.getPackageName().equals(info.packageName))return "";
            return TerminalActivationGate.normalizeCode(info.licenseKey);
        }catch(RuntimeException|LinkageError unavailable){
            return "";
        }
    }
    private boolean hasLocalAuthorization(){
        File sdkDirectory=Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())?
            Environment.getExternalStorageDirectory():context.getCacheDir();
        return hasLicensePair(sdkDirectory)||new File(sdkDirectory,"License.zip").isFile()||!sdkLicenseCandidate(null).isEmpty();
    }
    private boolean hasLicensePair(File directory){
        return new File(directory,"license.key").isFile()&&new File(directory,"license.ini").isFile();
    }
    private boolean nativeAuthorizationPassed(){
        try{
            AndroidLicenser.ErrorCode result=AndroidLicenser.getInstance().getAuthStatus(FACE_ALGORITHM_ID);
            boolean passed=result==AndroidLicenser.ErrorCode.SUCCESS;
            nativeAuthorization=passed?"已通过":result==null?"未返回状态":"未通过（"+result.ordinal()+"）";
            return passed;
        }catch(RuntimeException|LinkageError unavailable){
            nativeAuthorization="暂不可读取";
            return false;
        }
    }
    private void acceptNativeAuthorization(long request){
        if(!gate.finishVerifiedNative(request))return;
        try{
            new FaceAuth().createInstance();
        }catch(RuntimeException|LinkageError unavailable){
            // The engine reports model initialization errors separately from licensing.
        }
        // Report no candidate code here; this status proves licensing, not the source of a serial.
        authorizationSource="底层已授权";
        applyAuthorization("");
        publish();
    }
    private void complete(long request,String code,int error){
        TerminalActivationGate.State state=gate.state();
        if(state.generation!=request||!state.busy())return;
        if(error!=0&&nativeAuthorizationPassed()){
            acceptNativeAuthorization(request);
            return;
        }
        if(error==0&&!code.isEmpty()){
            try{
                if(!context.getSharedPreferences("terminal_license",Context.MODE_PRIVATE).edit().putString("successful_code",code).commit())
                    persistenceWarning=TerminalActivationGate.describe(-2003);
                PreferencesUtil.putString(SDK_ONLINE_KEY,code);
            }catch(RuntimeException unavailable){persistenceWarning=TerminalActivationGate.describe(-2003);}
        }
        if(!gate.finish(request,error))return;
        if(error==0){
            if(authorizationSource.isEmpty())authorizationSource="算法组件校验";
            applyAuthorization(code);
        }
        else TerminalRuntime.get(context).sdkAuthorization("ERROR");
        publish();
    }
    private void applyAuthorization(String code){
        this.nativeAuthorization="已通过";
        String reportable="";
        if(!code.isEmpty())try{reportable=TerminalActivationGate.normalizeCode(code);}catch(IllegalArgumentException ignored){/* Keep the verified licensing state. */}
        TerminalRuntime runtime=TerminalRuntime.get(context);
        runtime.sdkAuthorization("AUTHORIZED",reportable);
        runtime.authorize();
    }
}
