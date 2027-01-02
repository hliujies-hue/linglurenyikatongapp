package com.lingluren.yikatong.terminal;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import com.example.settinglibrary.utils.ConfigUtils;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runtime actor owns sessions/network/journal; algorithm queue alone owns native SDK calls. */
public final class TerminalRuntime {
    public interface Listener {
        void status(String text,boolean ready,boolean hasSession);
        boolean result(String text,String speech,boolean open,String type);
        void communication(String text);
        void diagnostics(String text);
        default boolean canPromptRepeat(boolean returning){return true;}
    }
    public interface Done { void done(String error); }
    public interface RecordBackupDone { void done(String error,int incomplete); }
    public interface Stats { void done(JSONObject data,String error); }
    private static TerminalRuntime instance;
    public static synchronized TerminalRuntime get(Context context){if(instance==null)instance=new TerminalRuntime(context.getApplicationContext());return instance;}
    private final Context context;
    private final ConnectivityManager connectivity;
    private volatile Object networkIdentity;
    private volatile long networkEpoch;
    private volatile long readyNetworkEpoch;
    private final TerminalStore store;
    private final TerminalPresence presence;
    private final TerminalFaceEngine engine=new TerminalFaceEngine();
    private final TerminalAlgorithmQueue algorithms=new TerminalAlgorithmQueue();
    private final TerminalAttemptGate gate=new TerminalAttemptGate();
    private final ScheduledExecutorService actor=Executors.newSingleThreadScheduledExecutor();
    // Single-flight personnel transport. Only the actor starts/finishes a batch.
    private final java.util.concurrent.ExecutorService personnel=Executors.newSingleThreadExecutor();
    private boolean personnelInFlight;
    private long personnelRetryAt;
    private int personnelFailures;
    // A slow report must not enqueue unbounded work when the operator changes pages.
    private final java.util.concurrent.ExecutorService reads=new java.util.concurrent.ThreadPoolExecutor(
        1,1,0,TimeUnit.MILLISECONDS,new java.util.concurrent.ArrayBlockingQueue<Runnable>(4));
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AtomicBoolean frameQueued=new AtomicBoolean(),retryQueued=new AtomicBoolean();
    private volatile Listener listener;
    private final ScheduledExecutorService configWorker=Executors.newSingleThreadScheduledExecutor();
    private volatile String configOrigin="";
    private volatile String platformReachability="尚未检查平台地址";
    private PlatformClient configClient;
    private volatile JSONObject appConfig=new JSONObject();
    public JSONObject appConfig(){try{return new JSONObject(appConfig.toString());}catch(Exception e){return new JSONObject();}}
    private volatile TerminalAppPolicy.VerifyMode activeMode=TerminalAppPolicy.VerifyMode.SINGLE;
    public TerminalAppPolicy.VerifyMode verifyModes(){
        JSONObject c=appConfig;
        return TerminalAppPolicy.VerifyMode.available(c.optBoolean("singleVerifyEnabled",true),c.optBoolean("continuousVerifyEnabled",false));
    }
    public String appBlockedReason(){
        JSONObject c=appConfig;
        return TerminalAppPolicy.block(c.optBoolean("disabled"),c.optString("disabledReason"),c.optString("minimumVersion"),c.optString("forcedUpdateVersion"),TerminalProtocol.VERSION);
    }
    public String requiredUpdateVersion(){
        JSONObject config=appConfig;
        return TerminalAppPolicy.requiredVersion(TerminalProtocol.VERSION,config.optString("minimumVersion"),config.optString("forcedUpdateVersion"));
    }
    private String syncMode(){return appConfig.optString("syncMode","STANDARD");}
    public String deviceName(){String name=uiProfile.optString("deviceName");if(name.isEmpty())name=presence.deviceName();return name.isEmpty()?"设备名称待登记，请使用景区子账号登录":name;}
    // Cold start, entering diagnostics and a login tap can all need the same
    // public configuration. Join an in-flight check only for the same address
    // and network. Old results must not approve credentials on a new route.
    private volatile long endpointEpoch;
    private volatile ConfigCheck pendingConfig;
    private final class ConfigCheck {
        final long route=networkEpoch, address=endpointEpoch;
        final String origin=configOrigin;
        final java.util.ArrayList<Done> callbacks=new java.util.ArrayList<>();
        boolean current(){
            return pendingConfig==this&&route==networkEpoch&&address==endpointEpoch&&origin.equals(configOrigin);
        }
        void run(){
            if(current())fetchAppConfig(this::finish);
            else main.post(()->finish("连接已变化，请重试"));
        }
        void finish(String error){
            synchronized(TerminalRuntime.this){
                if(!current())error="连接已变化，请重试";
                if(pendingConfig==this)pendingConfig=null;
            }
            Listener view=listener;
            if(view!=null)view.communication(communicationStatus());
            for(Done done:callbacks)done.done(error);
        }
    }
    public synchronized void checkAppConfig(Done done){
        if(configOrigin.isEmpty()){
            if(done!=null)complete(done,"正在恢复平台连接，请稍后再试");
            return;
        }
        ConfigCheck check=pendingConfig;
        if(check==null||!check.current()){
            check=new ConfigCheck();
            pendingConfig=check;
            if(done!=null)check.callbacks.add(done);
            configWorker.execute(check::run);
        }else if(done!=null)check.callbacks.add(done);
    }
    // A candidate host gets a public request only. The UI commits the address after checking page ownership.
    void probePlatform(String origin,Stats done){
        final String candidate=TerminalEndpointPolicy.requestOrigin(origin);
        configWorker.execute(()->{
            try{
                JSONObject config=new PlatformClient(candidate).request("/api/terminal/app-config",null);
                if(config.optLong("revision",-1)<0)throw new IllegalStateException("该地址没有返回有效的核验端配置，请核对接口域名");
                main.post(()->done.done(config,null));
            }catch(Exception error){
                String message=safe(error);
                main.post(()->done.done(null,message));
            }
        });
    }
    synchronized void commitProbedPlatform(String candidate,JSONObject config){
        if(config==null||config.optLong("revision",-1)<0)throw new IllegalStateException("平台配置无效，原地址已保留");
        savePlatformOrigin(candidate);
        reportPlatformReachability(candidate,"平台地址可访问");
        acceptAppConfig(candidate,config,true);
    }
    private void fetchAppConfig(Done done){
        long route=networkEpoch,address=endpointEpoch;
        String origin=configOrigin;if(origin.isEmpty()){if(done!=null)complete(done,"尚未设置平台地址");return;}
        try{
            if(configClient==null||!origin.equals(configClient.origin()))configClient=new PlatformClient(origin);
            configClient.rateProof(terminalRateProof(origin));
            JSONObject next=configClient.request("/api/terminal/app-config",null);
            if(route!=networkEpoch||address!=endpointEpoch)throw new IllegalStateException("连接已变化，请重试");
            if(next.optLong("revision",-1)<0)throw new IllegalStateException("该地址未返回核验端配置，请核对平台 API 地址");
            reportPlatformReachability(origin,"平台地址可访问");
            acceptAppConfig(origin,next,true);
            if(done!=null)complete(done,origin.equals(configOrigin)?null:"平台地址已变化，请重新检查");
        }catch(Exception e){
            String error=e instanceof PlatformClient.ApiException&&((PlatformClient.ApiException)e).status==404
                ?"该地址没有核验端配置接口，请核对平台 API 地址"
                :safe(e);
            if(route==networkEpoch&&address==endpointEpoch)reportPlatformReachability(origin,"平台地址检查未通过："+error);
            if(done!=null)complete(done,origin.equals(configOrigin)?error:"平台地址已变化，请重新检查");
        }
    }

