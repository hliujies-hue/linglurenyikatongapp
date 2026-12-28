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
import java.io.IOException;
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
    private volatile String hardwareFingerprintSummary = "";
    private final AtomicBoolean readingFingerprintForDisplay = new AtomicBoolean();
    private volatile String nativeAuthorization="等待检查";
    private volatile String authorizationSource="";
    private volatile String persistenceWarning="";
    private volatile long lastAttempt;
    private volatile String recoveryMessage="";
    private volatile String backupStatus="";
    private volatile boolean canBackUp;
    private volatile boolean backupBusy;
    private volatile boolean lookingUp;
    private String confirmedCode="";
    private String backupOwner="";
    private String recoveryOwner="";
    private String activationOwner="";
    private long backupGeneration;
    private java.util.concurrent.FutureTask<String> deviceRead;
    private TerminalLicensePacket packet;

    private final TerminalLicenseChange change;
    private volatile boolean replacing;
    private volatile String replacementStatus="";
    boolean replacing(){return replacing;}
    String replacementStatus(){return replacementStatus;}
    boolean replacementPending(){return change.pending()||change.interrupted();}
    boolean canReplace(){
        TerminalActivationGate.State state=gate.state();
        return pendingOnline==0&&!replacing&&!change.interrupted()&&!replacementPending()&&!state.busy()
                &&(state.authorized()||change.hasPrior());
    }

    synchronized boolean replace(String input,String proof){
        if(proof==null||!proof.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("请重新验证维护权限");
        String code=TerminalActivationGate.normalizeCode(input);
        if(!canReplace())return false;
        TerminalRuntime runtime=TerminalRuntime.get(context);
        String owner=runtime.licenseOwner();
        if(owner.isEmpty())throw new IllegalArgumentException("请先登录原景区账号");
        if(code.equals(previouslyConfirmed()))throw new IllegalArgumentException("新激活码与原码相同");
        replacing=true;replacementStatus="正在核对本机和原授权…";publish();
        worker.execute(()->startChange(runtime,owner,code,proof));
        return true;
    }

    private void startChange(TerminalRuntime runtime,String owner,String code,String proof){
        String old="";
        boolean paused=false,wasAuthorized=gate.state().authorized();
        long request=0;
        try{
            PreferencesUtil.initPrefs(context);
            String known=previouslyConfirmed();
            if(known.isEmpty())known=savedCode();
            if(known.isEmpty())known=sdkLicenseCandidate(algorithmId());
            if(known.isEmpty())throw new IllegalArgumentException("本机未保存原码，请先找回原授权");
            old=TerminalActivationGate.normalizeCode(known);
            if(old.equals(code))throw new IllegalArgumentException("新激活码与原码相同");
            String before=TerminalLicensePacket.checksum(old),after=TerminalLicensePacket.checksum(code);
            TerminalLicensePacket key=packet();
            TerminalLicensePacket.Reply check=runtime.replaceLicense(owner,before,code,after,key.locator,key.seal(code),proof,true);
            if(!"ELIGIBLE".equals(check.state))throw new IllegalArgumentException("平台未确认原授权，请核对本机授权台账");
            paused=runtime.beginLicenseChange(owner);
            if(!paused)throw new IllegalArgumentException("请停止核验并关闭算法设置，确认原账号已登录");
            ++backupGeneration;backupBusy=false;backupOwner="";
            Context candidate=change.prepare(runtime.licenseScope(),before,after,proof);
            request=gate.startReplacement();
            if(request==0)throw new IllegalStateException();
            final long id=request;
            final String prior=old;
            activationOwner=owner;
            lastAttempt=System.currentTimeMillis();
            replacementStatus="正在校验新激活码，请勿退出或重复操作";publish();
            watchReplacement(runtime,id,prior,wasAuthorized,TerminalActivationGate.ONLINE_MS);
            if(auth==null)auth=new BdFaceAuth();
            TerminalLicenseChange.protectLogs();
            auth.initLicenseOnLine(candidate,code,(result,ignored)->
                worker.execute(()->finishChange(runtime,id,prior,wasAuthorized,result)));
        }catch(Exception|LinkageError failure){
            if(request!=0){finishChange(runtime,request,old,wasAuthorized,-2002);return;}
            if(change.interrupted())change.restore(old,false);
            if(paused)runtime.endLicenseChange(wasAuthorized);
            replacing=false;
            replacementStatus=failure instanceof IllegalArgumentException?failure.getMessage():"更换未开始，请核对网络、账号和可用存储后重试";
            publish();
        }
    }

    private void watchReplacement(TerminalRuntime runtime,long id,String prior,boolean wasAuthorized,long delay){
        main.postDelayed(()->worker.execute(()->{
            if(!replacing||!gate.active(id))return;
            if(activationOwner.equals(runtime.licenseOwner())&&change.stagedConfirmed()){
                finishChange(runtime,id,prior,wasAuthorized,0);
                return;
            }
            if(gate.slow(id)){
                replacementStatus="暂未确认新码，正在自动核对本机文件和授权状态。请勿重复换码。";
                publish();
            }
            watchReplacement(runtime,id,prior,wasAuthorized,15_000);
        }),delay);
    }

    private void finishChange(TerminalRuntime runtime,long id,String old,boolean wasAuthorized,int error){
        TerminalActivationGate.State state=gate.state();
        if(!replacing||state.generation!=id||!state.busy())return;
        String code="";
        if(error==0)try{code=change.activateStaged(false);}
        catch(TerminalLicenseChange.StorageFailure failure){
            gate.finish(id,-2003);runtime.endLicenseChange(false);runtime.sdkAuthorization("ERROR");
            replacementStatus=failure.getMessage();replacing=false;publish();return;
        }
        catch(Exception|LinkageError unavailable){error=-2003;}
        if(error!=0){
            boolean restored=change.restore(old,wasAuthorized);
            gate.finish(id,restored?0:error);
            runtime.endLicenseChange(restored);
            if(!restored)runtime.sdkAuthorization("ERROR");
            replacementStatus=(error==-2003?"未能确认新授权文件，请核对本机授权，暂勿更换其他码。":
                "换码未完成。"+TerminalActivationGate.describe(error))+(restored?" 原授权仍可用。":"");
            replacing=false;publish();return;
        }
        gate.finish(id,0);
        runtime.endLicenseChange(true);
        replacing=false;
        authorizationSource="本机换码";
        applyAuthorization(code);
        publish();
    }

    // Retry the authenticated backup transaction, never the vendor activation.
    private void sendReplacement(long version,int attempt){
        if(version!=backupGeneration||!change.pending()||!gate.state().authorized())return;
        TerminalRuntime runtime=TerminalRuntime.get(context);
        String owner=runtime.licenseOwner();
        backupBusy=true;
        String reason="后台备份尚未确认，联网后请重试备份";
        try{
            if(owner.isEmpty()||!runtime.licenseScope().equals(change.scope())){
                reason="请登录换码时的原景区账号后重试备份";
                throw new IllegalStateException();
            }
            String code=previouslyConfirmed();
            String checksum=TerminalLicensePacket.checksum(code);
            TerminalLicensePacket key=packet();
            TerminalLicensePacket.Reply receipt=runtime.replaceLicense(owner,change.previous(),code,
                    checksum,key.locator,key.seal(code),change.proof(),false);
            if(!"READY".equals(receipt.state)||receipt.number.isEmpty()||!checksum.equals(receipt.checksum)
                    ||!code.equals(key.open(receipt.envelope,checksum))||!owner.equals(runtime.licenseOwner()))
                throw new IllegalStateException();
            if(!change.acknowledged())throw new IOException("备份确认保存失败");
            backupOwner=owner;backupBusy=false;canBackUp=false;
            replacementStatus="激活码已更换，后台备份已更新";
            backupStatus="授权编号 "+receipt.number+"\n新码已备份，原机重装可找回。";
            publish();return;
        }catch(Exception|LinkageError failed){
            if(failed instanceof IllegalArgumentException&&failed.getMessage()!=null)reason=failed.getMessage();
        }
        replacementStatus="本机新码已生效，"+reason;
        backupStatus="请勿卸载应用或清除数据。重试备份不会再次激活。";
        backupBusy=false;canBackUp=true;backupOwner="";
        publish();
        int[] delays={5,20,60,300};
        if(attempt<delays.length)worker.schedule(()->sendReplacement(version,attempt+1),delays[attempt],TimeUnit.SECONDS);
    }

    String backupStatus(){return backupStatus;}
    String recoveryMessage(){return recoveryMessage;}
    boolean lookingUp(){return lookingUp;}
    boolean canRetryBackup(){return canBackUp&&!backupBusy&&gate.state().authorized();}
    void retryBackup(){
        if(canRetryBackup())worker.execute(()->queueBackup(true));
    }

    // Some devices take a long time to initialize the vendor component.
    // Do not block the UI, race a second native call or substitute an OS ID.
    private String algorithmId(){
        if(auth==null)auth=new BdFaceAuth();
        boolean fresh=deviceRead==null;
        if(fresh){
            deviceRead = new java.util.concurrent.FutureTask<>(() -> {
                String sdkDeviceId = auth.getDeviceId(context);
                String summary = TerminalActivationGate.hardwareFingerprintSummary(sdkDeviceId);
                if (!summary.isEmpty()) {
                    hardwareFingerprintSummary = summary;
                    TerminalRuntime.get(context).reportHardwareFingerprintSummary(summary);
                    publish();
                }
                return sdkDeviceId;
            });
            Thread read=new Thread(deviceRead,"terminal-license-id");
            read.setDaemon(true);
            read.start();
        }
        try{
            String value=deviceRead.get(fresh?8:1,TimeUnit.SECONDS);
            if(value==null||value.trim().isEmpty())deviceRead=null;
            return value;
        }catch(java.util.concurrent.TimeoutException waiting){
            return "";
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            return "";
        }catch(java.util.concurrent.ExecutionException unavailable){
            deviceRead=null;
            return "";
        }
    }
    private TerminalLicensePacket packet() throws java.security.GeneralSecurityException {
        if(packet==null)packet=new TerminalLicensePacket(context.getPackageName(),algorithmId());
        return packet;
    }

    private void recover(long request,int originalError){
        if(!watch(request,TerminalActivationGate.LOOKUP_TIMEOUT))return;
        TerminalRuntime runtime=TerminalRuntime.get(context);
        String owner=runtime.licenseOwner();
        if(owner.isEmpty()){complete(request,"",originalError);return;}
        lookingUp=true;publish();
        String verified="";
        try{
            TerminalLicensePacket key=packet();
            TerminalLicensePacket.Reply reply=runtime.licenseExchange(owner,"",key.locator,"");
            if("READY".equals(reply.state)&&!reply.number.isEmpty()){
                verified=key.open(reply.envelope,reply.checksum);
            }else if("NOT_FOUND".equals(reply.state)){
                recoveryMessage="未找到本机备份。首次使用请填写授权码。重装后请核对原景区账号，或按授权编号从后台查原码。";
            }else{
                recoveryMessage="本机授权记录需要核对，请从后台授权台账查原码。";
            }
        }catch(java.security.GeneralSecurityException|IllegalArgumentException unavailable){
            recoveryMessage="本机标识或备份校验未通过，请重试或从授权台账查原码。";
        }catch(Exception|LinkageError unavailable){
            originalError=TerminalActivationGate.LOOKUP_TIMEOUT;
            recoveryMessage="暂时无法连接平台，网络恢复后自动复查。";
        }finally{
            lookingUp=false;
        }
        if(!gate.active(request))return;
        if(!owner.equals(runtime.licenseOwner())){
            recoveryMessage="账号已变更，请重新找回原授权。";
        }else if(!verified.isEmpty()){
            recoveryOwner=owner;
            authorizationSource="找回原授权";
            prepare(request,verified,"");
            return;
        }
        complete(request,"",originalError);
    }

    // Runs after SDK success and never blocks recognition, receipt delivery or logout.
    private void queueBackup(boolean manual){
        if(!gate.state().authorized()||replacing)return;
        if(change.pending()){
            if(backupBusy)return;
            backupBusy=true;canBackUp=true;
            replacementStatus="本机新码已生效，正在同步后台授权备份…";backupStatus="";
            long version=++backupGeneration;
            publish();
            worker.execute(()->sendReplacement(version,0));
            return;
        }
        String owner=TerminalRuntime.get(context).licenseOwner();
        if(confirmedCode.isEmpty()){
            // A surviving vendor file may be valid after reinstall even when
            // this installation has no saved serial. Verify the backup only.
            if(!owner.isEmpty()&&!owner.equals(backupOwner)){
                backupOwner=owner;
                backupStatus="正在核对本机授权备份…";publish();
                worker.execute(()->checkExistingBackup(owner));
            }
            return;
        }
        if(owner.isEmpty()){
            backupStatus="请登录原景区账号后确认备份，暂勿卸载。";
            backupBusy=false;canBackUp=true;publish();return;
        }
        if(owner.equals(backupOwner)&&(!manual||backupBusy))return;
        backupOwner=owner;
        long version=++backupGeneration;
        backupStatus="正在备份授权码，请勿卸载。";
        backupBusy=true;canBackUp=true;publish();
        worker.execute(()->backup(version,owner,0));
    }
    private void checkExistingBackup(String owner){
        TerminalRuntime runtime=TerminalRuntime.get(context);
        if(!owner.equals(runtime.licenseOwner())){backupOwner="";return;}
        String status="未查到本机的单机码备份。卸载前请先保管好原码。";
        try{
            TerminalLicensePacket key=packet();
            TerminalLicensePacket.Reply reply=runtime.licenseExchange(owner,"",key.locator,"");
            if("READY".equals(reply.state)&&!reply.number.isEmpty()){
                key.open(reply.envelope,reply.checksum);
                status="授权编号 "+reply.number+"\n已核对原机备份，重装后可自动找回。";
            }else if("CHECK".equals(reply.state)){
                status="已保留原码，请在后台核对本机的授权记录。";
            }
        }catch(Exception|LinkageError ignored){
            status="暂时无法确认本机备份。请先保管好原码。";
            backupOwner="";
        }
        if(!owner.equals(runtime.licenseOwner())){
            backupOwner="";status="账号已变更，请登录原账号核对授权码备份。";
        }
        backupStatus=status;publish();
    }
    private void backup(long version,String owner,int attempt){
        if(version!=backupGeneration)return;
        TerminalRuntime runtime=TerminalRuntime.get(context);
        if(!owner.equals(runtime.licenseOwner())){
            backupOwner="";backupBusy=false;
            backupStatus="备份未确认，请登录原景区账号后重试。";publish();return;
        }
        backupBusy=true;
        try{
            String locator="",box="";
            try{
                TerminalLicensePacket key=packet();
                box=key.seal(confirmedCode);
                locator=key.locator;
            }catch(java.security.GeneralSecurityException|RuntimeException|LinkageError unavailable){
                // A manual encrypted ledger copy remains useful without a stable device locator.
            }
            TerminalLicensePacket.Reply reply=runtime.licenseExchange(owner,TerminalLicensePacket.checksum(confirmedCode),locator,box);
            if(!owner.equals(runtime.licenseOwner()))throw new IllegalStateException();
            if(!reply.number.isEmpty()){
                String label="授权编号 "+reply.number+"\n";
                if("READY".equals(reply.state)&&!box.isEmpty()){
                    if(!confirmedCode.equals(packet().open(reply.envelope,reply.checksum)))throw new java.security.GeneralSecurityException();
                    backupStatus=label+"已备份，重装后登录原景区账号可自动找回。";
                    canBackUp=false;backupBusy=false;publish();return;
                }
                if("SAVED".equals(reply.state)||"CHECK".equals(reply.state)){
                    canBackUp="SAVED".equals(reply.state);
                    backupStatus=label+(canBackUp?"原码已备份，暂不支持自动找回。可重试备份。":"原码已备份，存在不同授权记录，请在后台核对原码。");
                    backupBusy=false;publish();return;
                }
            }
        }catch(Exception|LinkageError unavailable){
            // Connection failures and lost replies are safe to retry with the same code.
        }
        if(!owner.equals(runtime.licenseOwner())){backupOwner="";backupBusy=false;backupStatus="请登录原账号后核对备份。";publish();return;}
        int[] delays={1,3,10,30,60,120};
        backupBusy=false;
        boolean retry=attempt<delays.length;
        backupStatus=retry?"等待平台确认备份，将自动重试。请勿卸载。":"备份未确认，请检查网络后重试，暂勿卸载。";
        if(!retry)backupOwner="";
        publish();
        if(retry)worker.schedule(()->backup(version,owner,attempt+1),delays[attempt],TimeUnit.SECONDS);
    }

    private TerminalLicenseManager(Context context){
        this.context=context;change=new TerminalLicenseChange(context);
        TerminalLicenseChange.protectLogs();
    }
    TerminalActivationGate.State state(){return gate.state();}
    String hardwareFingerprintSummary(){return hardwareFingerprintSummary;}

    void refreshHardwareFingerprint() {
        if (!hardwareFingerprintSummary.isEmpty() || !readingFingerprintForDisplay.compareAndSet(false, true)) return;
        worker.execute(() -> {
            try {
                if (hardwareFingerprintSummary.isEmpty() && !gate.state().busy()) algorithmId();
            } catch (RuntimeException | LinkageError ignored) {
                // A diagnostic read has no effect on authorization.
            } finally {
                readingFingerprintForDisplay.set(false);
            }
        });
    }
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
    // Use a monotonic deadline on the main loop, independent of the serial SDK
    // executor. A suspended phone checks the same deadline as soon as it wakes.
    private long retryDue, nextSignal, scheduledGeneration;
    private int failures;
    private boolean retryQueued, automaticSource;
    // Missing replies never allow a new activation. Only an explicit
    // transport error releases an automatic retry of the stored license.
    private int transportErrors;
    private boolean confirmedTransport;
    private volatile long pendingOnline;
    boolean waitingForOnline(){return pendingOnline!=0&&!gate.state().authorized();}
    private boolean watch(long request,int stage){
        long delay=gate.arm(request,stage,android.os.SystemClock.elapsedRealtime());
        if(delay==0)return false;
        main.postDelayed(()->resumeChecks(false),delay);
        return true;
    }
    private synchronized void queueRetry(){
        TerminalActivationGate.State s=gate.state();
        if(!"FAILED".equals(s.phase)||!TerminalActivationGate.transientFailure(s.error)
                ||scheduledGeneration==s.generation||replacing)return;
        long wait=TerminalActivationGate.retryDelay(failures);
        failures=Math.min(failures+1,6);
        scheduledGeneration=s.generation;
        retryDue=android.os.SystemClock.elapsedRealtime()+wait;
        main.postDelayed(()->resumeChecks(false),wait);
    }
    synchronized void networkAvailable(){
        // Called by refreshNetwork only for a newly validated route.
        if(confirmedTransport&&pendingOnline==0)transportErrors=0;
        resumeChecks(true);
    }
    private synchronized void resumeChecks(boolean signal){
        if(replacing)return;
        long now=android.os.SystemClock.elapsedRealtime();
        if(gate.expire(now)){
            lookingUp=false;
            TerminalRuntime.get(context).sdkAuthorization("ERROR");
            publish();
            queueRetry();
        }
        TerminalActivationGate.State s=gate.state();
        if(!"FAILED".equals(s.phase)||!TerminalActivationGate.transientFailure(s.error)
                ||s.generation!=scheduledGeneration||retryQueued)return;
        if(now<retryDue && (!signal||now<nextSignal))return;
        nextSignal=now+2_000;
        retryQueued=true;
        worker.execute(()->retryOnWorker(s.generation));
    }
    private synchronized void retryOnWorker(long generation){
        retryQueued=false;
        TerminalActivationGate.State s=gate.state();
        if(replacing||generation!=s.generation||!"FAILED".equals(s.phase))return;
        // An online request without a final callback has an unknown outcome.
        // Re-read real native status or signed files only. Never submit it again.
        // A confirmed transport error may retry the normal startup path; a
        // manually entered credential is never retained for an automatic retry.
        boolean verifyOnly=pendingOnline!=0 || !automaticSource || transportErrors>=4
                || (s.error==TerminalActivationGate.ONLINE_TIMEOUT&&!confirmedTransport);
        startWith(null,false,true,verifyOnly);
    }
    private synchronized boolean beginOnline(long request) {
        if(pendingOnline!=0||!watch(request,TerminalActivationGate.ONLINE_TIMEOUT))return false;
        pendingOnline=request;
        confirmedTransport=false;
        return true;
    }
    private void onlineReply(long request,String code,int error){
        synchronized(this){
            if(pendingOnline!=request)return;
            pendingOnline=0;
            confirmedTransport=TerminalActivationGate.transportFailure(error);
            if(confirmedTransport)transportErrors++;
            else transportErrors=0;
        }
        if(gate.active(request))complete(request,code,error);
        else {publish();resumeChecks(true);}
    }
    private void sendToSdk(long request,String code,String batch){
        if(!TerminalRuntime.get(context).syncConnected()){
            complete(request,"",TerminalActivationGate.LOOKUP_TIMEOUT);
            return;
        }
        if(!beginOnline(request))return;
        try {
            Callback callback=(error,message)->worker.execute(()->onlineReply(request,code,error));
            if(!code.isEmpty())auth.initLicenseOnLine(context,code,callback);
            else auth.initLicenseBatchLine(context,batch,callback);
        }catch(RuntimeException|LinkageError failure){
            onlineReply(request,code,failure instanceof LinkageError?-2001:-2002);
        }
    }
    void startIfIdle(){
        TerminalActivationGate.State current=gate.state();
        if("IDLE".equals(current.phase)||("FAILED".equals(current.phase)&&current.error==NO_LICENSE_FILE))tryAutomatic();
        else if(current.authorized())worker.execute(()->queueBackup(false));
    }
    void refreshConfirmedAuthorization(){
        resumeChecks(true);
        if(TerminalActivationGate.transientFailure(gate.state().error))return;
        if(replacing||change.interrupted()||change.switched()||change.pending()||!"FAILED".equals(gate.state().phase))return;
        worker.execute(()->{
            if(!"FAILED".equals(gate.state().phase)||!nativeAuthorizationPassed())return;
            long request=gate.start();
            if(request!=0){
                activationOwner=TerminalRuntime.get(context).licenseOwner();
                acceptNativeAuthorization(request);
            }
        });
    }
    boolean tryAutomatic(){return startWith(null,false);}
    boolean findOriginal(){return startWith(null,true);}
    boolean start(String raw){
        return startWith(TerminalActivationGate.normalizeCode(raw),false);
    }
    private boolean startWith(String code,boolean findOnly){
        return startWith(code,findOnly,false,false);
    }
    private synchronized boolean startWith(String code,boolean findOnly,boolean retry,boolean verifyOnly){
        if(pendingOnline!=0&&!verifyOnly){resumeChecks(true);return false;}
        if(replacing||((change.pending()||change.interrupted())&&(code!=null||findOnly)))return false;
        replacementStatus="";
        long request=gate.start();if(request==0)return false;
        if(!retry){failures=0;transportErrors=0;confirmedTransport=false;automaticSource=code==null;}
        watch(request,TerminalActivationGate.LOOKUP_TIMEOUT);
        lastAttempt=System.currentTimeMillis();recoveryMessage="";recoveryOwner="";authorizationSource="";persistenceWarning="";
        activationOwner=TerminalRuntime.get(context).licenseOwner();
        TerminalRuntime.get(context).sdkAuthorization("CHECKING");publish();
        worker.execute(()->{
            try{
                if(!gate.active(request))return;
                PreferencesUtil.initPrefs(context);
                if(change.interrupted()||change.pending()||(change.switched()&&code==null&&!findOnly)){
                    if(!gate.checkStoredLicense(request)||!watch(request,TerminalActivationGate.LOCAL_TIMEOUT))return;
                    String restored;
                    try{
                        restored=change.interrupted()?change.activateStaged(true):
                            change.verify(change.active(),TerminalLicensePacket.checksum(previouslyConfirmed()),true);
                    }catch(Exception|LinkageError failure){
                        if(failure instanceof TerminalLicenseChange.StorageFailure){
                            replacementStatus=failure.getMessage();
                        }else if(change.interrupted()){
                            change.restore(savedCode(),false);
                            replacementStatus="上次换码中断，未更新后台备份。请重新核对原授权。";
                        }else replacementStatus="新授权文件暂时无法确认，请检查本机授权，勿清除数据";
                        if(gate.finish(request,-2003))TerminalRuntime.get(context).sdkAuthorization("ERROR");
                        publish();return;
                    }
                    if(gate.finish(request,0)){
                        replacementStatus="";authorizationSource="本机换码";applyAuthorization(restored);publish();
                    }
                    return;
                }
                if(code==null&&nativeAuthorizationPassed()){
                    acceptNativeAuthorization(request);
                    return;
                }
                if(!gate.active(request))return;
                if(verifyOnly){
                    if(hasLicensePair(change.active())){
                        verifyStoredLicense(request,change.active(),"","",true);
                    }else complete(request,"",TerminalActivationGate.ONLINE_TIMEOUT);
                    return;
                }
                if(findOnly){recover(request,NO_LICENSE_FILE);return;}
                String online=code==null?savedCode():code;
                String batch=online.isEmpty()?PreferencesUtil.getString("activate_batch_key",""):"";
                if(online.isEmpty()&&batch.isEmpty())batch=PreferencesUtil.getString("activate_batchline_key","");
                File files=change.active();
                if(code==null&&hasLicensePair(files)){
                    verifyStoredLicense(request,files,online,batch,false);
                    return;
                }
                if(code==null&&online.isEmpty()&&batch.isEmpty()&&!hasLocalAuthorization()){
                    recover(request,NO_LICENSE_FILE);
                    return;
                }
                prepare(request,online,batch);
            }catch(LinkageError e){complete(request,"",-2001);}
            catch(RuntimeException e){complete(request,"",-2002);}
        });
        return true;
    }
    private void verifyStoredLicense(long request,File files,String online,String batch,boolean verifyOnly){
        if(!gate.checkStoredLicense(request)||!watch(request,TerminalActivationGate.LOCAL_TIMEOUT))return;
        publish();
        if(auth==null)auth=new BdFaceAuth();
        AtomicBoolean replied=new AtomicBoolean();
        auth.initLicenseOffLine(context,files.getAbsolutePath(),SDK_ONLINE_KEY,(error,message)->{
            if(replied.compareAndSet(false,true))worker.execute(()->finishStoredLicense(request,online,batch,error,verifyOnly));
        });
    }
    private void finishStoredLicense(long request,String online,String batch,int error,boolean verifyOnly){
        if(gate.state().generation!=request||!gate.state().busy())return;
        if(error==0){
            authorizationSource="本机授权文件";
            String verifiedCode="";
            try{
                verifiedCode=previouslyConfirmed();
                if(verifiedCode.isEmpty())verifiedCode=PreferencesUtil.getString(SDK_ONLINE_KEY,"");
            }
            catch(RuntimeException unavailable){persistenceWarning=TerminalActivationGate.describe(-2003);}
            complete(request,verifiedCode,0);
        }else if(nativeAuthorizationPassed()){
            acceptNativeAuthorization(request);
        }else if(verifyOnly){
            complete(request,"",pendingOnline!=0?TerminalActivationGate.ONLINE_TIMEOUT:error);
        }else if((!online.isEmpty()||!batch.isEmpty()||hasLocalAuthorization())&&gate.retryAfterStoredCheck(request)){
            prepare(request,online,batch);
        }else if(gate.retryAfterStoredCheck(request)){
            recover(request,error);
        }
    }
    private void prepare(long request,String code,String batch){
        if(gate.state().generation!=request||!gate.state().phase.equals("PREPARING"))return;
        try{
            if(auth==null)auth=new BdFaceAuth();
            String device=algorithmId();
            if(!recoveryOwner.isEmpty()&&!recoveryOwner.equals(TerminalRuntime.get(context).licenseOwner())){
                recoveryMessage="账号已变更，请重新找回原授权。";complete(request,"",NO_LICENSE_FILE);return;
            }
            boolean fingerprintReady=device!=null&&!device.trim().isEmpty();
            int action=gate.fingerprint(request,fingerprintReady);publish();
            if(action==TerminalActivationGate.RETRY){worker.schedule(()->prepare(request,code,batch),1,TimeUnit.SECONDS);return;}
            if(action==TerminalActivationGate.FAILED){TerminalRuntime.get(context).sdkAuthorization("ERROR");queueRetry();return;}
            if(action!=TerminalActivationGate.READY)return;
            if(!code.isEmpty()||!batch.isEmpty())sendToSdk(request,code,batch);
            else restoreSdkLicense(request,device);
        }catch(LinkageError e){complete(request,code,-2001);}catch(RuntimeException e){complete(request,code,-2002);}
    }
    private void restoreSdkLicense(long request,String device){
        String candidate=sdkLicenseCandidate(device);
        if(!candidate.isEmpty()){
            sendToSdk(request,candidate,"");
            return;
        }
        if(!watch(request,TerminalActivationGate.LOCAL_TIMEOUT))return;
        AtomicBoolean answered=new AtomicBoolean();
        auth.initLicenseOffLine(context,(error,message)->{
            if(answered.compareAndSet(false,true))worker.execute(()->{
                if(!gate.active(request))return;
                if(error!=0&&!nativeAuthorizationPassed()&&gate.retryAfterStoredCheck(request))recover(request,error);
                else complete(request,"",error);
            });
        });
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
        recoveryMessage="";
        try{
            new FaceAuth().createInstance();
        }catch(RuntimeException|LinkageError unavailable){
            // The engine reports model initialization errors separately from licensing.
        }
        // Native status alone never identifies a serial. Only reuse a code
        // already committed by this build after its own online verification.
        authorizationSource="底层已授权";
        applyAuthorization(previouslyConfirmed());
        publish();
    }
    private String previouslyConfirmed(){
        try{
            android.content.SharedPreferences prefs=context.getSharedPreferences("terminal_license",Context.MODE_PRIVATE);
            String prior=prefs.getString("successful_code","");
            if(!prior.isEmpty()&&TerminalLicensePacket.checksum(prior).equals(prefs.getString("verified_single_v1","")))return prior;
        }catch(Exception unavailable){/* No confirmed local serial. */}
        return "";
    }
    private void complete(long request,String code,int error){
        TerminalActivationGate.State state=gate.state();
        if(state.generation!=request||!state.busy())return;
        if(error!=0&&nativeAuthorizationPassed()){
            acceptNativeAuthorization(request);
            return;
        }
        if(!gate.finish(request,error))return;
        if(error==0&&!code.isEmpty()){
            try{
                android.content.SharedPreferences.Editor editor=context.getSharedPreferences("terminal_license",Context.MODE_PRIVATE).edit().putString("successful_code",code);
                if(!"本机授权文件".equals(authorizationSource)){
                    try{editor.putString("verified_single_v1",TerminalLicensePacket.checksum(code));}
                    catch(Exception ignored){/* A batch credential is not a single-device serial. */}
                }
                if(!editor.commit())
                    persistenceWarning=TerminalActivationGate.describe(-2003);
                PreferencesUtil.putString(SDK_ONLINE_KEY,code);
            }catch(RuntimeException unavailable){persistenceWarning=TerminalActivationGate.describe(-2003);}
        }
        if(error==0){
            if(authorizationSource.isEmpty())authorizationSource="算法组件校验";
            applyAuthorization(code);
        }
        else {TerminalRuntime.get(context).sdkAuthorization("ERROR");queueRetry();}
        publish();
    }
    private void applyAuthorization(String code){
        this.nativeAuthorization="已通过";
        String reportable="";
        if(!code.isEmpty())try{reportable=TerminalActivationGate.normalizeCode(code);}catch(IllegalArgumentException ignored){/* Keep the verified licensing state. */}
        TerminalRuntime runtime=TerminalRuntime.get(context);
        boolean sameOwner=activationOwner.equals(runtime.licenseOwner());
        // Do not publish a changed serial before its recovery backup is confirmed.
        runtime.sdkAuthorization("AUTHORIZED",sameOwner&&!change.pending()?reportable:"");
        runtime.authorize();
        refreshHardwareFingerprint();
        if(!sameOwner){
            backupStatus="账号已变更，未向新账号登记原码。请使用原账号重新打开应用。";
            return;
        }
        confirmedCode="本机授权文件".equals(authorizationSource)?previouslyConfirmed():reportable;
        if(confirmedCode.isEmpty())backupStatus="没有可确认的单机码备份。卸载前请先保管好原码。";
        queueBackup(false);
    }
}