    String platformReachability(){return platformReachability;}
    boolean platformReachable(){return syncConnected()&&"平台地址可访问".equals(platformReachability);}
    private synchronized void reportPlatformReachability(String origin,String message){
        if(!origin.equals(configOrigin)||platformReachability.equals(message))return;
        platformReachability=message;
        main.post(()->{Listener view=listener;if(view!=null)view.communication(communicationStatus());});
    }
    private String terminalRateProof(String origin){
        JSONObject current=session;
        if(current==null||!TerminalEndpointPolicy.samePlatform(origin,current.optString("origin")))return "";
        try{
            return android.util.Base64.encodeToString(TerminalProtocol.ref(current).toString()
                .getBytes(java.nio.charset.StandardCharsets.UTF_8),android.util.Base64.URL_SAFE|android.util.Base64.NO_PADDING|android.util.Base64.NO_WRAP);
        }catch(org.json.JSONException malformed){return "";}
    }
    public String apkRateProof(java.net.URL url){
        String origin=configOrigin;
        if(!TerminalEndpointPolicy.isPlatformAPK(origin,url))return "";
        return terminalRateProof(origin);
    }
    private synchronized void acceptAppConfig(String origin,JSONObject next,boolean publicResponse){
        if(next==null||!origin.equals(configOrigin))return;
        long generation=next.optLong("configGeneration",0),currentGeneration=appConfig.optLong("configGeneration",0);
        long revision=next.optLong("revision",-1),current=appConfig.optLong("revision",-1);
        if(generation<currentGeneration||(!publicResponse&&revision<0))return;
        if(generation==currentGeneration&&(revision<current||(!publicResponse&&revision==current)))return;
        String previousMode=syncMode(),previousBlock=appBlockedReason();
        appConfig=next;
        context.getSharedPreferences("terminal_app_config",Context.MODE_PRIVATE).edit().putString(origin,next.toString()).apply();
        String blocked=appBlockedReason();
        boolean modeRevoked=scanning&&!verifyModes().allows(activeMode);
        if(!blocked.isEmpty()){
            ready=false;
            pauseCamera();
        }else if(modeRevoked)pauseCamera();
        if(modeRevoked&&!publicResponse)emit(lastStatus);
        if(publicResponse){
            emit(lastStatus);
            if(hasSession&&(!previousMode.equals(syncMode())||(!previousBlock.isEmpty()&&blocked.isEmpty())))retry();
        }
    }
    private volatile boolean ready,hasSession,scanning,authorized;
    private volatile String sessionRestoreBlock="正在恢复本机账号，请稍候";
    private volatile boolean loginExpired;
    private volatile String lastSyncError="";
    public boolean loginExpired(){return loginExpired;}
    public String currentSessionId(){JSONObject s=session;return s==null?"":s.optString("sessionId");}
    public String currentUsername(){JSONObject s=session;return s==null?"":s.optString("username");}
    // Actor only. Zero requests enrollment on an authenticated heartbeat.
    // A process restart needs no wall-clock estimate of the access lifetime.
    private long renewAt;
    private boolean renewalDue;
    private boolean markLoginExpired(Throwable e){
        if(!(e instanceof PlatformClient.ApiException)||((PlatformClient.ApiException)e).status!=401)return false;
        if(!loginExpired&&session!=null&&"ACTIVE".equals(session.optString("state"))&&!session.optString("loginGrant").isEmpty()){
            ready=false;platformSynced=false;pauseCamera();
            if(!renewalDue)nextTick=0;
            renewalDue=true;
            emit("正在恢复当前账号登录，等待平台确认");
        }else requireLogin();
        return true;
    }
    private void requireLogin(){
        renewAt=0;renewalDue=false;loginExpired=true;ready=false;platformSynced=false;pauseCamera();
        lastSyncError="登录已失效，请重新验证当前账号；本地人员和待确认记录保留";
        emit(lastSyncError);
    }
    private void scheduleRenewal(long seconds){
        renewAt=SystemClock.elapsedRealtime()+Math.max(1,Math.min(720L*3600,seconds)-300)*1000L;
        renewalDue=false;
    }
    private void rememberLogin(JSONObject grant) throws Exception {
        if(grant==null||!"ACTIVE".equals(session.optString("state")))return;
        String key=grant.getString("key");
        if(key.isEmpty())throw new IllegalStateException("平台未确认持续登录");
        if(!key.equals(session.optString("loginGrant"))){
            store.updateAccessToken(session.getString("sessionId"),session.getString("accessToken"),session.getString("username"),key);
            session=store.active();
        }
        scheduleRenewal(grant.getLong("seconds"));
    }
    private void renewLoginIfNeeded() throws Exception {
        if(loginExpired||!"ACTIVE".equals(session.optString("state"))||
            (!renewalDue&&(renewAt==0||SystemClock.elapsedRealtime()<renewAt)))return;
        String grant=session.optString("loginGrant");
        if(grant.isEmpty()){renewAt=0;renewalDue=false;return;}
        PlatformClient renewed=new PlatformClient(session.getString("origin"));
        JSONObject result;
        try{
            result=renewed.request("/api/terminal/login/renew",TerminalProtocol.ref(session).put("loginGrant",grant));
        }catch(PlatformClient.ApiException e){
            if(e.status!=401)throw e;
            requireLogin();return;
        }
        String id=session.getString("sessionId"),account=session.getString("username");
        String token=result.getString("accessToken");
        long seconds=result.getLong("seconds");
        if(!id.equals(result.optString("verifiedSessionId"))||session.getLong("generation")!=result.optLong("verifiedGeneration")
            ||!account.equals(result.optString("username"))||token.isEmpty()||seconds<=0){
            requireLogin();return;
        }
        // The server login ID is unchanged. Logging out the previous bearer
        // would also revoke its replacement. Only a fresh heartbeat may admit.
        store.updateAccessToken(id,token,account,grant);
        session=store.active();renewed.token(token);client=renewed;
        platformSynced=false;ready=false;lastSyncError="";
        scheduleRenewal(seconds);
    }
    public synchronized void reauthenticate(String expectedSessionId,String password,Done done){
        if(restoringRecords){complete(done,"正在恢复原会话记录，请稍后再验证账号");return;}
        if(signingIn){complete(done,"上一笔登录仍在处理中");return;}
        if(password==null||password.isEmpty()){complete(done,"请输入当前账号密码");return;}
        signingIn=true;pauseCamera();ready=false;platformSynced=false;
        actor.execute(()->{String error=null;boolean restored=false;PlatformClient unused=null;try{
            if(session==null||!session.getString("sessionId").equals(expectedSessionId))throw new IllegalStateException("账号会话已变更，请重新打开验证窗口");
            PlatformClient renewed=new PlatformClient(session.getString("origin"));
            JSONObject reply=renewed.request("/api/terminal/login",new JSONObject().put("username",session.getString("username"))
                .put("password",password).put("originalSession",TerminalProtocol.ref(session)));
            String token=reply.getString("accessToken");
            if(token.isEmpty())throw new IllegalStateException("平台未返回登录凭证");
            renewed.token(token);
            if(!token.equals(session.optString("accessToken")))unused=renewed;
            // A removed account's username may have been reassigned. Require
            // the server's verification against the original immutable account.
            if(!expectedSessionId.equals(reply.optString("verifiedSessionId"))||session.getLong("generation")!=reply.optLong("verifiedGeneration"))
                throw new IllegalStateException("平台未确认原设备会话，请更新配套平台或完成原账号同步退出");
            String account=reply.optString("username"),original=session.getString("username");
            if(account.isEmpty()||!(original.equals(account)||(original.matches("[ -~]+")&&account.matches("[ -~]+")&&original.equalsIgnoreCase(account))))
                throw new IllegalStateException("平台返回的账号与当前账号不一致，原会话已保留");
            PlatformClient previous=client;
            boolean rotate=previous!=null&&unused!=null;
            store.updateAccessToken(session.getString("sessionId"),token,account);
            unused=null;
            session=store.active();client=renewed;
            if(rotate)configWorker.execute(previous::logout);
            loginExpired=false;renewAt=0;renewalDue=false;lastSyncError="";platformSynced=false;nextTick=0;syncFailures=0;
            restored=true;
        }catch(Exception e){error=safe(e);}finally{
            signingIn=false;
            if(unused!=null)configWorker.execute(unused::logout);
        }
            // Release the login gate before notifying the UI or attempting synchronization.
            complete(done,error);
            if(restored){emit("账号验证成功，正在恢复平台同步；本地人员和记录保留");tick();}
            else {nextTick=0;emit(loginExpired?lastSyncError:"账号验证未完成："+error+"；原账号和记录保留，等待平台重新确认");}
        });
    }
    private volatile String algorithmStallReason="";
    private volatile long viewEpoch;
    private boolean newRoundPending;
    private volatile boolean matchPending;
    private volatile boolean rearmUnjournaledAttempt;
    private volatile boolean modelFailed;
    private boolean restoreContinuationQueued;
    private boolean pendingPeople=true;
    private long pausedSyncProbeAt;
    private long deferredProbeAt;
    private boolean emptyCleanupPage;
    private String uploadSessionId="";
    private long uploadCursor;
    private long nextTick;
    private long nextDrainReleaseProbe;
    private int syncFailures;
    private final java.util.Random jitter=new java.util.Random();
    private volatile boolean settingsOpen,platformSynced;
    private volatile boolean rosterReady;
    private volatile String syncStep="尚未开始同步";
    private long syncStepSince=SystemClock.elapsedRealtime();
    private long lastSyncRequestMs,lastPersonnelBatchMs;
    private volatile long lastPersonnelAckMs;
    private volatile long lastPeopleConfirmedAt;
    private volatile boolean initialSessionRead;
    boolean initialSessionRead(){return initialSessionRead;}
    boolean syncConnected(){return networkIdentity!=null;}
    long syncHeartbeatAt(){return lastHeartbeat;}
    long syncPeopleAckAt(){return lastPeopleConfirmedAt;}
    private void syncStep(String value){if(!value.equals(syncStep)){syncStep=value;syncStepSince=SystemClock.elapsedRealtime();}}
    private volatile long lastHeartbeat,lastHeartbeatWall,pendingEvents;
    private volatile TerminalPlatformClock platformClock;
    private volatile JSONObject reviewOutcome=new JSONObject();
    private long lastLoadNotice;
    private volatile String overview="平台信息：等待同步";
    private String lastPhotoIssue="";
    private long lastDiagnostics;
    private String lastFrameHint="";
    private volatile String lastStatus="正在恢复设备状态";
    private volatile JSONObject session;
    private volatile JSONObject feedback=new JSONObject();
    private volatile PlatformClient client;
    private volatile boolean signingIn;
    private volatile boolean libraryResetPending;
    public boolean signingIn(){return signingIn;}
    private TerminalRuntime(Context context){
        this.context=context;store=new TerminalStore(context);
        connectivity=(ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
        networkIdentity=activeNetwork();
        store.migrationListener((table,count)->emit("正在升级本机数据加密："+("faces".equals(table)?"人脸特征":"events".equals(table)?"核验记录":"sessions".equals(table)?"账号会话":"设备配置")+"，已处理至编号 "+count+"；请保持应用运行，完成后自动恢复"));
        presence=new TerminalPresence(context,store,text->{Listener view=listener;if(view!=null)view.communication(communicationStatus());});
        // This application-scoped runtime and receiver both live for the process lifetime.
        context.registerReceiver(new BroadcastReceiver(){
            @Override public void onReceive(Context context,Intent intent){refreshNetwork();}
        },new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
        if(connectivity!=null&&Build.VERSION.SDK_INT>=24){
            try{connectivity.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback(){
                @Override public void onAvailable(Network network){main.post(TerminalRuntime.this::refreshNetwork);}
                @Override public void onLost(Network network){main.post(TerminalRuntime.this::refreshNetwork);}
                @Override public void onCapabilitiesChanged(Network network,NetworkCapabilities capabilities){main.post(TerminalRuntime.this::refreshNetwork);}
            });}catch(RuntimeException ignored){/* The broadcast and on-demand route check remain active. */}
        }
        actor.execute(()->{
            try { restoreSession(); }
            finally {
                initialSessionRead=true;
                main.post(TerminalSyncService::runtimeChanged);
            }
        });
        actor.scheduleWithFixedDelay(this::tick,1+jitter.nextInt(5),1,TimeUnit.SECONDS);
        configWorker.scheduleWithFixedDelay(()->checkAppConfig(null),java.util.concurrent.ThreadLocalRandom.current().nextInt(5,35),30,TimeUnit.SECONDS);
    }
    private void restoreSession(){
        if(sessionRestoreBlock.isEmpty())return;
        try {
            session=store.active();
            if(session!=null){
                connect();
                pendingEvents=store.pendingCount(currentSessionId());
                refreshReview();
            }
        } catch(Exception e) {
            sessionRestoreBlock="本机账号恢复失败，待确认记录已保留。请检查设备后重试连接："+safe(e);
            emit(sessionRestoreBlock);
            return;
        }
        try{feedback=new JSONObject(store.metadata("feedback","{}"));}
        catch(Exception unreadable){feedback=new JSONObject();}
        hasSession=session!=null;
        String message=hasSession?"已恢复原账号，正在同步平台信息":"请登录景区子账号";
        if(hasSession){
            // An older build could save a different address before discovering this session.
            try{
                String restoredOrigin=platformOrigin();
                if(!restoredOrigin.equals(savedPlatformOrigin()))persistPlatformOrigin(restoredOrigin);
            }catch(IllegalStateException e){
                message="已恢复原账号，但未能保存原平台地址。请在退出账号前完全关闭应用并重新打开重试";
            }
        }
        try { configureConnection(platformOrigin()); }
        catch(IllegalArgumentException|IllegalStateException e){message=safe(e);}
        sessionRestoreBlock="";
        emit(message);
        if(hasSession)TerminalLicenseManager.get(context).startIfIdle();
    }
    public String sessionRestoreBlock(){return sessionRestoreBlock;}
    String fingerprint(){
        String id=Settings.Secure.getString(context.getContentResolver(),Settings.Secure.ANDROID_ID);
        if(id==null||id.length()<8)throw new IllegalStateException("设备指纹读取失败，请联系平台人员");
        return context.getPackageName()+":"+id;
    }
    String platformOrigin(){
        JSONObject current=session;
        if(current!=null)return TerminalEndpointPolicy.requestOrigin(current.optString("origin"));
        String configured=configOrigin;
        if(!configured.isEmpty())return configured;
        try{return TerminalEndpointPolicy.requestOrigin(savedPlatformOrigin());}
        catch(IllegalArgumentException invalid){return "";} // Let diagnostics repair the address, never pick a substitute host.
    }
    private String savedPlatformOrigin(){
        return context.getSharedPreferences("terminal_connection",Context.MODE_PRIVATE)
            .getString("platformOrigin",TerminalEndpointPolicy.PRODUCTION_ORIGIN);
    }
    private void persistPlatformOrigin(String origin){
        if(!context.getSharedPreferences("terminal_connection",Context.MODE_PRIVATE).edit().putString("platformOrigin",origin).commit())
            throw new IllegalStateException("平台地址保存失败，请重试");
    }
    String platformChangeBlock(){
        String restoring=sessionRestoreBlock;
        if(!restoring.isEmpty())return restoring;
        if(hasSession)return "请先完成原账号同步与回执后退出，再修改平台地址";
        return signingIn?"正在登录，请完成后再修改平台地址":"";
    }
    void savePlatformOrigin(String origin){savePlatformOrigin(origin,null);}
    synchronized void savePlatformOrigin(String origin,Done checked){
        String blocked=platformChangeBlock();
        if(!blocked.isEmpty())throw new IllegalStateException(blocked);
        String normalized=TerminalEndpointPolicy.requestOrigin(origin);
        persistPlatformOrigin(normalized);
        configureConnection(normalized,checked);
    }
    public void attach(Listener value){listener=value;emit(lastStatus);value.communication(communicationStatus());}
    public void detach(Listener value){if(listener==value)listener=null;pauseCamera();}
    private void configureConnection(String origin){configureConnection(TerminalEndpointPolicy.requestOrigin(origin),null);}
    private synchronized void configureConnection(String normalized,Done checked){
        boolean changed=!normalized.equals(configOrigin);
        if(changed){
            endpointEpoch++;
            configOrigin=normalized;
            platformReachability="正在检查平台地址";
            try{appConfig=new JSONObject(context.getSharedPreferences("terminal_app_config",Context.MODE_PRIVATE).getString(normalized,"{}"));}
            catch(Exception ignored){appConfig=new JSONObject();}
        }
        // The public HTTPS check runs even when the device identity is unavailable.
        if(changed||checked!=null)checkAppConfig(checked);
        String device;
        try{device=fingerprint();}
        catch(IllegalStateException unavailable){device="";}
        presence.configure(normalized,device);
    }
    public void sdkAuthorization(String state){presence.sdk(state,"AUTHORIZED".equals(state)?"MODEL_LOADING":"UNAUTHORIZED");}
    public void sdkAuthorization(String state,String validLocalCode){presence.sdk(state,"MODEL_LOADING",validLocalCode);}

    void reportHardwareFingerprintSummary(String summary) {
        presence.hardwareFingerprintSummary(summary);
    }
    // Executed on the dedicated authorization worker. A response can only
    // be consumed by the login and terminal session that sent the request.
    String licenseOwner(){
        JSONObject current=session;
        if(current==null||!hasSession||loginExpired||signingIn||restoringRecords||exitingSession())return "";
        return current.optString("sessionId");
    }
    TerminalLicensePacket.Reply licenseExchange(String owner,String checksum,String locator,String envelope)throws Exception{
        JSONObject current=session;
        PlatformClient connection=client;
        if(owner.isEmpty()||connection==null||current==null||!owner.equals(current.optString("sessionId"))||!owner.equals(licenseOwner()))
            throw new IllegalStateException("请先登录景区子账号");
        JSONObject body=TerminalProtocol.ref(current).put("locator",locator);
        boolean backup=!checksum.isEmpty();
        if(backup)body.put("checksum",checksum).put("envelope",envelope);
        JSONObject result=connection.request(backup?"/api/terminal/license/archive":"/api/terminal/license/find",body);
        if(connection!=client||!owner.equals(licenseOwner()))throw new IllegalStateException("账号已切换，请重试");
        return new TerminalLicensePacket.Reply(result.getString("state"),result.optString("number"),result.optString("envelope"),result.optString("checksum"));
    }
    // Drain already accepted recognition work before entering the vendor
    // activation API. Heartbeats and original-session receipts keep running.
    private volatile boolean changingLicense;
    boolean beginLicenseChange(String owner) throws Exception {
        synchronized(this){
            if(changingLicense||settingsOpen||scanning||owner.isEmpty()||!owner.equals(licenseOwner()))return false;
            changingLicense=true;settingsOpen=true;ready=false;pauseCamera();
        }
        try {
            actor.submit(()->algorithms.call(()->Boolean.TRUE)).get();
            presence.clearPendingSerial();
            if(owner.equals(licenseOwner()))return true;
        } catch(Exception e) {
            endLicenseChange(authorized);throw e;
        }
        endLicenseChange(authorized);return false;
    }
    synchronized void endLicenseChange(boolean valid){
        authorized=valid;ready=false;changingLicense=false;settingsOpen=false;
        actor.execute(()->{nextTick=0;tick();});
    }
    String licenseScope(){
        JSONObject s=session;
        if(s==null||s.optString("origin").isEmpty()||s.optString("fingerprint").isEmpty())return "";
        return s.optString("origin")+"|"+s.optString("fingerprint")+"|"+s.optString("username");
    }
    TerminalLicensePacket.Reply replaceLicense(String owner,String previous,String code,String checksum,
            String locator,String envelope,String proof,boolean checkOnly) throws Exception {
        JSONObject current=session;
        PlatformClient connection=client;
        if(owner.isEmpty()||connection==null||current==null||!owner.equals(current.optString("sessionId"))||!owner.equals(licenseOwner()))
            throw new IllegalStateException("请重新登录原景区账号");
        JSONObject body=TerminalProtocol.ref(current).put("previousChecksum",previous).put("license",code)
            .put("checksum",checksum).put("locator",locator).put("envelope",envelope).put("replacementProof",proof).put("checkOnly",checkOnly);
        JSONObject result;
        try {
            result=connection.request("/api/terminal/license/replace",body);
        } catch(PlatformClient.ApiException e){
            if(e.status==400||e.status==409||e.status==403)throw new IllegalArgumentException(e.getMessage());
            throw e;
        }
        if(connection!=client||!owner.equals(licenseOwner()))throw new IllegalStateException("账号已切换，请重试");
        return new TerminalLicensePacket.Reply(result.getString("state"),result.optString("number"),result.optString("envelope"),result.optString("checksum"));
    }
    public String communicationStatus(){
        String status=presence.status();
        if(!syncConnected()&&!status.contains("已停用")&&!status.contains("设备已删除"))
            return "平台通信：网络断开，等待自动重连";
        return status;
    }
    boolean connectionChecking(){
        return pendingConfig!=null||presence.checking();
    }
    boolean connectionHealthy(){
        return platformReachable()&&presence.online()&&!presence.status().contains("已停用");
    }
    public void retryConnection(){
        if(!sessionRestoreBlock.isEmpty()){actor.execute(this::restoreSession);return;}
        if(configOrigin.isEmpty()){platformReachability="请检查平台连接地址";return;}
        checkAppConfig(null);
        if(presence.needsIdentity()){
            try{presence.configure(configOrigin,fingerprint());}
            catch(IllegalStateException unavailable){/* Retry on the next foreground check. */}
        }else if(!presence.checking())presence.retry();
        if(hasSession)retry();
    }
    public void diagnostics(Stats done){actor.execute(()->{try{
        JSONObject out=presence.diagnostics();
        out.put("checking",connectionChecking()||retryQueued.get());
        out.put("platformReachability",platformReachability()).put("registration",presence.status());
        out.put("deviceName",deviceName()).put("appConfigRevision",appConfig.optLong("revision")).put("syncMode",syncMode()).put("appBlockedReason",appBlockedReason()).put("appVersion",TerminalProtocol.VERSION).put("authorized",authorized).put("hasSession",hasSession)
            .put("loginExpired",loginExpired).put("lastSyncError",lastSyncError).put("sdkReady",libraryReady()).put("modelFailed",libraryFailed()).put("loading",engine.loading())
            .put("algorithmStalled",algorithms.stalled()).put("algorithmStallReason",algorithmStallReason).put("frameAnalysis",engine.diagnostics())
            .put("rosterReady",rosterReady).put("ready",ready()).put("settingsOpen",settingsOpen).put("platformSynced",platformSynced)
            .put("localFaces",store.faces()).put("loadedFaces",loadedFaces).put("loadTotal",loadTotal).put("loadElapsed",loadElapsed)
            .put("lastHeartbeat",lastHeartbeatWall).put("heartbeatAgeSeconds",lastHeartbeat==0?-1:(SystemClock.elapsedRealtime()-lastHeartbeat)/1000)
            .put("pendingEvents",session==null?0:store.pendingCount(session.getString("sessionId")))
            .put("syncStep",syncStep).put("syncStepSeconds",Math.max(0,(SystemClock.elapsedRealtime()-syncStepSince)/1000)).put("lastSyncRequestMs",lastSyncRequestMs).put("lastPersonnelBatchMs",lastPersonnelBatchMs).put("lastPersonnelAckMs",lastPersonnelAckMs).put("syncFailures",syncFailures).put("retrySeconds",Math.max(0,(nextTick-SystemClock.elapsedRealtime()+999)/1000))
            .put("sync",uiProfile());
        // Whitelist only operational counts; no tokens, face features, people or event payloads.
        JSONObject profile=out.getJSONObject("sync");JSONObject counts=new JSONObject();
        for(String key:new String[]{"pendingPeople","pendingReceipts","photoRejected","syncOperations","roster"})if(profile.has(key))counts.put(key,profile.get(key));
        out.put("sync",counts);main.post(()->done.done(out,null));
    }catch(Exception e){main.post(()->done.done(null,"设备诊断暂不可用，请重试"));}});}
    public boolean hasSession(){return hasSession;}
    private Object activeNetwork(){
        if(connectivity==null)return null;
        if(Build.VERSION.SDK_INT>=23){
            Network network=connectivity.getActiveNetwork();
            if(network==null)return null;
            NetworkCapabilities caps=connectivity.getNetworkCapabilities(network);
            return caps!=null&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)?network:null;
        }
        NetworkInfo active=connectivity.getActiveNetworkInfo();
        return active!=null&&active.isConnected()?Integer.valueOf(active.getType()):null;
    }
    private boolean hasCurrentNetwork(long connection){
        if(!canValidateRecognitionNetwork())return false;
        Object active=activeNetwork();
        return active!=null&&active.equals(networkIdentity)&&connection==networkEpoch;
    }
    private boolean canValidateRecognitionNetwork(){return Build.VERSION.SDK_INT>=23;}
    String recognitionNetworkBlock(){
        return canValidateRecognitionNetwork()?"":"人脸核验需要 Android 6.0 或更高版本来验证当前互联网连接。原账号同步、记录补传和 APP 更新仍可使用。";
    }
    private void refreshNetwork(){
        Object active=activeNetwork();
        Object previous=networkIdentity;
        if(java.util.Objects.equals(active,previous))return;
        ready=false;
        networkEpoch++;
        networkIdentity=active;
        // Presence is a heartbeat, not a live route. Refresh pages immediately
        // even when the last successful heartbeat is still in its valid window.
        main.post(()->{Listener view=listener;if(view!=null)view.communication(communicationStatus());});
        pauseCamera();
        if(active==null){
            platformReachability="网络已断开，等待自动重连";
            emit("网络已断开，核验已暂停；待确认记录保留");
        }else {
            platformReachability="正在检查平台地址";
            if(hasSession)TerminalLicenseManager.get(context).networkAvailable();
            emit((previous==null?"网络已恢复":"网络已切换")+"，正在重新确认平台核验条件；就绪后请手动开始核验");
            if(sessionRestoreBlock.isEmpty())retryConnection();
        }
    }
    long startNetworkGeneration(){return networkIdentity==null?-1:networkEpoch;}
    public boolean ready(){return !restoringRecords&&libraryReady()&&canValidateRecognitionNetwork()&&networkIdentity!=null&&readyNetworkEpoch==networkEpoch&&!loginExpired&&appBlockedReason().isEmpty()&&TerminalSdkContract.canStart(ready,platformSynced,settingsOpen,pendingEvents,lastHeartbeat,SystemClock.elapsedRealtime());}
    public String overview(){return overview;}
    public boolean waitingForDecision(){
        if(restoringRecords||!scanning||pendingEvents!=1||!ready||networkIdentity==null||readyNetworkEpoch!=networkEpoch
            ||loginExpired||settingsOpen||algorithms.stalled()||!appBlockedReason().isEmpty())return false;
        if(frameQueued.get())return true;
        // Keep only the current live preview while its displayed decision waits
        // for ACK. ready(), frame() and canRescan() still require zero pending.
        JSONObject outcome=latestOutcome,current=session;
        String eventId=presentedEventId;
        long now=SystemClock.elapsedRealtime();
        return presentedEpoch==viewEpoch&&!eventId.isEmpty()&&eventId.equals(outcome.optString("eventId"))
            &&outcome.optBoolean("persisted")&&!outcome.optBoolean("confirmed")&&outcome.optLong("sequence")>0
            &&(!hasReview()||eventId.equals(reviewOutcome.optString("eventId")))
            &&activeMode==TerminalAppPolicy.VerifyMode.CONTINUOUS&&verifyModes().allows(activeMode)
            &&!signingIn&&!changingLicense&&current!=null&&"ACTIVE".equals(current.optString("state"))
            &&presentedSession.equals(current.optString("sessionId"))&&!presentedSession.isEmpty()
            &&libraryReady()&&platformSynced&&lastHeartbeat>0&&now>=lastHeartbeat&&now-lastHeartbeat<30000
            &&hasCurrentNetwork(readyNetworkEpoch);
    }
    public void foreground(){
        refreshNetwork();
        if(hasSession&&networkIdentity!=null&&!ready())retry();
    }
    private volatile JSONObject uiProfile=new JSONObject();
    private volatile long loadedFaces,loadTotal,loadElapsed;
    public boolean accountRequiresExit(){return uiProfile.optBoolean("accountRequiresExit");}
    public JSONObject uiProfile(){
        try{
            JSONObject profile=new JSONObject(uiProfile.toString());
            if(hasSession&&session!=null)profile.put("pendingEvents",pendingEvents);
            return profile;
        }catch(Exception e){return new JSONObject();}
    }
    public boolean libraryReady(){return authorized&&!libraryResetPending&&engine.ready()&&!libraryFailed();} public boolean libraryFailed(){return modelFailed||algorithms.stalled();}
    public long loadedFaces(){return loadedFaces;} public long loadTotal(){return loadTotal;} public long loadElapsed(){return loadElapsed;}

    // A loading session can guide a face into the frame. It cannot search,
    // send an event or announce a result until ready() passes independently.
    private volatile JSONObject preparingOwner;
    private volatile long lastRestoreProgress;
    private final long runtimeStarted=SystemClock.elapsedRealtime();
    private volatile long restoreStarted,precheckAvailable,restoreFinished,verificationAvailable;
    // Elapsed times and aggregate counts only. Never expose the session or a template.
    String startupTiming(){
        return "Startup runtimeMs="+runtimeStarted+" indexStartMs="+restoreStarted
            +" precheckMs="+precheckAvailable+" indexDoneMs="+restoreFinished
            +" verificationMs="+verificationAvailable+" loaded="+loadedFaces+" total="+loadTotal
            +" precheck="+preparingScan()+" ready="+ready();
    }
    public boolean preparingScan(){
        JSONObject owner=session;
        long now=SystemClock.elapsedRealtime();
        return owner!=null&&owner==preparingOwner&&hasSession&&!ready
            &&"ACTIVE".equals(owner.optString("state"))&&owner.optBoolean("resetDone")
            &&authorized&&!libraryFailed()&&!libraryResetPending&&!signingIn&&!loginExpired
            &&!changingLicense&&!restoringRecords&&!settingsOpen&&!hasReview()&&pendingEvents==0
            &&platformSynced&&uiProfile.optBoolean("precheckAllowed")&&appBlockedReason().isEmpty()
            &&canValidateRecognitionNetwork()&&networkIdentity!=null&&readyNetworkEpoch==networkEpoch
            &&lastHeartbeat>0&&now>=lastHeartbeat&&now-lastHeartbeat<30000
            &&loadTotal>0&&lastRestoreProgress>0&&now>=lastRestoreProgress&&now-lastRestoreProgress<15000
            &&(engine.loading()||engine.ready());
    }
    public boolean canStartScan(){return ready()||preparingScan();}

    public synchronized void beginSettings(Done done){
        if(changingLicense){complete(done,"正在更换激活码，请稍候");return;}
        settingsOpen=true;ready=false;pauseCamera();
        actor.execute(()->{try{
            algorithms.call(()->{if(!ConfigUtils.isConfigExit(context)||!ConfigUtils.initConfig(context))throw new IllegalStateException("算法配置读取失败");return null;});
            complete(done,null);
        }catch(Exception e){settingsOpen=false;complete(done,safe(e));}});
    }
    public void endSettings(){
        actor.execute(()->{try{
            algorithms.call(()->{if(!ConfigUtils.isConfigExit(context)||!ConfigUtils.initConfig(context))throw new IllegalStateException("算法配置读取失败");return null;});
            if(engine.ready())algorithms.call(()->{engine.applySettings();return null;});
            settingsOpen=false;ready=false;nextTick=0;emit("算法设置已读取，正在重新同步平台状态；请手动开始核验");tick();
        }catch(Exception e){ready=false;settingsOpen=false;modelFailed=true;failure(e);}});
    }
    public void authorize(){authorized=true;actor.execute(()->{nextTick=0;tick();});}
    public synchronized boolean startCamera(boolean newRound,TerminalAppPolicy.VerifyMode mode){
        if(!verifyModes().allows(mode))return false;
        activeMode=mode;
        return startCamera(newRound);
    }
    public synchronized void pauseCamera(){scanning=false;viewEpoch++;engine.forgetUnknown();}
    private synchronized boolean startCamera(boolean newRound){
        // A camera interruption must not consume a requested verification round.
        if(newRound)newRoundPending=true;
        refreshNetwork();
        if(!canStartScan()||hasReview())return false;
        long epoch=++viewEpoch;
        scanning=true;
        if(!algorithms.offer(()->{
            synchronized(this){
                if(!scanning||epoch!=viewEpoch)return;
                if(newRoundPending){
                    gate.reset();
                    newRoundPending=false;
                }else gate.interruptFrames();
            }
        })){
            pauseCamera();
            return false;
        }
        return true;
    }
    public boolean visitorLeft(){return gate.vacant();}
    public boolean canRescan(){return scanning&&!matchPending&&ready()&&!hasReview();}
    public void nextAttempt(){
        long epoch=viewEpoch;
        algorithms.offer(()->{
            if(epoch!=viewEpoch||!canRescan())return;
            engine.forgetUnknown();gate.reset();lastFrameHint="";showResult(epoch,"已开始新一轮，请正对镜头保持稳定","",false,"guidance");
        });
    }
    private void connect() throws Exception {client=new PlatformClient(session.getString("origin"));client.token(session.optString("accessToken"));}
    public synchronized void login(String origin,String username,String password,Done done){
        if(changingLicense){complete(done,"正在更换激活码，请稍候");return;}
        if(restoringRecords){complete(done,"正在恢复原会话记录，请稍后再登录");return;}
        String restoring=sessionRestoreBlock;
        if(!restoring.isEmpty()){complete(done,restoring);return;}
        if(signingIn){complete(done,"正在登录，请等待当前结果");return;}
        if(session==null&&!platformReachable()){
            complete(done,"暂时连不上平台，请检查网络后再点登录");
            return;
        }
        signingIn=true;
        pauseCamera();actor.execute(()->{
          PlatformClient next=null;
          try {
            if(session!=null&&(!TerminalEndpointPolicy.samePlatform(origin,session.getString("origin"))||!username.equals(session.getString("username"))))throw new IllegalStateException("请先在原账号完成同步退出，再切换账号或平台");
            next=new PlatformClient(origin);
            JSONObject info=next.request("/api/terminal/login",new JSONObject().put("username",username).put("password",password));
            next.token(info.getString("accessToken"));
            String canonical=info.optString("username");
            if(canonical.isEmpty())throw new IllegalStateException("平台未返回登录账号，请检查平台版本");
            if(session!=null&&!session.getString("username").equals(canonical))throw new IllegalStateException("平台账号与当前会话不一致，请重新验证原账号");
            String fingerprint=fingerprint();
            String sessionOrigin=session==null?next.origin():session.getString("origin");
            boolean changingPlatform=!store.libraryBelongsTo(sessionOrigin);
            String libraryId=store.libraryIdForBind(sessionOrigin);
            JSONObject binding=next.request("/api/terminal/bind",new JSONObject().put("protocolVersion",2).put("fingerprint",fingerprint).put("appVersion",TerminalProtocol.VERSION).put("libraryId",libraryId));
            if(!"SHARED".equals(binding.optString("libraryMode"))||!libraryId.equals(binding.optString("libraryId"))){throw new IllegalStateException("平台未确认共享人员库，请先更新平台");}
            binding.put("origin",sessionOrigin).put("fingerprint",fingerprint).put("username",canonical).put("accessToken",info.getString("accessToken"));
            session=store.bind(binding);
            if(changingPlatform)libraryResetPending=true;
            hasSession=true;client=next;loginExpired=false;renewAt=0;renewalDue=false;lastSyncError="";ready=false;pendingPeople=true;nextTick=0;syncFailures=0;platformSynced=false;rosterReady=false;
            algorithms.offer(gate::reset);
            if(changingPlatform)reviewOutcome=new JSONObject();else refreshReview();
            lastHeartbeat=0;lastHeartbeatWall=0;uiProfile=new JSONObject();overview="账号："+canonical+"\n平台信息：等待同步";
          }catch(Exception e){if(next!=null)next.logout();signingIn=false;String error=safe(e);emit(error);complete(done,error);return;}
          signingIn=false;presence.retry();emit("账号已登录、设备已登记，正在同步平台信息");complete(done,null);
          TerminalLicenseManager.get(context).startIfIdle();
          tick();
        });
    }
    private JSONObject restoreBinding;
    private long restoreBindingAt;
    private void verifySharedBinding() throws Exception {
        if(!session.optString("libraryId").equals(store.metadata("library_id",""))
            ||!TerminalEndpointPolicy.samePlatform(session.optString("origin"),store.metadata("library_origin","")))
            throw new IllegalStateException("共享人员库标识不一致，请联系平台核对，禁止清除数据");
    }
    private void ensureSharedLibrary() throws Exception {
        if("SHARED".equals(session.optString("libraryMode"))){
            // Binding changes replace session on the actor. Avoid two hardware
            // keystore reads per 40 ms slice, and check again before READY.
            long now=SystemClock.elapsedRealtime();
            if(engine.loading()&&restoreBinding==session&&!libraryResetPending&&now-restoreBindingAt<1000)return;
            verifySharedBinding();
            restoreBinding=engine.ready()?null:session;
            restoreBindingAt=now;
            return;
        }
        JSONObject binding=client.request("/api/terminal/bind",new JSONObject().put("protocolVersion",2)
            .put("fingerprint",session.getString("fingerprint")).put("appVersion",TerminalProtocol.VERSION)
            .put("libraryId",store.libraryId(session.getString("origin"))));
        if(!"SHARED".equals(binding.optString("libraryMode"))||!store.metadata("library_id", "").equals(binding.optString("libraryId")))throw new IllegalStateException("请先更新配套平台以启用共享人员库");
        binding.put("origin",session.getString("origin")).put("fingerprint",session.getString("fingerprint"))
            .put("username",session.getString("username")).put("accessToken",session.getString("accessToken")).put("loginGrant",session.optString("loginGrant"));
        session=store.bind(binding);platformSynced=false;pendingPeople=true;ready=false;
    }
    private boolean prepare() throws Exception {
        if(!authorized)throw new IllegalStateException("算法授权未就绪");
        if(algorithms.stalled())throw new IllegalStateException(algorithmStallReason.isEmpty()?"算法操作已超时，已暂停核验；请重启应用，原账号记录保留":algorithmStallReason);
        if(modelFailed)throw new IllegalStateException("算法加载失败，请重启应用后重试；原账号记录已保留");
        if(libraryResetPending){algorithms.call(()->{store.endFaceRestore();engine.invalidateLibrary();return null;});libraryResetPending=false;}
        if(!engine.ready()){
            try{
                ready=false;
                preparingOwner=session;
                TerminalFaceEngine.Progress progress=(loaded,total,elapsed)->{
                    long now=SystemClock.elapsedRealtime();
                    if(loaded==0){
                        restoreStarted=now;
                        precheckAvailable=restoreFinished=verificationAvailable=0;
                    }
                    if(loaded==0||loaded>loadedFaces)lastRestoreProgress=now;
                    loadedFaces=loaded;loadTotal=total;loadElapsed=elapsed;
                    if(loaded==0||loaded==total||now-lastLoadNotice>=500){
                        lastLoadNotice=now;
                        boolean canGuide=preparingScan();
                        if(canGuide&&precheckAvailable==0)precheckAvailable=now;
                        emit(loaded==total?"本地特征加载完成，正在确认核验条件":
                            "正在加载本地特征："+loaded+" / "+total+"，已用时 "+elapsed/1000+" 秒。"
                            +(canGuide?"可先开始扫脸，就绪后自动比对":"无需重新下载照片"));
                    }
                };
                if(!engine.loading()){
                    emit("正在初始化人脸算法，请稍候");presence.sdk("AUTHORIZED","MODEL_LOADING");
                    algorithms.call(()->{if(!ConfigUtils.isConfigExit(context)||!ConfigUtils.initConfig(context))throw new IllegalStateException("算法配置读取失败");return null;});
                    algorithms.call(()->{engine.init(context,store,progress);return null;});
                }
                algorithms.call(()->{engine.restoreBatch(store,progress);return null;});
                if(!engine.ready())return false;
                restoreBinding=null;
                if("SHARED".equals(session.optString("libraryMode")))verifySharedBinding();
                algorithms.call(()->{engine.applySettings();return null;});presence.sdk("AUTHORIZED","READY");
                restoreFinished=SystemClock.elapsedRealtime();
            }catch(Exception|LinkageError e){preparingOwner=null;restoreBinding=null;modelFailed=true;presence.sdk("AUTHORIZED","ERROR");throw new IllegalStateException("算法加载失败："+safe(e));}
        }
        if(!session.optBoolean("resetDone")){
            if(!"SHARED".equals(session.optString("libraryMode")))algorithms.call(()->{engine.reset(store);return null;});
            JSONObject ack=client.request("/api/terminal/recovery/reset/ack",TerminalProtocol.ref(session));
            if(!ack.optBoolean("acknowledged"))throw new IllegalStateException("本地人员库就绪尚未获平台确认");
            store.resetDone(session.getString("sessionId"));session=store.active();
        }
        return true;
    }
    private boolean canSyncWhileVerifying(){
        return uiProfile.optBoolean("verificationDuringSync")&&ready()&&!signingIn&&!changingLicense&&!exitingSession();
    }
    private void syncPeople(boolean cleanupOnly) throws Exception {
        if(personnelInFlight)return;
        long started=SystemClock.elapsedRealtime();
        if(cleanupOnly||!canSyncWhileVerifying()){
            try{syncPeopleBatch(cleanupOnly);}finally{lastPersonnelBatchMs=SystemClock.elapsedRealtime()-started;}
            return;
        }
        if(matchPending||started<personnelRetryAt)return;
        final JSONObject owner=session;
        final JSONObject snapshot=new JSONObject(owner.toString());
        final PlatformClient api=client;
        final long network=networkEpoch;
        final String mode=syncMode();
        final TerminalSyncSchedule.Access access=new TerminalSyncSchedule.Access(actor,
            ()->owner==session&&api==client&&network==networkEpoch&&hasCurrentNetwork(network)&&canSyncWhileVerifying(),
            ()->matchPending);
        personnelInFlight=true;
        personnel.execute(()->{
            Throwable failure=null;
            try{
                syncPeopleBatch(false,api,snapshot,mode,access);
            }catch(Exception|LinkageError e){failure=e;}
            final Throwable issue=failure;
            actor.execute(()->{
                personnelInFlight=false;
                long now=SystemClock.elapsedRealtime();
                lastPersonnelBatchMs=now-started;
                if(owner!=session||api!=client||network!=networkEpoch||issue instanceof TerminalSyncSchedule.Expired){
                    personnelFailures=0;personnelRetryAt=0;
                    return;
                }
                if(issue==null){personnelFailures=0;personnelRetryAt=0;return;}
                if(markLoginExpired(issue))return;
                // A slow photo or a busy personnel API must not expire the
                // separate live heartbeat. SDK, journal and protocol errors
                // still require recovery before the next verification.
                boolean transientFailure=issue instanceof PlatformClient.ApiException
                    ? ((PlatformClient.ApiException)issue).status==429||((PlatformClient.ApiException)issue).status==503
                    : issue instanceof java.io.IOException;
                if(!transientFailure||!libraryReady())ready=false;
                personnelFailures=Math.min(8,personnelFailures+1);
                personnelRetryAt=now+TerminalSyncSchedule.delay(true,personnelFailures,jitter.nextInt(5000),mode);
                lastSyncError=safe(issue);
                emit((ready()?"已同步人员可联网核验，其他人员稍后重试":"人员同步暂未完成，核验已暂停")+"。"+lastSyncError);
            });
        });
    }
    private String photoRevision(JSONObject task) throws Exception {
        String revision=task.optString("photoRevision","");
        // Older platforms only identify a target generation. Upgrade platform first.
        return revision.isEmpty()?"target:"+task.getString("targetHash"):"photo:"+revision;
    }
    private void rejectPhoto(JSONObject task,JSONObject ack,String reason) throws Exception {
        long user=task.getLong("userId");
        // Save before cleanup: even if cleanup fails, the next attempt must not download again.
        store.rejectPhoto(session.getString("origin"),user,photoRevision(task),reason);
        algorithms.call(()->{engine.delete(store,user);return null;});
        lastPhotoIssue=task.optString("personName","待核对人员")+"："+reason;
        ack.put("applied",false).put("photoRejected",true).put("localFaceRemoved",true).put("error",lastPhotoIssue);
        emit("正在同步人员信息…");
    }
    private void syncPeopleBatch(boolean cleanupOnly) throws Exception {
        syncPeopleBatch(cleanupOnly,client,session,syncMode(),null);
    }
    private void syncPeopleBatch(boolean cleanupOnly,PlatformClient client,JSONObject session,
                                 String requestedMode,TerminalSyncSchedule.Access access) throws Exception {
        int requestedLimit=TerminalSyncSchedule.batchLimit(requestedMode);
        JSONObject request=TerminalProtocol.ref(session).put("pageSize",requestedLimit);
        if(cleanupOnly)request.put("cleanupOnly",true);
        JSONObject batch=client.request("/api/terminal/recovery/sync",request);
        JSONArray tasks=batch.getJSONArray("items");
        String mode=batch.optString("syncMode",requestedMode);
        boolean paused="PAUSE_NEW".equals(mode)&&"ACTIVE".equals(session.optString("state"));
        TerminalSyncSchedule.local(access,()->{
            if(cleanupOnly)emptyCleanupPage=tasks.length()==0;
            if(tasks.length()>0){
                if(access==null)ready=false;
                pausedSyncProbeAt=0;deferredProbeAt=0;
            }else if(cleanupOnly){
                ready=false;
            }else if(paused){
                pausedSyncProbeAt=SystemClock.elapsedRealtime()+TerminalSyncSchedule.PAUSED_EMPTY_PROBE_MILLIS;
            }else{
                // The shared-library cursor can advance over a whole batch
                // without producing a delivery. Pace these probes until a
                // new heartbeat clears the marker or the server returns work.
                pendingPeople="ACTIVE".equals(session.optString("state"))&&uiProfile.optBoolean("deferredSync");
                deferredProbeAt=pendingPeople?SystemClock.elapsedRealtime()
                    +Math.max(1000L,TerminalSyncSchedule.delay(true,0,jitter.nextInt(5000),mode)):0;
                pausedSyncProbeAt=0;
            }
            return null;
        });
        long batchStarted=SystemClock.elapsedRealtime();
        JSONArray receipts=new JSONArray();Exception failure=null;
        PlatformClient.PhotoDeferredException deferred=null;
        java.util.Map<Long,java.io.IOException> photoFailures=new java.util.LinkedHashMap<>();
        java.util.Map<Long,Long> appliedUsers=new java.util.HashMap<>();
        for(int i=0;i<tasks.length()&&i<requestedLimit;i++){
            if(i>0&&SystemClock.elapsedRealtime()-batchStarted>TerminalSyncSchedule.batchBudgetMillis(mode))break;
            JSONObject task=tasks.getJSONObject(i);
            String op=task.getString("operation");
            // An older platform may ignore cleanupOnly on the request.
            if((cleanupOnly||(deferred!=null&&deferred.pauseDownloads))&&!"DELETE".equals(op)&&!"DISCARD".equals(op))continue;
            if(access==null)emit("正在同步人员，本批第"+(i+1)+"项；本地已保存特征："+store.faces());
            else if(i>0&&access.shouldYield()&&"UPSERT".equals(op))break;
            JSONObject ack=TerminalProtocol.ref(session);
            long taskId=task.getLong("taskId");
            ack.put("taskId",taskId).put("receipt",task.getString("receipt")).put("targetHash",task.getString("targetHash")).put("grantGeneration",task.getLong("grantGeneration"));
            try {
                long user=task.getLong("userId");
                if("UPSERT".equals(op)){
                    String rejected=TerminalSyncSchedule.local(access,()->store.rejectedPhoto(session.getString("origin"),user,photoRevision(task)));
                    if(!rejected.isEmpty()&&!PlatformClient.legacyPhotoSourceFailure(rejected)){
                        TerminalSyncSchedule.local(access,()->{rejectPhoto(task,ack,rejected);return null;});receipts.put(ack);continue;
                    }
                    String hash=task.getString("targetHash");
                    if(!TerminalSyncSchedule.local(access,()->algorithms.call(()->engine.reuse(store,user,hash)))){
                        byte[] photo;
                        try {photo=client.photo(task.getString("photoUrl"));}
                        catch(PlatformClient.PhotoFileUnavailableException e){
                            // No successful UPSERT or local removal yet. The server schedules
                            // this delivery's retries and issues a separate DELETE if needed.
                            receipts.put(ack.put("applied",false).put("photoFailureProof",e.proof).put("error",safe(e)));
                            continue;
                        }
                        catch(PlatformClient.PhotoDeferredException e){
                            // A negative receipt spends a person's retry allowance. Leave the
                            // delivery pending and give revocations a slice even after a timeout.
                            deferred=e;
                            if(e.pauseDownloads)batchStarted=SystemClock.elapsedRealtime();
                            continue;
                        }
                        catch(java.io.IOException e){
                            if(e instanceof PlatformClient.PhotoException&&((PlatformClient.PhotoException)e).rejected)throw e;
                            ack.put("applied",false).put("error",safe(e));
                            receipts.put(ack);photoFailures.put(taskId,e);
                            if(access==null)emit("人员照片暂未下载："+task.optString("personName","待核对人员")+"；"+safe(e)+"\n本项保留失败回执，继续本批其他任务，未达到就绪条件前不放行");
                            continue;
                        }
                        try{
                            TerminalSyncSchedule.local(access,()->algorithms.call(()->{engine.upsert(store,user,hash,photo);return null;}));
                        }finally{java.util.Arrays.fill(photo,(byte)0);}
                    }
                }
                else if("DELETE".equals(op))TerminalSyncSchedule.local(access,()->algorithms.call(()->{engine.delete(store,user);return null;}));
                else if(!"DISCARD".equals(op))throw new IllegalStateException("未知人员同步任务");
                if("UPSERT".equals(op))appliedUsers.put(taskId,user);
                ack.put("applied",true);
            }catch(TerminalSyncSchedule.Expired expired){
                // No negative receipt for an interrupted local operation.
                break;
            }catch(TerminalFaceEngine.PhotoRejectedException|PlatformClient.PhotoException e){
                try{TerminalSyncSchedule.local(access,()->{rejectPhoto(task,ack,safe(e));return null;});}
                catch(TerminalSyncSchedule.Expired expired){break;}
                catch(Exception removal){ack.put("applied",false).put("error","照片拒绝结果或旧特征清理尚未完成："+safe(removal));receipts.put(ack);failure=removal;break;}
                receipts.put(ack);continue;
            }catch(Exception e){
                ack.put("applied",false).put("error",safe(e));receipts.put(ack);if(failure==null)failure=e;
                // An individual transfer failure is not success and must not starve unrelated tasks.
                // A broken SDK/store still stops this batch; do not keep invoking an invalid index.
                if(algorithms.stalled()||!engine.ready()||!(e instanceof java.io.IOException))break;
                continue;
            }
            receipts.put(ack);
        }
        if(receipts.length()>0){
            long ackStarted=SystemClock.elapsedRealtime();
            try{
                JSONArray results=confirmPeople(receipts,client,session);
                if(results.length()!=receipts.length())throw new IllegalStateException("平台批量回执数量不一致，保留本地特征并重试");
                for(int i=0;i<results.length();i++){
                    JSONObject result=results.getJSONObject(i);
                    JSONObject receipt=receipts.getJSONObject(i);
                    long taskId=receipt.getLong("taskId");
                    boolean matched=result.optLong("taskId")==taskId;
                    if(matched&&result.optBoolean("acknowledged")){
                        lastPeopleConfirmedAt=SystemClock.elapsedRealtime();
                        if(result.optBoolean("superseded"))photoFailures.remove(taskId);
                        else if(appliedUsers.containsKey(taskId)){
                            long updated=appliedUsers.get(taskId);
                            TerminalSyncSchedule.local(access,()->{gate.memberUpdated(updated);return null;});
                        }
                    }else if(matched&&!receipt.optString("photoFailureProof").isEmpty()
                        &&result.optBoolean("photoFailureRecorded")&&result.optBoolean("retryRequired")){
                        // Still pending. A scheduled per-file retry must not pause healthy
                        // downloads or imply the old template has been removed.
                        TerminalSyncSchedule.local(access,()->{pendingPeople=true;return null;});
                    }else if(failure==null){
                        String message=matched?result.optString("message").trim():"";
                        throw new IllegalStateException(message.isEmpty()?"人员任务回执尚未确认，将自动重试":message);
                    }
                }
            }finally{lastPersonnelAckMs=SystemClock.elapsedRealtime()-ackStarted;}
        }
        if(failure!=null)throw failure;
        if(!photoFailures.isEmpty())throw photoFailures.values().iterator().next();
        if(deferred!=null)throw deferred;
    }
    private JSONArray confirmPeople(JSONArray receipts) throws Exception {
        return confirmPeople(receipts,client,session);
    }
    private JSONArray confirmPeople(JSONArray receipts,PlatformClient client,JSONObject session) throws Exception {
        try {
            return client.request("/api/terminal/recovery/sync/ack-batch",
                TerminalProtocol.ref(session).put("items",receipts)).getJSONArray("items");
        } catch (PlatformClient.ApiException conflict) {
            if(conflict.status!=409)throw conflict;
        }
        // The server commits the batch prefix before reporting an item conflict.
        // Replaying that prefix is idempotent and still lets later items finish.
        JSONArray results=new JSONArray();
        for(int i=0;i<receipts.length();i++){
            JSONObject receipt=receipts.getJSONObject(i);
            long taskId=receipt.getLong("taskId");
            try {
                results.put(client.request("/api/terminal/recovery/sync/ack",receipt).put("taskId",taskId));
            } catch (PlatformClient.ApiException conflict) {
                if(conflict.status!=409)throw conflict;
                results.put(new JSONObject().put("taskId",taskId).put("acknowledged",false).put("message",conflict.getMessage()));
            }
        }
        return results;
    }
    public boolean hasReview(){return !reviewOutcome.optString("eventId").isEmpty();}
    public JSONObject reviewOutcome(){return reviewOutcome;}
    private void refreshReview() throws Exception {
        reviewOutcome=session==null?new JSONObject():store.review(session.getString("sessionId"));
    }
    public void finishReview(String eventId,Done done){
        final String sessionId=currentSessionId();
        actor.execute(()->{try{
            if(sessionId.equals(currentSessionId())&&eventId.equals(reviewOutcome.optString("eventId"))&&!reviewOutcome.optString("result").isEmpty()){
                store.clearReview(sessionId,eventId);
                if(!eventId.equals(latestOutcome.optString("eventId"))||latestOutcome.optLong("sequence")<=0)latestOutcome=reviewOutcome;
                refreshReview();
                if(exitingSession())nextTick=0;
                emit(lastStatus);
            }else{
                complete(done,"该笔记录尚未确认或已变更，请重新打开核对");
                return;
            }
            complete(done,null);
            if(exitingSession())tick();
        }catch(Exception e){complete(done,safe(e));}});
    }
    private void acknowledge(JSONObject e,JSONObject response) throws Exception {
        JSONObject ack=TerminalProtocol.ref(e).put("eventId",e.getString("eventId")).put("sequence",e.getLong("sequence")).put("receipt",response.getString("receipt"));
        if(!client.request("/api/terminal/recovery/events/ack",ack).optBoolean("acknowledged"))throw new IllegalStateException("核验回执尚未确认");
        store.confirmed(e);
        eventRevision++;
        pendingEvents=store.pendingCount(session.getString("sessionId"));
        if(e.optString("eventId").equals(latestOutcome.optString("eventId"))){
            latestOutcome=new JSONObject(latestOutcome.toString()).put("confirmed",true);
            emit(lastStatus);
        }
    }
    private void upload() throws Exception {
        String id=currentSessionId();
        if(!id.equals(uploadSessionId)){uploadSessionId=id;uploadCursor=0;}
        java.util.List<JSONObject> events=store.pending(id,uploadCursor);
        if(events.isEmpty()&&uploadCursor>0){
            uploadCursor=0;
            events=store.pending(id,0);
        }
        PlatformClient.ApiException conflict=null;
        long started=SystemClock.elapsedRealtime();
        for(JSONObject event:events){
            try{uploadEvent(event);}
            catch(PlatformClient.ApiException error){
                boolean malformed=error.status==400&&error.code==40001;
                if(error.status!=409&&!malformed)throw error;
                // The recovery route cannot decode this journal row. Keep it
                // pending, but do not block later rows or revoke-only sync.
                if(conflict==null){
                    conflict=malformed?new PlatformClient.ApiException(409,error.code,
                        "平台无法读取本机第 "+event.getLong("sequence")+" 条记录，请联系管理员从原备份核对"):error;
                }
            }
            uploadCursor=event.getLong("sequence");
            // A healthy burst can fill a page. Under weak networks, let the
            // actor service sync and exit work between durable journal rows.
            if(SystemClock.elapsedRealtime()-started>=TerminalSyncSchedule.batchBudgetMillis("STANDARD"))break;
        }
        if(conflict!=null)throw conflict;
    }
    private void uploadEvent(JSONObject event) throws Exception {
        if(event.optBoolean("localPayloadUnreadable")){
            throw new PlatformClient.ApiException(409,0,"本机第 "+event.getLong("sequence")+" 条记录无法读取，请联系管理员从原备份核对");
        }
        JSONObject result=event.optJSONObject("savedResponse");
        event.remove("savedResponse");
        if(event.optBoolean("localReceiptUnreadable")||event.optBoolean("localReceiptLookup")){
            String resultCode=event.optString("localReceiptResult"),reason=event.optString("localReceiptReason");
            boolean archived=event.optBoolean("localArchivedReceipt");
            event.remove("localArchivedReceipt");
            event.remove("localReceiptUnreadable");
            event.remove("localReceiptLookup");
            event.remove("localReceiptResult");
            event.remove("localReceiptReason");
            result=readOriginalReceipt(event,resultCode,reason);
            if(!archived&&"PASS".equals(result.optString("result"))&&!hasReview())store.requireReview(currentSessionId(),event.getString("eventId"));
            store.receipt(event,result);
            eventRevision++;
        }else if(result==null){
            result=client.request("/api/terminal/recovery/events",event);
            TerminalProtocol.validateReceipt(event,result);
            if("PASS".equals(result.optString("result"))&&!hasReview())store.requireReview(currentSessionId(),event.getString("eventId"));
            store.receipt(event,result);
            eventRevision++;
        }
        refreshReview();
        rememberRecoveredOutcome(event,result);
        try{acknowledge(event,result);}
        catch(PlatformClient.ApiException error){
            if(error.code!=PlatformClient.ApiException.RECEIPT_MISMATCH)throw error;
            JSONObject original=readOriginalReceipt(event,result.optString("result"),result.optString("reason"));
            store.receipt(event,original);
            eventRevision++;
            rememberRecoveredOutcome(event,original);
            acknowledge(event,original);
        }
        if(hasReview()){refreshReview();emit(lastStatus);}
    }
    private JSONObject readOriginalReceipt(JSONObject event,String expectedResult,String expectedReason) throws Exception {
        JSONObject lookup=new JSONObject(event.toString()).put("lookupOnly",true);
        JSONObject original=client.request("/api/terminal/recovery/events",lookup);
        TerminalProtocol.validateReceipt(event,original);
        if((!expectedResult.isEmpty()&&!expectedResult.equals(original.optString("result")))||
            (!expectedReason.isEmpty()&&!expectedReason.equals(original.optString("reason")))){
            throw new PlatformClient.ApiException(409,0,"原核验结果与平台记录不一致，请联系管理员核对第 "+event.getLong("sequence")+" 条记录");
        }
        return original;
    }
    private void rememberRecoveredOutcome(JSONObject event,JSONObject result) throws Exception {
        // Replaying an already saved receipt may repeatedly fail on a weak link.
        // Invalidate reports only when a receipt or its confirmation is persisted.
        if(event.optString("eventId").equals(latestOutcome.optString("eventId"))){
            latestOutcome=new JSONObject(result.toString()).put("occurredAt",event.optString("occurredAt"))
                    .put("matchedFace",event.optLong("userId")>0).put("confirmed",false);
            emit(lastStatus);
        }
    }
    private boolean syncWorkDue(long now){
        return pendingPeople&&(!"ACTIVE".equals(session.optString("state"))
            ||now>=("PAUSE_NEW".equals(syncMode())?pausedSyncProbeAt:deferredProbeAt));
    }
    private void heartbeat(boolean allowReady) throws Exception {
        long connection=networkEpoch;
        pendingEvents=store.pendingCount(session.getString("sessionId"));
        JSONObject request=TerminalProtocol.ref(session).put("appVersion",TerminalProtocol.VERSION).put("keepLogin",renewAt==0)
            .put("sdkStatus",!authorized?"UNAUTHORIZED":libraryFailed()?"ERROR":libraryReady()?"READY":"MODEL_LOADING").put("localFaces",store.faces()).put("pendingEvents",pendingEvents);
        long requestStarted=SystemClock.elapsedRealtime();
        JSONObject result=client.request("/api/terminal/heartbeat",request);
        acceptAppConfig(client.origin(),result.optJSONObject("appConfig"),false);
        lastSyncRequestMs=SystemClock.elapsedRealtime()-requestStarted;
        JSONObject profile=result.optJSONObject("profile"),messages=result.optJSONObject("feedback");
        platformSynced=profile!=null&&profile.optLong("scenicId")>0&&!profile.optString("scenicName").isEmpty()
            &&profile.optLong("deviceId")==session.optLong("deviceId")
            &&profile.optString("accountName").equals(session.optString("username"))&&messages!=null;
        if(!platformSynced){ready=false;overview="平台信息未完整同步，请更新配套平台后重试";throw new IllegalStateException(overview);}
        if(acceptExitCommand(result))return;
        rememberLogin(result.optJSONObject("loginGrant"));
        JSONObject nextProfile=new JSONObject(profile.toString()).put("localFaces",store.faces()).put("pendingPeople",result.optLong("pendingPeople")).put("pendingReceipts",result.optLong("pendingReceipts")).put("sdkReady",libraryReady()).put("pendingEvents",pendingEvents).put("platformSynced",true);
        if(result.has("roster"))nextProfile.put("roster",result.getJSONObject("roster"));
        if(result.has("syncOperations"))nextProfile.put("syncOperations",result.getJSONObject("syncOperations"));
        if(result.has("photoRejected"))nextProfile.put("photoRejected",result.getLong("photoRejected"));
        JSONObject operations=result.optJSONObject("syncOperations"),previousOperations=uiProfile.optJSONObject("syncOperations");
        long previousDeletes=previousOperations==null?0:previousOperations.optLong("delete");
        if((operations!=null&&operations.optLong("delete")>previousDeletes)||result.optLong("pendingReceipts")>uiProfile.optLong("pendingReceipts")){
            pausedSyncProbeAt=0;deferredProbeAt=0;
            if(operations!=null&&operations.optLong("delete")>previousDeletes)personnelRetryAt=0;
        }
        nextProfile.put("serverTime",result.optString("serverTime"))
            .put("precheckAllowed","ACTIVE".equals(result.optString("state"))&&result.optBoolean("rosterReady")
                &&!result.optBoolean("cleanupPending",true)&&!result.optBoolean("exitRequested")
                &&!result.optBoolean("accountRequiresExit")&&result.optString("accountBlockedReason").isEmpty()
                &&result.optString("appBlockedReason").isEmpty())
            .put("accountRequiresExit",result.optBoolean("accountRequiresExit"))
            .put("accountBlockedReason",result.optString("accountBlockedReason"));
        boolean allowBackground=result.optBoolean("productionReady")&&result.optBoolean("verificationDuringSync");
        boolean queued=result.optLong("pendingSync")>0||result.optLong("pendingPeople")>0||result.optLong("pendingReceipts")>0;
        nextProfile.put("verificationDuringSync",allowBackground)
            .put("deferredSync",result.optBoolean("deferredSync"));
        uiProfile=nextProfile;
        feedback=messages;
        try{store.metadata("feedback",feedback.toString(),true);}
        catch(RuntimeException unavailable){/* The live platform response remains authoritative. */}
        long received=SystemClock.elapsedRealtime();
        platformClock=TerminalPlatformClock.fromHeartbeat(result.optString("serverTime"),received);
        lastHeartbeat=received;lastHeartbeatWall=System.currentTimeMillis();
        rosterReady=result.optBoolean("rosterReady");
        pendingPeople=queued;
        boolean currentConnection=hasCurrentNetwork(connection);
        readyNetworkEpoch=connection;
        ready=allowReady&&!restoringRecords&&libraryReady()&&currentConnection&&result.optBoolean("productionReady")&&(!pendingPeople||allowBackground)&&"ACTIVE".equals(session.optString("state"))&&pendingEvents==0;
        if(allowReady&&libraryReady())preparingOwner=null;
        if(ready()&&restoreFinished>0&&verificationAvailable==0)verificationAvailable=SystemClock.elapsedRealtime();
        if(!currentConnection&&canValidateRecognitionNetwork())main.post(this::refreshNetwork);
        String rule=profile.optString("ruleType");
        rule="NORMAL".equals(rule)?"常规核验":"SINGLE_POINT".equals(rule)?"单景点核验":rule;
        overview="景区："+profile.optString("scenicName")+"\n设备："+profile.optString("deviceName")
            +"\n账号："+profile.optString("accountName")+" · 规则："+rule
            +"\n平台配置：已同步 · 人员清单："+(result.optBoolean("rosterReady")?"已生成":"生成中")
            +"\n本地已保存特征："+store.faces()+" · 待同步："+result.optLong("pendingPeople")+" · 待回执："+result.optLong("pendingReceipts")
            +"\n待确认入园记录："+pendingEvents
            +"\n人员库："+("SHARED".equals(session.optString("libraryMode"))?"同平台共享 · 换账号保留":"旧版会话库")
            +"\n算法授权："+(!authorized?"未就绪":libraryReady()?"已授权 · 人员库已就绪":"已授权 · 正在准备人员库")+" · APP："+TerminalProtocol.VERSION
            +"\n平台状态更新时间："+result.optString("serverTime");
        String stage=TerminalSyncSchedule.stage(ready(),rosterReady,engine.ready(),result.optLong("pendingPeople"),result.optLong("pendingReceipts"),pendingEvents);
        if(!appBlockedReason().isEmpty())stage=appBlockedReason();
        else if(!result.optString("appBlockedReason").isEmpty())stage=result.optString("appBlockedReason");
        else if(!result.optString("accountBlockedReason").isEmpty())stage=result.optString("accountBlockedReason");
        else if(!authorized)stage="平台信息已同步，算法授权未就绪；可查看人员任务和核验记录";
        else if(ready()&&allowBackground&&(pendingPeople||!rosterReady))stage="已同步人员可联网核验，其他人员"+("PAUSE_NEW".equals(syncMode())?"等待平台恢复下发，撤权与回执继续处理":"正在后台同步");
        else if(!rosterReady&&result.optJSONObject("roster")!=null)stage=result.getJSONObject("roster").optString("message",stage);
        else if(pendingPeople&&"PAUSE_NEW".equals(syncMode()))stage="平台已暂停下发新照片，撤权与回执继续处理；等待管理员恢复人员同步";
        else if(!canValidateRecognitionNetwork())stage=recognitionNetworkBlock();
        syncStep(!authorized?"平台信息已同步，等待算法授权":ready()?(pendingPeople||!rosterReady?"后台同步人员，已同步人员可联网核验":"同步完成"):!rosterReady?"等待平台生成人员清单":!engine.ready()?"加载本地特征":pendingPeople?"同步人员及回执":pendingEvents>0?"确认入园记录":"等待平台核验条件确认");
        emit(stage);
    }
    public boolean exitingSession(){
        JSONObject current=session;
        if(current==null)return false;
        String state=current.optString("state");
        return "DRAINING".equals(state)||"PAUSING".equals(state);
    }
    // Called only from authenticated heartbeat or the original recovery
    // session. Public configuration must never sign out the current operator.
    private boolean acceptExitCommand(JSONObject result) throws Exception {
        String owner=session.getString("sessionId");
        if(!result.optBoolean("exitRequested")||owner.isEmpty()||!owner.equals(result.optString("exitSessionId")))return false;
        pauseForExit();
        emit("平台请求退出当前账号，正在确认原账号入园记录与人员回执");
        return true;
    }
    private String exitProbeOwner="";
    private long nextExitProbe;
    private boolean probeExitCommand() throws Exception {
        String owner=currentSessionId();
        long now=SystemClock.elapsedRealtime();
        if(owner.equals(exitProbeOwner)&&(platformSynced&&!loginExpired||now<nextExitProbe))return false;
        exitProbeOwner=owner;
        nextExitProbe=now+15000;
        JSONObject result;
        try{
            // Read-only recovery command. Does not require the staff JWT,
            // reset acknowledgement, model loading or a new personnel delivery.
            result=client.request("/api/terminal/recovery/exit-status",TerminalProtocol.ref(session));
        }catch(java.io.IOException unavailable){
            // Older platforms and transient outages must not prevent the
            // original revocation/receipt path or a normal authenticated login.
            return false;
        }
        return acceptExitCommand(result);
    }
    private void tick(){syncTurn(false);}
    private void syncTurn(boolean manual){
        if(!sessionRestoreBlock.isEmpty()||session==null||signingIn)return;
        // The 1 s timer can wake an active scanner before an older idle poll.
        // Never override a failed request's backoff, exit or receipt recovery.
        long heartbeatAge=SystemClock.elapsedRealtime()-lastHeartbeat;
        boolean activeScan=scanning&&ready()&&uiProfile.optBoolean("verificationDuringSync");
        if(SystemClock.elapsedRealtime()<nextTick&&!(activeScan&&syncFailures==0&&heartbeatAge>=5000))return;
        if(activeScan&&matchPending&&heartbeatAge<7000)return;
        // Let the bounded, saved-receipt retries run first. A second journal
        // request competing with them could pause a healthy live preview.
        if(!frameQueued.get()&&waitingForDecision()&&SystemClock.elapsedRealtime()-presentedAt<6000)return;
        boolean sdkWork=authorized&&!settingsOpen;
        boolean failed=false;
        String receiptProblem="";
        try {
            if(restoringRecords){
                if(backupRunning){
                    // Do not upload partially merged pages or advance logout.
                    // Revocations and personnel receipts still need servicing.
                    if(sdkWork&&session.optBoolean("resetDone")&&prepare())syncPeople(true);
                    emit("正在恢复原会话记录，核对完成前暂停核验");
                    return;
                }
                syncStep("重新读取已恢复的记录和回执");
                reloadRestoredJournal();
            }
            syncStep("上传并确认本机入园记录");
            long beforeUpload=pendingEvents;
            try{upload();}
            catch(Exception error){
                failed=true;ready=false;receiptProblem=TerminalMessages.recoveryGuidance(safe(error));
                markLoginExpired(error);
                if(sdkWork&&session.optBoolean("resetDone")&&prepare()){
                    syncStep("处理原会话撤权及人员回执");
                    syncPeople(true);
                }
                emit("入园记录仍待确认："+receiptProblem+"。原会话和记录保留，等待重试");
                return;
            }
            String state=session.getString("state");
            if("ACTIVE".equals(state)&&probeExitCommand())return;
            if("ACTIVE".equals(state)&&!loginExpired&&pendingEvents>0&&pendingEvents<beforeUpload){
                // Give a successful partial journal page another turn before
                // background photos can put the whole session into backoff.
                ready=false;
                emit("正在确认入园记录，剩余 "+pendingEvents+" 条");
                return;
            }
            if(personnelInFlight&&exitingSession()){
                emit("等待本批人员同步结束后继续原账号退出");
                return;
            }
            if("DRAINING".equals(state)){
                if(sdkWork&&!hasReview()&&pendingEvents==0&&engine.loading()&&!modelFailed&&!algorithms.stalled()&&SystemClock.elapsedRealtime()<nextDrainReleaseProbe&&!prepare())return;
                finishDrain();return;
            }
            if("PAUSING".equals(state)){
                if(!session.optBoolean("resetDone")&&!"SHARED".equals(session.optString("libraryMode"))){
                    if(!sdkWork){emit("等待算法授权或关闭算法设置，人员库就绪后继续退出");return;}
                    syncStep("完成原账号人员库确认");
                    if(!prepare())return;
                }
                syncStep("请求平台确认退出屏障");drain();finishDrain();return;
            }
            renewLoginIfNeeded();
            if(loginExpired){
                ready=false;
                if(sdkWork&&session.optBoolean("resetDone")&&prepare()){
                    syncStep("处理原会话撤权及人员回执");
                    syncPeople(true);
                }
                return;
            }
            syncStep("核对平台人员库绑定");ensureSharedLibrary();
            // A previously positive heartbeat can expire during sleep.
            // Refresh it before a blocking photo pull on the journal actor.
            if(manual||!platformSynced||(!ready()&&SystemClock.elapsedRealtime()-lastHeartbeat>=10000)){syncStep("验证登录与获取业务心跳");heartbeat(sdkWork&&session.optBoolean("resetDone")&&libraryReady());}
            if(exitingSession()||!sdkWork)return;
            boolean restoringLibrary=!libraryReady()||!session.optBoolean("resetDone");
            syncStep("初始化算法与加载本地特征");if(!prepare())return;presence.sdk("AUTHORIZED",engine.ready()?"READY":"ERROR");
            // Recheck the freshly restored library before requesting photos.
            // Only a fresh positive platform response can unlock background mode.
            boolean refreshedAfterRestore=restoringLibrary&&pendingEvents==0;
            if(refreshedAfterRestore){
                syncStep("获取平台核验条件");
                heartbeat(true);
                if(exitingSession())return;
            }
            boolean requested=syncWorkDue(SystemClock.elapsedRealtime());
            if(requested){syncStep("下载人员并确认回执");syncPeople(false);}
            syncStep("获取平台核验条件");
            // Do not immediately repeat the post-restore heartbeat for a
            // newly scheduled background photo. A blocking pull may need one.
            if((!refreshedAfterRestore||(requested&&!ready)||SystemClock.elapsedRealtime()-lastHeartbeat>=5000)
                &&TerminalSyncSchedule.heartbeatDue(lastHeartbeat,SystemClock.elapsedRealtime(),pendingPeople,rosterReady,ready)){
                heartbeat(true);
                if(exitingSession())return;
                // A staff photo correction can arrive during an idle period.
                // Start its first page now, without waiting a second poll.
                if(!requested&&ready()&&uiProfile.optBoolean("verificationDuringSync")&&syncWorkDue(SystemClock.elapsedRealtime()))
                    syncPeople(false);
            }
            try{cleanupConfirmedRecords();if(personnelFailures==0)lastSyncError="";}
            catch(RuntimeException maintenanceError){
                lastSyncError="本机历史记录整理未完成，原记录已保留："+safe(maintenanceError);
            }
        }catch(Exception|LinkageError e){
            failed=true;ready=false;preparingOwner=null;lastSyncError=safe(e);if(markLoginExpired(e))return;
            emit("未完成步骤："+syncStep+"\n原因："+TerminalMessages.recoveryGuidance(lastSyncError)+"\n本机记录保留，暂不可通行");
        }
        finally{
            if(!receiptProblem.isEmpty())lastSyncError=receiptProblem;
            syncFailures=failed?Math.min(8,syncFailures+1):0;
            long now=SystemClock.elapsedRealtime();
            boolean work=session!=null&&(exitingSession()||pendingEvents>0||(sdkWork&&!loginExpired&&(!rosterReady||syncWorkDue(now))));
            boolean loading=session!=null&&sdkWork&&engine.loading()&&!modelFailed&&!failed;
            // One bounded slice per actor turn. Journals and camera frames
            // can interleave without a fixed idle penalty on every slice.
            nextTick=now+(loading?1:TerminalSyncSchedule.delay(work,syncFailures,jitter.nextInt(5000),
                pendingEvents>0||session==null||!"ACTIVE".equals(session.optString("state"))?"STANDARD":syncMode()));
            if(!failed&&!loading&&pendingEvents==0&&session!=null){
                if("DRAINING".equals(session.optString("state"))){
                    // Do not poll continuously while waiting for the operator.
                    // Receipt recovery, nonempty cleanup and finishReview stay immediate.
                    if(!sdkWork)nextTick=now+15000+jitter.nextInt(5000);
                    else if(hasReview()&&emptyCleanupPage)nextTick=now+5000;
                }else if(sdkWork&&!loginExpired&&pendingPeople&&deferredProbeAt>now
                         &&"ACTIVE".equals(session.optString("state"))&&!"PAUSE_NEW".equals(syncMode())){
                    work=true;
                    nextTick=deferredProbeAt;
                }
            }
            if(renewalDue&&syncFailures<=1&&!exitingSession())nextTick=now+1000;
            if((loading||(work&&!failed))&&!restoreContinuationQueued){restoreContinuationQueued=true;actor.schedule(()->{restoreContinuationQueued=false;tick();},Math.max(1,nextTick-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);}
        }
    }
    // Keep the same journal and exit barriers, but explicitly ask the server
    // for changes even when the previous periodic heartbeat is still fresh.
    private final AtomicBoolean manualSyncQueued=new AtomicBoolean();
    private long lastManualSync;
    private String manualOwner="";
    public void syncNow(String owner){
        if(owner.isEmpty()||!owner.equals(currentSessionId())||!manualSyncQueued.compareAndSet(false,true))return;
        actor.execute(()->{
            try{
                if(!owner.equals(currentSessionId())||signingIn||exitingSession())return;
                long now=SystemClock.elapsedRealtime();
                if(owner.equals(manualOwner)&&now-lastManualSync<1500)return;
                manualOwner=owner;lastManualSync=now;
                nextTick=0;pausedSyncProbeAt=0;deferredProbeAt=0;
                if(!loginExpired)emit("正在同步人员与回执…");
                syncTurn(true);
            }finally{manualSyncQueued.set(false);}
        });
    }
    public void retry(){
        if(retryQueued.compareAndSet(false,true)){
            emit(loginExpired?"正在恢复原会话的记录和退出进度":"正在检查平台变更与待确认记录；本地人员库保留");
            actor.execute(()->{
                long connection=networkEpoch;
                try{nextTick=0;pausedSyncProbeAt=0;deferredProbeAt=0;tick();}
                finally{
                    retryQueued.set(false);
                    // A second handover can arrive while the first heartbeat
                    // is in flight. Its new network must not inherit old backoff.
                    if(connection!=networkEpoch&&networkIdentity!=null&&hasSession)retry();
                }
            });
        }
    }
    // Actor only. Persist first so a process restart resumes the same drain.
    // Neither entry point may drop a review, acknowledge an unfinished task
    // or release the local session before the server has accepted its sequence.
    private void pauseForExit() throws Exception {
        ready=false;pauseCamera();
        if(changingLicense)throw new IllegalStateException("正在更换激活码，请稍候再退出");
        if(restoringRecords)throw new IllegalStateException("正在恢复原会话记录，完成核对后再退出");
        if(!exitingSession()){
            store.state(session.getString("sessionId"),"PAUSING");
            session=store.active();
        }
        nextTick=0;
    }
    public void exit(String expectedSessionId,Done done){
        if(!currentSessionId().equals(expectedSessionId)){complete(done,"账号会话已变更，请重新确认退出");return;}
        pauseCamera();ready=false;
        actor.execute(()->{try{
            if(session==null){complete(done,null);return;}
            if(!currentSessionId().equals(expectedSessionId)){complete(done,"账号会话已变更，请重新确认退出");return;}
            pauseForExit();tick();
            complete(done,session==null?null:hasReview()?"请先核对上一笔结果再退出":
                pendingEvents>0?"原账号还有待确认记录，正在继续同步和处理撤权":
                "正在确认入园记录、撤权与人员回执，请稍候");
        }catch(Exception|LinkageError e){markLoginExpired(e);complete(done,safe(e)+"；原账号保留，请重试同步退出");}});
    }
    private void drain() throws Exception {
        JSONObject current=store.active();client.request("/api/terminal/recovery/drain",TerminalProtocol.ref(current).put("lastSequence",current.getLong("lastSequence")));
        store.state(current.getString("sessionId"),"DRAINING");session=store.active();
    }
    private void finishDrain() throws Exception {
        ready=false;
        if(restoringRecords){emit("正在恢复原会话记录，完成核对后再退出");return;}
        refreshReview();
        if(hasReview()||pendingEvents>0){
            if(authorized&&!settingsOpen&&prepare())syncPeople(true);
            emit(hasReview()?"请先核对上一笔结果再退出":"原账号还有待确认记录，正在继续同步和处理撤权");
            return;
        }
        boolean released=TerminalDrainCoordinator.run(new TerminalDrainCoordinator.Work(){
            public void release() throws Exception {tryRelease();}
            public boolean sync() throws Exception {
                if(!authorized||settingsOpen||!prepare())return false;
                syncPeople(false);
                return true;
            }
        });
        if(!released){
            JSONObject current=store.active();
            JSONObject progress=client.request("/api/terminal/recovery/drain",TerminalProtocol.ref(current).put("lastSequence",current.getLong("lastSequence")));
            String problem=progress.optString("lastSyncError");
            emit("正在安全退出，完成后自动返回登录\n剩余人员任务："+progress.optLong("pendingPeople",progress.optLong("pendingSync"))+" · 人员回执："+progress.optLong("pendingReceipts")+"\n待确认入园记录："+store.pendingCount(current.getString("sessionId"))+(problem.isEmpty()?"":"\n同步失败原因："+problem)+"\n可重试同步、查看统计或连接设置；暂不可通行");
        }
    }
    private void tryRelease() throws Exception {
        JSONObject current=store.active();
        nextDrainReleaseProbe=SystemClock.elapsedRealtime()+3000;
        JSONObject result=client.request("/api/terminal/recovery/release",TerminalProtocol.ref(current).put("lastSequence",current.getLong("lastSequence")));
        if(!result.optBoolean("released"))throw new IllegalStateException("原账号同步尚未完成");
        store.state(current.getString("sessionId"),"RELEASED");client.logout();session=null;hasSession=false;ready=false;platformSynced=false;rosterReady=false;reviewOutcome=new JSONObject();lastHeartbeat=0;lastHeartbeatWall=0;pendingEvents=0;loginExpired=false;renewAt=0;renewalDue=false;overview="平台信息：未登录";uiProfile=new JSONObject();scanning=false;emit("同步与回执已完成，可以登录其他账号");
    }
    public void frame(byte[] bytes,int width,int height,int rotation){
        if(!ready()){precheckFrame(bytes,width,height,rotation);return;}
        if(!scanning||!authorized||!ready()||!libraryReady()||hasReview()||!frameQueued.compareAndSet(false,true))return;
        final long epoch=viewEpoch;byte[] copy=bytes.clone();
        if(!algorithms.offer(()->{
            boolean handedOff=false;
            try{
                if(!scanning||!ready()||epoch!=viewEpoch||!engine.ready())return;
                if(rearmUnjournaledAttempt){
                    gate.rollbackUnjournaled();
                    rearmUnjournaledAttempt=false;
                }
                if(!hasCurrentNetwork(readyNetworkEpoch)){main.post(this::refreshNetwork);return;}
                boolean continuous=activeMode==TerminalAppPolicy.VerifyMode.CONTINUOUS;
                TerminalFaceEngine.Match match=engine.identify(store,copy,width,height,rotation,continuous);
                long now=SystemClock.elapsedRealtime();
                if(!scanning||epoch!=viewEpoch||!ready()||hasReview())return;
                if(!match.present)gate.absent(now);
                String info=!match.present?"请将面部移入取景框":match.failure.startsWith("GUIDE_")?guidance(match.failure):
                    "NO_MATCH".equals(match.failure)?"正在比对人员，请正对镜头":
                    "LIVENESS_FAILED".equals(match.failure)?"活体检测未通过，请本人正对镜头，保持面部无遮挡":
                    "已检测到人脸，请正对镜头保持稳定";
                if(!info.equals(lastFrameHint)||now-lastDiagnostics>=800){
                    lastFrameHint=info;
                    lastDiagnostics=now;
                    main.post(()->{Listener l=listener;if(l!=null&&scanning&&epoch==viewEpoch)l.diagnostics(info);});
                }
                if(!match.present)return;
                if(match.failure.startsWith("GUIDE_")){gate.observing();return;}
                if(!gate.decision(match.user,match.failure,now,match.unknown)){
                    if(continuous&&gate.repeatPending())main.post(()->{
                        Listener l=listener;
                        if(l!=null&&scanning&&epoch==viewEpoch&&ready()&&!hasReview()&&!matchPending
                            &&l.canPromptRepeat(gate.returning())&&gate.claimRepeat())l.diagnostics("人员重复扫描");
                    });
                    return;
                }
                matchPending=true;
                if(activeMode==TerminalAppPolicy.VerifyMode.CONTINUOUS)
                    showResult(epoch,"NO_MATCH".equals(match.failure)?"人员不存在":"正在核验，请稍候","",false,"guidance");
                // At most one decision waits for the actor. No SDK thread ever waits for network.
                actor.execute(()->acceptMatch(epoch,now,match));handedOff=true;
            }catch(Exception|LinkageError e){
                actor.execute(()->{if(epoch==viewEpoch){ready=false;failure(e);}});
            }finally{java.util.Arrays.fill(copy,(byte)0);if(!handedOff)frameQueued.set(false);}
        },15000,this::recognitionTimedOut))frameQueued.set(false);
    }
    // Leave most SDK time to the restore. Never promote this frame to a
    // recognition request, even if the last page completes while it is queued.
    private volatile long nextPrecheckFrame;
    private boolean precheckCurrent(long epoch){
        return scanning&&epoch==viewEpoch&&verifyModes().allows(activeMode)&&preparingScan();
    }
    private void precheckFrame(byte[] bytes,int width,int height,int rotation){
        final long epoch=viewEpoch;
        long now=SystemClock.elapsedRealtime();
        if(!precheckCurrent(epoch)||now<nextPrecheckFrame||!frameQueued.compareAndSet(false,true))return;
        nextPrecheckFrame=now+300;
        byte[] copy=bytes.clone();
        if(!algorithms.offer(()->{
            try{
                if(!precheckCurrent(epoch))return;
                if(!hasCurrentNetwork(readyNetworkEpoch)){main.post(this::refreshNetwork);return;}
                String code=engine.precheck(copy,width,height,rotation);
                String hint="NO_FACE".equals(code)?"请将面部移入取景框":
                    "PRECHECK_OK".equals(code)?"请保持正对镜头，就绪后自动比对":
                    "LIVENESS_FAILED".equals(code)?"请本人正对镜头，保持面部无遮挡":guidance(code);
                main.post(()->{
                    Listener l=listener;
                    if(l!=null&&precheckCurrent(epoch))l.diagnostics(hint);
                });
            }catch(Exception|LinkageError problem){
                main.post(()->{
                    Listener l=listener;
                    if(l!=null&&precheckCurrent(epoch))l.diagnostics("人脸预检暂不可用，请保持正对镜头");
                });
            }finally{
                java.util.Arrays.fill(copy,(byte)0);
                frameQueued.set(false);
            }
        },15000,this::recognitionTimedOut)){
            java.util.Arrays.fill(copy,(byte)0);
            frameQueued.set(false);
        }
    }
    private void recognitionTimedOut(){
        algorithmStallReason="人脸识别超过15秒未返回，已暂停核验；请在系统应用信息中强行停止后重新打开，原账号和记录保留，不要卸载或清除数据";
        ready=false;pauseCamera();presence.sdk("AUTHORIZED","ERROR");emit(algorithmStallReason);
    }
    // A delayed result belongs to the original visitor. A saved receipt may
    // still be reviewed, but it must not announce a pass to the next visitor.
    private static final long LIVE_RESULT_WINDOW_MS=6000;
    // Both watchdogs and presentation run on main. A slow ACK is not a missing decision.
    private volatile String presentedEventId="",presentedSession="";
    private volatile long presentedEpoch=-1,presentedAt;
    private void watchDecision(long epoch,long matchedAt,String eventId){
        main.postDelayed(()->{
            Listener view=listener;
            if(view!=null&&scanning&&epoch==viewEpoch&&!eventId.equals(presentedEventId)&&eventId.equals(reviewOutcome.optString("eventId")))
                view.diagnostics("正在等平台确认，请勿重复刷脸");
        },1000);
        main.postDelayed(()->{
            Listener view=listener;
            if(view!=null&&scanning&&epoch==viewEpoch&&!eventId.equals(presentedEventId)&&eventId.equals(reviewOutcome.optString("eventId")))
                view.result("平台响应较慢，请先核对本次结果","",false,"review");
        },Math.max(0,LIVE_RESULT_WINDOW_MS-(SystemClock.elapsedRealtime()-matchedAt)));
    }
    private JSONObject verifyLive(long epoch,long connection,long matchedAt,JSONObject event) throws Exception {
        if(restoringRecords)throw new IllegalStateException("正在恢复原会话记录，已暂停核验");
        try{return client.request("/api/terminal/verify",event);}
        catch(PlatformClient.ApiException error){
            // Retry only a proven queue refusal, never a lost response. Keep the
            // journal actor serialized so recovery cannot overtake this attempt.
            long delay=error.retryAfterMillis;
            if(error.status!=503||!error.verificationNotStarted||delay!=1000
                ||SystemClock.elapsedRealtime()-matchedAt>3000||epoch!=viewEpoch
                ||!frameQueued.get()||!waitingForDecision()||!hasCurrentNetwork(connection))throw error;
            TimeUnit.MILLISECONDS.sleep(delay+jitter.nextInt(251));
            if(epoch!=viewEpoch||!frameQueued.get()||!waitingForDecision()||!hasCurrentNetwork(connection)
                ||SystemClock.elapsedRealtime()-matchedAt>=LIVE_RESULT_WINDOW_MS
                ||!event.optString("eventId").equals(reviewOutcome.optString("eventId")))throw error;
            return client.request("/api/terminal/verify",event);
        }
    }
    // Only a definite refusal can refine the pre-request fallback. A timeout,
    // broken response or unmarked gateway error still needs reconciliation.
    private static String verificationFailure(Exception failure){
        if(!(failure instanceof PlatformClient.ApiException))return "";
        PlatformClient.ApiException error=(PlatformClient.ApiException)failure;
        if(error.status==401)return "TERMINAL_LOGIN_EXPIRED";
        if(error.status==429)return "TERMINAL_RATE_LIMIT";
        if(error.status==503&&(error.verificationNotStarted||error.code==PlatformClient.ApiException.LOCAL_BUSY))return "TERMINAL_BUSY";
        if((error.status==409&&error.code==40901)||(error.status==403&&error.code==40301)
            ||(error.status==400&&error.code==40001))return "TERMINAL_VERIFY_REJECTED";
        return "";
    }
    private void acceptMatch(long epoch,long matchedAt,TerminalFaceEngine.Match match){
        boolean journaled=false;
        try{
            final TerminalAppPolicy.VerifyMode mode=activeMode;
            if(!scanning||!ready()||epoch!=viewEpoch||session==null||!"ACTIVE".equals(session.optString("state")))return;
            long connection=readyNetworkEpoch;
            if(!hasCurrentNetwork(connection)){main.post(this::refreshNetwork);return;}
            if(SystemClock.elapsedRealtime()-matchedAt>1500){
                main.post(()->{Listener l=listener;if(l!=null&&scanning&&epoch==viewEpoch)l.diagnostics("核验等待超时，请重新正对镜头");});
                return;
            }
            boolean online=match.failure.isEmpty();
            String failure=online?"PLATFORM_TIMEOUT":match.failure;
            if(hasReview()||!ready()||epoch!=viewEpoch||!verifyModes().allows(mode))return;
            JSONObject event=store.eventForPresentation(match.user,failure,platformClock.at(matchedAt));
            journaled=true;
            reviewOutcome=new JSONObject().put("eventId",event.getString("eventId"));
            refreshReview();
            pendingEvents=store.pendingCount(session.getString("sessionId"));boolean saved=false;
            // A restore may have been requested during the durable write. Let
            // original-session recovery reconcile this row without a live grant.
            if(restoringRecords)return;
            try{
                latestOutcome=new JSONObject().put("eventId",event.getString("eventId")).put("occurredAt",event.optString("occurredAt"));
                watchDecision(epoch,matchedAt,event.getString("eventId"));
                // Mode is a live policy check only. Reconciliation always uses the original journal identity.
                JSONObject result=online
                    ?verifyLive(epoch,connection,matchedAt,TerminalProtocol.liveRequest(event,mode.name()))
                    :client.request("/api/terminal/recovery/events",event);
                store.receipt(event,result);eventRevision++;saved=true;refreshReview();latestOutcome=new JSONObject(result.toString()).put("occurredAt",event.optString("occurredAt"))
                    .put("matchedFace",event.optLong("userId")>0).put("confirmed",false);
                boolean currentConnection=hasCurrentNetwork(connection);
                boolean open=online&&currentConnection&&TerminalProtocol.canOpen(result);
                if("APP_POLICY_BLOCKED".equals(result.optString("reason")))checkAppConfig(null);
                if((online&&!currentConnection)||("PASS".equals(result.optString("result"))&&!open&&!result.optBoolean("duplicate"))){
                    if(!currentConnection)main.post(this::refreshNetwork);
                    acknowledge(event,result);
                    refreshReview();emit(lastStatus);
                    return;
                }
                String display=result.optString("displayText",open?"核验成功，请通行":"暂不可通行");
                if(!open)display=TerminalDecisionText.describe(match.user>0,result.optString("reason"),display);
                showDecision(epoch,connection,event,matchedAt,result.optBoolean("duplicate")?"该记录已处理，可点击继续核验开启新一轮":display,result.optBoolean("duplicate")?"":result.optString("speechText"),open,TerminalResultType.of(result.optString("result"),result.optString("reason"),result.optBoolean("duplicate")));
                acknowledge(event,result);
            }catch(Exception e){
                if(!saved){
                    ready=false;
                    // A lost response must be reconciled through the original
                    // session promptly, even just after a successful idle poll.
                    nextTick=0;
                    String reason=online?verificationFailure(e):"";
                    if(!reason.isEmpty()){
                        try{store.recordVerificationFailure(event,reason);}
                        catch(Exception storageError){
                            markLoginExpired(e);
                            failure(storageError);
                            return;
                        }
                    }
                    showResult(epoch,"平台结果待核对，请先不要重复刷脸。联网后可查看本次结果。","",false,"review");
                }
                // A saved first response is never re-presented if only its ACK failed.
                lastSyncError=safe(e);
                if(saved)scheduleAcknowledgementRetry(event,e,0);
                if(!markLoginExpired(e))emit("记录等待补传或确认："+safe(e));
            }
        }catch(Exception|LinkageError e){ready=false;localFeedback(epoch,"sdk","设备尚未就绪，请联系工作人员");failure(e);}
        finally{
            // The next algorithm frame may retry only decisions that never entered the journal.
            if(!journaled)rearmUnjournaledAttempt=true;
            matchPending=false;
            frameQueued.set(false);
        }
    }
    private static String guidance(String code){
        switch(code){
            case "GUIDE_SINGLE_FACE":return "请保持画面内只有一人";
            case "GUIDE_POSE":return "请正对摄像头，调整手机至面部高度";
            case "GUIDE_BLUR":return "请保持稳定，等待画面清晰";
            case "GUIDE_LIGHT":return "光线不足，请移至明亮位置";
            default:return "请露出完整五官，避免遮挡";
        }
    }
    private void localFeedback(long epoch,String key,String fallback){localFeedback(epoch,key,fallback,new JSONObject());}
    private void localFeedback(long epoch,String key,String fallback,JSONObject outcome){latestOutcome=outcome;JSONObject messages=feedback.optJSONObject("messages"),item=messages==null?null:messages.optJSONObject(key);showResult(epoch,item==null?fallback:item.optString("text",fallback),feedback.optBoolean("voiceEnabled",true)?(item==null?fallback:item.optString("speech")):"",false,key);}
    private void showResult(long epoch,String text,String speech,boolean open,String type){main.post(()->{Listener l=listener;if(l!=null&&scanning&&epoch==viewEpoch&&(!open||hasCurrentNetwork(readyNetworkEpoch)))l.result(TerminalDecisionText.normalize(text),TerminalDecisionText.normalize(speech),open,type);});}
    private void showDecision(long epoch,long connection,JSONObject event,long matchedAt,String text,String speech,boolean open,String type){
        main.post(()->{
            Listener view=listener;
            if(view!=null&&scanning&&epoch==viewEpoch&&SystemClock.elapsedRealtime()-matchedAt>=LIVE_RESULT_WINDOW_MS){
                view.result("请核对本次结果","",false,"review");
                return;
            }
            boolean shown=view!=null&&scanning&&epoch==viewEpoch&&(!open||hasCurrentNetwork(connection))
                &&view.result(TerminalDecisionText.normalize(text),TerminalDecisionText.normalize(speech),open,type);
            if(shown){
                if(activeMode==TerminalAppPolicy.VerifyMode.CONTINUOUS)gate.presented(open);
                presentedEpoch=epoch;
                presentedAt=SystemClock.elapsedRealtime();
                presentedSession=event.optString("sessionId");
                presentedEventId=event.optString("eventId");
                actor.execute(()->{try{
                    store.clearReview(event.optString("sessionId"),event.optString("eventId"));
                    refreshReview();emit(lastStatus);
                }catch(Exception e){ready=false;nextTick=0;failure(e);}});
            }else emit(lastStatus);
        });
    }
    private volatile JSONObject latestOutcome=new JSONObject();
    private final AtomicBoolean manualAckQueued=new AtomicBoolean();
    private String lastFastAckEvent="";
    private long lastFastAckAt;
    private void scheduleAcknowledgementRetry(JSONObject event,Exception failure,int attempt){
        if(attempt>=3)return; // Regular journal recovery stays responsible for longer outages.
        if(failure instanceof PlatformClient.ApiException){
            int status=((PlatformClient.ApiException)failure).status;
            if(status>=400&&status<500&&status!=408)return; // Includes Retry-After and conflict reconciliation.
        }
        String sessionId=event.optString("sessionId"),eventId=event.optString("eventId");
        long minimum=failure instanceof PlatformClient.ApiException?((PlatformClient.ApiException)failure).retryAfterMillis:0;
        if(minimum>5000)return; // Longer outages stay with journal recovery.
        long delay=Math.max(750L<<attempt,minimum);
        actor.schedule(()->retrySavedAcknowledgement(sessionId,eventId,attempt+1),delay,TimeUnit.MILLISECONDS);
    }
    public void retryPendingAcknowledgement(String eventId){
        String id=currentSessionId();
        if(id.isEmpty()||eventId==null||eventId.isEmpty()||!manualAckQueued.compareAndSet(false,true))return;
        actor.execute(()->{
            try{retrySavedAcknowledgement(id,eventId,-1);}
            finally{manualAckQueued.set(false);}
        });
    }
    // Run on the journal actor. A delayed callback can race a regular tick, a new
    // visitor, or a logout. Only the original, still-unconfirmed receipt may be sent.
    private void retrySavedAcknowledgement(String sessionId,String eventId,int attempt){
        JSONObject outcome=latestOutcome;
        long sequence=outcome.optLong("sequence"),now=SystemClock.elapsedRealtime();
        if(sequence<=0||!sessionId.equals(currentSessionId())||session==null
                ||!eventId.equals(outcome.optString("eventId"))||outcome.optBoolean("confirmed"))return;
        long remaining=600-(now-lastFastAckAt);
        if(eventId.equals(lastFastAckEvent)&&remaining>0){
            if(attempt>0)actor.schedule(()->retrySavedAcknowledgement(sessionId,eventId,attempt),remaining,TimeUnit.MILLISECONDS);
            return;
        }
        try{
            java.util.List<JSONObject> rows=store.pending(sessionId,sequence-1);
            if(rows.isEmpty())return;
            JSONObject event=rows.get(0),response=event.optJSONObject("savedResponse");
            if(response==null||sequence!=event.optLong("sequence")||!eventId.equals(event.optString("eventId"))
                    ||!sessionId.equals(event.optString("sessionId"))
                    ||!session.optString("sessionToken").equals(event.optString("sessionToken"))
                    ||session.optLong("generation")!=event.optLong("generation"))return;
            TerminalProtocol.validateReceipt(event,response);
            lastFastAckEvent=eventId;lastFastAckAt=now;
            try{acknowledge(event,response);}
            catch(Exception error){
                if(attempt>0)scheduleAcknowledgementRetry(event,error,attempt);
                if(!markLoginExpired(error))emit("记录已保存，正在重试确认，请勿重复核验");
                return;
            }
            if(!ready)nextTick=0;
            if(hasReview())refreshReview();
            emit("本次记录已确认");
        }catch(Exception error){
            lastSyncError=safe(error);
            emit("本机记录待核对："+lastSyncError);
        }
    }
    public JSONObject outcome(){try{return new JSONObject(latestOutcome.toString());}catch(Exception e){return new JSONObject();}}
    public boolean voiceAllowed(){return feedback.optBoolean("voiceEnabled",true);}
    public JSONObject feedbackMessage(String key){JSONObject messages=feedback.optJSONObject("messages");return messages==null?null:messages.optJSONObject(key);}
    private void cleanupConfirmedRecords(){
        TerminalPlatformClock clock=platformClock;
        if(clock!=null)store.cleanup(clock.at(SystemClock.elapsedRealtime()));
    }
    public String platformDay(){return platformDay(0);}
    public String platformDay(int subtractDays){
        TerminalPlatformClock clock=platformClock;
        long now=clock==null?System.currentTimeMillis():clock.at(SystemClock.elapsedRealtime());
        return TerminalPlatformClock.day(now,subtractDays);
    }
    // Only touched on the serial reporting worker. Queued duplicate reads share a
    // short-lived snapshot under the same scope as the visible records.
    private final class HomeCache {
        String sessionId="",scope="",payload;
        long loadedAt;
        JSONObject load(PlatformClient connection,String id,boolean recent) throws Exception {
            long now=SystemClock.elapsedRealtime();
            String currentDay=platformDay(),currentScope=recordScope(currentDay);
            if(currentScope.isEmpty())throw new IllegalStateException("请重新验证账号");
            if(payload==null||!id.equals(sessionId)||!currentScope.equals(scope)||now-loadedAt>=15000){
                JSONObject result=recent?connection.recentRecords(currentDay):connection.request("/api/terminal/today",null);
                if(!currentScope.equals(recordScope()))throw new IllegalStateException("记录范围已变化，请稍后重试");
                payload=result.toString();
                sessionId=id;scope=currentScope;loadedAt=now;
                return result;
            }
            return new JSONObject(payload);
        }
    }
    private final HomeCache todayCache=new HomeCache(),recentCache=new HomeCache();
    private volatile long eventRevision;
    public void recordBackup(android.net.Uri uri,char[] password,boolean restore,String origin,String fingerprint,boolean pendingOnly,RecordBackupDone done){
        String sessionId=currentSessionId();
        // Reserve before queuing work. startCamera/login use the same monitor,
        // so leaving maintenance cannot reuse the previous ready heartbeat.
        synchronized(this){
            if(backupRunning||restoringRecords||signingIn||sessionId.isEmpty()||!sessionId.equals(currentSessionId())){
                java.util.Arrays.fill(password,'\0');
                main.post(()->done.done("备份、恢复或登录进行中，或会话已变更，请稍后重试",0));return;
            }
            backupRunning=true;
            if(restore){
                restoringRecords=true;
                ready=false;
                pauseCamera();
                emit("正在恢复原会话记录，核对完成前暂停核验");
            }
        }
        actor.execute(()->{
            if(!sessionId.equals(currentSessionId())){
                restoringRecords=false;
                backupRunning=false;
                java.util.Arrays.fill(password,'\0');
                main.post(()->done.done("会话已变更，请稍后重试",0));return;
            }
            new Thread(()->{
                int[] counts={0,0};String error=null;
                try{
                    if(restore){
                        try(java.io.InputStream in=context.getContentResolver().openInputStream(uri)){
                            if(in==null)throw new IllegalStateException("无法读取备份文件");
                            counts=store.restoreFrom(in,password,origin,fingerprint,sessionId,context.getCacheDir());
                        }
                    }else{
                        try(java.io.OutputStream out=context.getContentResolver().openOutputStream(uri,"wt")){
                            if(out==null)throw new IllegalStateException("无法写入备份文件");
                            counts[1]=store.backupTo(out,password,origin,fingerprint,sessionId,pendingOnly);
                        }
                    }
                }catch(Exception e){error=safe(e);}
                finally{java.util.Arrays.fill(password,'\0');}
                String failure=error;
                int count=counts[0],skipped=counts[1];
                actor.execute(()->{
                    boolean reconcile=restore&&sessionId.equals(currentSessionId());
                    if(!reconcile)restoringRecords=false;
                    backupRunning=false;
                    try{
                        if(reconcile){
                            // A later page can fail after earlier transactions
                            // committed. Always restart at the oldest pending row.
                            ready=false;platformSynced=false;nextTick=0;uploadCursor=0;eventRevision++;
                            reloadRestoredJournal();
                            if(failure==null)emit("已合并恢复"+count+"条记录，正在核对平台回执");
                            else emit("恢复未完成，正在核对原会话记录："+failure);
                        }
                        main.post(()->done.done(failure,skipped));
                    }catch(Exception e){main.post(()->done.done((failure==null?"":failure+"。")+"本机记录等待读取，请重试同步："+safe(e),skipped));}
                    if(reconcile)tick();
                });
            },"terminal-backup").start();
        });
    }
    private volatile boolean backupRunning,restoringRecords;
    private void reloadRestoredJournal() throws Exception {
        pendingEvents=store.pendingCount(currentSessionId());
        refreshReview();
        // A failed read keeps admission and account switching fenced. The
        // next actor tick retries it before any upload, release or heartbeat.
        restoringRecords=false;
    }
    public void today(Stats done){
        readPlatform(done,(connection,id)->todayCache.load(connection,id,false));
    }
    private interface Read {JSONObject load(PlatformClient client,String sessionId) throws Exception;}
    private PlatformClient readClient;
    private String readClientOrigin="",readClientToken="";
    private boolean sameLogin(String sessionId,String token){
        JSONObject current=session;
        return current!=null&&sessionId.equals(current.optString("sessionId"))&&token.equals(current.optString("accessToken"));
    }
    private void readPlatform(Stats done,Read read){
        JSONObject current=session;
        if(current==null){main.post(()->done.done(null,"请先登录"));return;}
        String id=current.optString("sessionId"),origin=current.optString("origin"),token=current.optString("accessToken");
        Runnable request=()->{
            JSONObject result=null;String error=null;
            try{
                if(!sameLogin(id,token))throw new IllegalStateException("登录状态已变化，请重新查询");
                if(readClient==null||!origin.equals(readClientOrigin)||!token.equals(readClientToken)){
                    readClient=new PlatformClient(origin);readClient.token(token);
                    readClientOrigin=origin;readClientToken=token;
                    todayCache.payload=null;recentCache.payload=null;
                }
                JSONObject response=read.load(readClient,id);
                String scope=response.optString("scope");
                if(!"ACCOUNT".equals(scope)&&!"ACCOUNT_TODAY".equals(scope))
                    throw new IllegalStateException("平台未确认当前账号的数据范围，请更新配套平台");
                result=response;
            }catch(Exception e){
                if(e instanceof PlatformClient.ApiException&&((PlatformClient.ApiException)e).status==401){
                    actor.execute(()->{if(sameLogin(id,token))markLoginExpired(e);});
                }
                error=safe(e);
            }
            JSONObject data=result;String message=error;
            main.post(()->{if(sameLogin(id,token))done.done(data,message);else done.done(null,"登录状态已变化，请重新查询");});
        };
        try{reads.execute(request);}
        catch(java.util.concurrent.RejectedExecutionException busy){
            main.post(()->done.done(null,"查询较多，请稍后重试"));
        }
    }
    public void localRecords(Stats done){actor.execute(()->{try{
        if(session==null)throw new IllegalStateException("请先登录");
        // Maintenance and uninstall checks need counters only. Do not decrypt
        // every event on the same actor that confirms a visitor's receipt.
        JSONObject result=new JSONObject().put("pending",store.pendingCount(session.getString("sessionId"))).put("localFaces",store.faces());
        result.put("libraryMode",session.optString("libraryMode")).put("sdkReady",engine.ready()).put("appVersion",TerminalProtocol.VERSION);
        main.post(()->done.done(result,null));
    }catch(Exception e){main.post(()->done.done(null,safe(e)));}});}
    String recordScope(){
        return recordScope(platformDay());
    }
    private String recordScope(String day){
        JSONObject current=session;
        if(current==null||loginExpired)return "";
        return current.optString("origin")+"\n"+current.optString("sessionId")+"\n"+current.optLong("generation")
            +"\n"+uiProfile.optLong("scenicId")+"\n"+day+"\n"+eventRevision+"\n"+networkEpoch;
    }
    public void records(String from,String to,String result,String receipt,String search,long scenic,int page,String summaryKey,Stats done){
        readPlatform(done,(connection,id)->connection.records(from,to,result,receipt,search,scenic,page,summaryKey));
    }
    public void recentRecords(Stats done){
        readPlatform(done,(connection,id)->recentCache.load(connection,id,true));
    }
    public void statistics(String from,String to,int page,String summaryKey,Stats done){
        readPlatform(done,(connection,id)->connection.statistics(from,to,page,summaryKey));
    }
    public synchronized void changePassword(String user,String current,String next,Done done){
        if(session!=null||hasSession||restoringRecords||!sessionRestoreBlock.isEmpty()||changingLicense||signingIn){
            complete(done,"请先完成原账号同步退出，再修改密码");return;
        }
        final String origin=platformOrigin();
        if(origin.isEmpty()){complete(done,"请先检查平台连接地址");return;}
        signingIn=true;
        actor.execute(()->{
            String error;
            try{
                error=TerminalPassword.change(origin,user,current,next);
            }finally{signingIn=false;}
            complete(done,error);
        });
    }
    private void failure(Throwable e){emit(safe(e));}
    private static String safe(Throwable e){String m=e.getMessage();return m==null||m.length()>180?"设备操作失败，请检查连接和算法状态":TerminalMessages.friendly(m);}
    private void complete(Done done,String error){main.post(()->done.done(error));}
    private void emit(String text){
        lastStatus=text;
        final String message=!appBlockedReason().isEmpty()?appBlockedReason():!algorithmStallReason.isEmpty()?algorithmStallReason:text;
        boolean active=hasSession,can=ready();
        main.post(()->{
            TerminalSyncService.runtimeChanged();
            Listener l=listener;
            if(l!=null)l.status(message,can,active);
        });
    }
}
