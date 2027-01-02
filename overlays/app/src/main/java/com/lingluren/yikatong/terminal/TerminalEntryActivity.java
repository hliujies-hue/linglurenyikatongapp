package com.lingluren.yikatong.terminal;

import android.app.Activity;
import com.lingluren.yikatong.terminal.TerminalPermissionSettings.Item;
import com.lingluren.yikatong.terminal.TerminalSetup.Step;
import com.lingluren.yikatong.terminal.TerminalAppPolicy.VerifyMode;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.Color;
import android.text.InputType;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.*;
import android.graphics.drawable.GradientDrawable;
import android.text.method.PasswordTransformationMethod;
import android.os.SystemClock;
import android.provider.Settings;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import android.view.TextureView;
import android.app.DatePickerDialog;
import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.text.SimpleDateFormat;

/** Terminal entry over the original Demo authorization module, not a replacement SDK. */
public final class TerminalEntryActivity extends Activity implements TerminalRuntime.Listener, TerminalLicenseManager.Listener {
    private final ExecutorService adminWorker=Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private TerminalRuntime runtime;
    private TextView[] maintenanceMetrics;
    private TextView brandHeading,brandSubtitle,brandSupport,appNotice,deviceNameView;
    private TextView previewGuide,connectionState,registrationState,maintenanceDiagnostic;
    private LinearLayout diagnosticMenuRow;
    private static final String CONNECTION_DIAGNOSTICS="连接与诊断页";
    private Button retryReceipt;
    private boolean pageOpenedWithSession;
    private String loginRestoreMessage="";
    private ImageView brandIcon,brandDevice;
    private LinearLayout brandBanner;
    private boolean loginHeader;
    private TerminalBrandImages brandImages;
    private static final class BrandSlot {
        final boolean icon;
        String requested="",displayed="";
        int attempts,request;
        boolean loading;
        java.util.concurrent.Future<?> pending;
        Runnable retry;
        BrandSlot(boolean icon){this.icon=icon;}
    }
    private final BrandSlot iconSlot=new BrandSlot(true),deviceSlot=new BrandSlot(true),backgroundSlot=new BrandSlot(false);
    private void applySupportConfig(){
        if(brandSupport==null)return;
        JSONObject config=runtime.appConfig();
        String label=config.optString("supportText","河北领路人科技有限公司 提供技术支持");
        String raw=config.optString("supportUrl","https://linglu.ren");
        android.net.Uri uri=android.net.Uri.parse(raw);
        boolean valid="https".equals(uri.getScheme())&&uri.getHost()!=null&&!uri.getHost().isEmpty()&&uri.getUserInfo()==null&&!raw.matches(".*[\\s\\p{Cntrl}].*");
        brandSupport.setText(label);brandSupport.setVisibility(label.isEmpty()?android.view.View.GONE:android.view.View.VISIBLE);
        brandSupport.setContentDescription(label+(valid?"，点击打开网址":""));
        brandSupport.setOnClickListener(valid?v->{try{startActivity(new Intent(Intent.ACTION_VIEW,uri));}catch(android.content.ActivityNotFoundException|SecurityException e){Toast.makeText(this,"无法打开浏览器，请联系管理员检查跳转网址",Toast.LENGTH_LONG).show();}}:null);
        brandSupport.setClickable(valid);
        brandSupport.setFocusable(valid);
        brandSupport.setMinimumHeight(dp(valid?48:40));
    }
    private void applyAppConfig(){
        JSONObject c=runtime.appConfig();
        if(brandHeading!=null)brandHeading.setText(c.optString("appName","一卡通核验端"));
        if(brandSubtitle!=null)brandSubtitle.setText(scenicTitle());
        applySupportConfig();
        if(deviceNameView!=null)deviceNameView.setText(runtime.deviceName());
        if(appNotice!=null&&!scanPage){
            String announcement=c.optString("announcement").trim();
            boolean newer=false;
            try{newer=!c.optString("latestVersion").isEmpty()&&TerminalAppPolicy.older(TerminalProtocol.VERSION,c.optString("latestVersion"));}catch(Exception ignored){}
            final boolean update=newer&&runtime.requiredUpdateVersion().isEmpty();
            String reason=runtime.requiredUpdateVersion().isEmpty()?runtime.appBlockedReason():"";
            String full=reason+(reason.isEmpty()||announcement.isEmpty()?"":"\n\n")+announcement;
            boolean hasText=!full.isEmpty();
            String teaser=hasText?(update?"平台通知与版本更新":"平台通知")+"  ›  "+full.replace('\n',' '):update?"发现新版本，点击查看更新":"";
            appNotice.setText(teaser);
            appNotice.setVisibility(teaser.isEmpty()?android.view.View.GONE:android.view.View.VISIBLE);
            appNotice.setOnClickListener(v->{
                if(!hasText){showAppUpdate();return;}
                android.app.AlertDialog.Builder dialog=new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this,dialogTheme()))
                    .setTitle("平台通知").setMessage(full).setNegativeButton("关闭",null);
                if(update)dialog.setPositiveButton("查看版本更新",(d,w)->showAppUpdate());
                dialog.show();
            });
        }
        if(brandIcon!=null)requestBrandImage(iconSlot,c.optString("iconUrl"));
        if(brandDevice!=null)requestBrandImage(deviceSlot,c.optString("deviceImageUrl"));
        if(brandBanner!=null)requestBrandImage(backgroundSlot,c.optString("backgroundUrl"));
    }
    private void cancelBrandImage(BrandSlot slot){
        slot.request++;
        if(slot.pending!=null){slot.pending.cancel(true);slot.pending=null;}
        if(slot.retry!=null){main.removeCallbacks(slot.retry);slot.retry=null;}
        slot.loading=false;
    }
    private void resetBrandImages(){
        for(BrandSlot slot:new BrandSlot[]{iconSlot,deviceSlot,backgroundSlot}){cancelBrandImage(slot);slot.requested="";slot.displayed="";slot.attempts=0;}
        if(brandImages!=null)brandImages.cancelQueued();
    }
    private void retryBrandImages(){
        for(BrandSlot slot:new BrandSlot[]{iconSlot,deviceSlot,backgroundSlot}){
            if(slot.loading||slot.requested.isEmpty()||slot.requested.equals(slot.displayed))continue;
            cancelBrandImage(slot);slot.attempts=0;loadBrandImage(slot);
        }
    }
    private void requestBrandImage(BrandSlot slot,String url){
        if(!url.equals(slot.requested)){
            cancelBrandImage(slot);slot.requested=url;slot.attempts=0;
            // Keep the previously displayed valid image until the replacement is decoded.
            if(url.isEmpty()){
                slot.displayed="";
                if(slot==deviceSlot){if(brandDevice!=null)defaultDeviceImage(brandDevice);}
                else if(slot.icon&&brandIcon!=null){brandIcon.setImageDrawable(new TerminalMarkDrawable());brandIcon.setVisibility(android.view.View.VISIBLE);}
                else if(brandBanner!=null)brandBanner.setBackground(artwork());
                return;
            }
        }
        if(!url.isEmpty()&&!url.equals(slot.displayed)&&!slot.loading&&slot.retry==null&&slot.attempts<4)loadBrandImage(slot);
    }
    private void applyBrandImage(BrandSlot slot,android.graphics.Bitmap bitmap){
        slot.displayed=slot.requested;slot.attempts=0;
        if(slot==deviceSlot){if(brandDevice!=null)brandDevice.setImageBitmap(bitmap);}
        else if(slot.icon&&brandIcon!=null){brandIcon.setImageBitmap(bitmap);brandIcon.setVisibility(android.view.View.VISIBLE);}
        else if(brandBanner!=null)brandBanner.setBackground(new TerminalLandscapeDrawable(bitmap,loginHeader));
    }
    private void loadBrandImage(BrandSlot slot){
        if(destroyed||!foreground||brandImages==null||slot.requested.isEmpty())return;
        android.graphics.Bitmap cached=brandImages.cached(slot.requested,slot.icon);
        if(cached!=null){applyBrandImage(slot,cached);return;}
        final int generation=pageVersion,request=++slot.request;final String url=slot.requested;
        slot.loading=true;slot.attempts++;
        try{
            slot.pending=brandImages.load(url,slot.icon,(bitmap,error)->main.post(()->{
                if(destroyed||generation!=pageVersion||request!=slot.request||!url.equals(slot.requested))return;
                slot.loading=false;slot.pending=null;
                if(error==null){applyBrandImage(slot,bitmap);return;}
                brandImageFailed(slot,error);
            }));
        }catch(java.util.concurrent.RejectedExecutionException error){slot.loading=false;brandImageFailed(slot,error);}
    }
    private void brandImageFailed(BrandSlot slot,Exception error){
        if(!foreground){slot.attempts=0;return;}
        String detail=error instanceof java.util.concurrent.RejectedExecutionException?"图片队列正在释放上个页面的请求":TerminalMessages.friendly(error.getMessage());
        if(detail==null||detail.isEmpty())detail="未收到可用图片，请检查网络和后台图片地址";
        if(slot.attempts<4){
            long delay=slot.attempts==1?5000:slot.attempts==2?15000:45000;
            final int generation=pageVersion,request=slot.request;
            slot.retry=()->{slot.retry=null;if(!destroyed&&generation==pageVersion&&request==slot.request)loadBrandImage(slot);};
            main.postDelayed(slot.retry,delay);
            if(slot.attempts==1)Toast.makeText(this,"品牌"+(slot.icon?"图标":"背景")+"未更新："+detail+"。保留原显示，5秒后重试。",Toast.LENGTH_LONG).show();
        }else Toast.makeText(this,"品牌"+(slot.icon?"图标":"背景")+"连续4次加载失败："+detail+"。网络恢复后点击顶部品牌区域重试。",Toast.LENGTH_LONG).show();
    }
    private TerminalAppUpdater appUpdater;
    private boolean checkingUpdate;
    private int updateCheckRequest,updateCheckPage;
    private String promptedUpdate="";
    private boolean beginUpdateCheck(){
        if(destroyed||!foreground||isFinishing()||(checkingUpdate&&updateCheckPage==pageVersion))return false;
        checkingUpdate=true;
        updateCheckPage=pageVersion;
        updateCheckRequest++;
        return true;
    }
    private boolean finishUpdateCheck(int request){
        if(request!=updateCheckRequest)return false;
        checkingUpdate=false;
        return !destroyed&&foreground&&!isFinishing();
    }
    private void cancelUpdateCheck(){
        updateCheckRequest++;
        checkingUpdate=false;
    }
    private void promptRequiredUpdate(){
        String required=runtime.requiredUpdateVersion();
        if(required.isEmpty()){promptedUpdate="";return;}
        if(required.equals(promptedUpdate))return;
        showAppUpdate(true);
    }
    private void showAppUpdate(){showAppUpdate(false);}
    private boolean ownsUpdateDialog(int generation,String owner){
        return foreground&&!destroyed&&!isFinishing()&&generation==pageVersion&&owner.equals(runtime.currentSessionId());
    }
    private void showAppUpdate(boolean requiredOnly){
        if(!beginUpdateCheck())return;
        JSONObject config=runtime.appConfig();final int generation=pageVersion,request=updateCheckRequest;
        final String owner=runtime.currentSessionId();
        if(appUpdater==null)appUpdater=new TerminalAppUpdater(this,runtime::appConfig,runtime::apkRateProof,runtime::currentSessionId);
        appUpdater.inspectDownloaded(config,available->{
            if(!finishUpdateCheck(request))return;
            if(!ownsUpdateDialog(generation,owner)){
                if(requiredOnly)promptRequiredUpdate();
                return;
            }
            String required=runtime.requiredUpdateVersion();
            if(requiredOnly&&required.isEmpty())return;
            if(!TerminalAppUpdater.releaseKey(config).equals(TerminalAppUpdater.releaseKey(runtime.appConfig()))){
                showAppUpdate(requiredOnly);
                return;
            }
            String latest=config.optString("latestVersion");boolean newer=false;try{newer=TerminalAppPolicy.older(TerminalProtocol.VERSION,latest);}catch(Exception ignored){}
            android.app.AlertDialog.Builder dialog=new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this,dialogTheme())).setTitle(required.isEmpty()?"APP版本更新":"需要更新后继续核验")
                .setMessage((required.isEmpty()?"":"本设备需要更新至 "+required+" 或更高版本。已有待确认记录会继续补传。\n\n")+"当前版本  "+TerminalProtocol.VERSION+"\n平台版本  "+(latest.isEmpty()?"未发布":latest)+"\n\n"+(available?"安装包已下载，可直接安装。":newer?"发现新版本，可下载更新。":latest.isEmpty()?"平台尚未发布更新。":"暂无可安装的新版本。")+(newer&&!config.optString("updateNotes").trim().isEmpty()?"\n\n更新内容\n"+config.optString("updateNotes").trim():""))
                .setNegativeButton("关闭",null);
            if(available)dialog.setPositiveButton("安装更新",(d,w)->{
                if(ownsUpdateDialog(generation,owner))appUpdater.installReady();
            });
            else if(newer&&!config.optString("updateUrl").isEmpty())dialog.setPositiveButton("下载并更新",(d,w)->{
                if(ownsUpdateDialog(generation,owner))appUpdater.start(config);
            });
            dialog.show();
            if(!required.isEmpty())promptedUpdate=required;
        });
    }
    private void checkAppUpdate(){
        if(!beginUpdateCheck())return;
        final int generation=pageVersion,request=updateCheckRequest;
        runtime.checkAppConfig(error->{
            if(!finishUpdateCheck(request))return;
            if(generation!=pageVersion){promptRequiredUpdate();return;}
            if(error!=null&&runtime.requiredUpdateVersion().isEmpty()){
                new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this,dialogTheme())).setTitle("检查更新失败").setMessage(error).setPositiveButton("知道了",null).show();
                return;
            }
            applyAppConfig();
            showAppUpdate();
        });
    }

    private TerminalCamera camera;
    private final TerminalCamera.Lens currentLens=new TerminalCamera.Lens();
    private boolean accountPage, scanPage, resultPage;
    private TerminalPromptPlayer voicePlayer;
    private String speechStatus="";
    private TextView voiceStatusView;
    private String pendingDiagnostic="",lastCameraError="未记录到相机异常";

    private static final int BLUE=0xff145ee6, INK=0xff162741, MUTED=0xff52637a;
    private static final int PAGE=0xfff4f6fa, LINE=0xffe2e8f0, SUCCESS=0xff06764e, ALERT=0xff8f3e13;
    private final java.util.Map<String,android.graphics.Bitmap> artworkCache=new java.util.HashMap<>();
    private boolean localVoice(){return getSharedPreferences("terminal_audio",MODE_PRIVATE).getBoolean("enabled",true);}
    private TextView loadText, syncDetail, homeAccount,resultReceipt,staffNotice,recoveryNotice;
    private android.app.AlertDialog reauthDialog;
    private String promptedSession="";
    private TextView[] syncValues;
    private TextView[] homeChips;
    private TerminalIconView[] homeIcons;
    private Runnable refreshHomeStatistics,refreshDiagnostics,resumeRecordQuery;
    private TerminalProgressView loadRing;
    private int requestedScanPage=-1,grantedScanPage=-1;
    private String permissionSession="";
    private long permissionNetwork=-1;
    private Button startButton;
    private enum ScanState { PAUSED, STARTING, RUNNING, UNAVAILABLE, ERROR }
    private ScanState scanState=ScanState.PAUSED;
    private boolean precheckVisible;
    private String scanSession="";
    private long scanNetwork=-1;
    private Runnable scanStartupTimeout;
    private TextView resultView,diagnosticView;
    private VerifyMode scanMode=VerifyMode.SINGLE;
    private android.app.AlertDialog modeDialog;
    private LinearLayout liveBanner;
    private TextView liveTitle,scanIndicator;
    private boolean nextVisitorPending;
    private TerminalIconView liveIcon;
    private Runnable clearLiveResult;
    private Runnable retirePassBanner;
    private boolean waitingForLiveReceipt;
    private Button rescanButton;
    private TextureView cameraPreview;
    private int pageVersion;
    private Button continueVerification;
    private LinearLayout pageActions;
    private JSONObject displayedOutcome;
    private String lastState="正在恢复设备状态";
    private String fingerprint() {
        return runtime.fingerprint();
    }
    // Same UTF-8 SHA256 as the platform fingerprintHash; never read or activate the SDK.
    private String deviceIdentitySummary() {
        try {
            byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(fingerprint().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder();
            for(int i=0;i<8;i++)result.append(String.format(java.util.Locale.ROOT,"%02x",digest[i]&255));
            return result.toString();
        } catch(Exception e) { return "读取失败，请检查系统设备标识"; }
    }
    private boolean destroyed, foreground;
    private boolean baiduSettingsOpen;
    private int returnFromSettingsPage=-1;
    private android.app.AlertDialog replacementDialog;

    // Both maintenance actions verify the same device credential online. The
    // new license itself must never be sent to the settings unlock endpoint.
    private String checkMaintenanceAccess(String origin,boolean useGlobal,String secret){
        try{
            unlockMaintenance(origin,useGlobal,secret,null);
            return null;
        }catch(Exception e){
            return e.getMessage()==null?"管理员设置验证失败":e.getMessage();
        }
    }
    private String unlockMaintenance(String origin,boolean useGlobal,String secret,String next)throws Exception{
        JSONObject body=new JSONObject().put(useGlobal?"password":"code",secret).put("fingerprint",fingerprint());
        if(next!=null)body.put("replacementChecksum",TerminalLicensePacket.checksum(next));
        JSONObject reply=new PlatformClient(origin).request("/api/terminal/admin-settings/unlock",body);
        if(!reply.optBoolean("verified"))throw new IllegalStateException(next==null?"管理员设置验证未通过":"维护权限验证未通过");
        if(next==null)return "";
        String proof=reply.optString("replacementProof");
        if(!proof.matches("[0-9a-f]{64}"))throw new IllegalStateException("未取得换码凭证，请核对平台版本后重新验证");
        return proof;
    }

    private String operationsSession="";
    private boolean relockOperations;
    private int accessEpoch;
    private android.app.Dialog operationsPrompt;

    private boolean operationsAllowed(){
        return foreground&&!destroyed&&!operationsSession.isEmpty()&&runtime.hasSession()&&!runtime.loginExpired()
            &&operationsSession.equals(runtime.currentSessionId())&&!runtime.exitingSession();
    }
    private void openOperations(){
        if(!foreground||!runtime.hasSession()||runtime.exitingSession())return;
        final String owner=runtime.currentSessionId(),origin=runtime.platformOrigin();
        final int version=pageVersion,epoch=accessEpoch;
        if(baiduSettingsOpen||busy.get()||license.replacing()){Toast.makeText(this,"正在处理，请稍候",Toast.LENGTH_SHORT).show();return;}
        if(camera!=null)camera.stop();runtime.pauseCamera();
        final EditText password=new EditText(this);password.setSaveEnabled(false);password.setSingleLine();password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);password.setHint("请输入32位一次性维护码");
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(24),dp(12),dp(24),0);box.addView(password);
        android.widget.CheckBox globalPassword=new android.widget.CheckBox(this);globalPassword.setText("使用全平台维护密码（可重复使用）");box.addView(globalPassword);globalPassword.setOnCheckedChangeListener((button,checked)->{password.setText("");password.setHint(checked?"请输入全平台维护密码":"请输入32位一次性维护码");});
        android.app.AlertDialog dialog=new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this, dialogTheme())).setTitle("运维配置管理").setMessage("请使用后台签发的本机维护码或全平台维护密码。维护码 10 分钟内有效，限用一次。").setView(box).setPositiveButton("验证并进入",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{
            final boolean useGlobal=globalPassword.isChecked();final String secret=password.getText().toString();if(secret.isEmpty()){password.setError(useGlobal?"请输入全平台维护密码":"请输入本机一次性维护码");return;}
            dialog.getButton(-1).setEnabled(false);dialog.getButton(-1).setText("正在验证…");
            password.setText("");password.setEnabled(false);globalPassword.setEnabled(false);
            adminWorker.execute(()->{
                final String problem=checkMaintenanceAccess(origin,useGlobal,secret);
                main.post(()->{
                    if(destroyed||!dialog.isShowing())return;
                    if(!foreground||version!=pageVersion||epoch!=accessEpoch||!origin.equals(runtime.platformOrigin())
                            ||!owner.equals(runtime.currentSessionId())||runtime.exitingSession()){dialog.dismiss();return;}
                    dialog.getButton(-1).setEnabled(true);dialog.getButton(-1).setText("验证并进入");
                    password.setEnabled(true);globalPassword.setEnabled(true);
                    if(problem!=null){password.setError(problem);password.requestFocus();return;}
                    dialog.dismiss();operationsSession=owner;showOperations();
                });
            });
        }));
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        operationsPrompt=dialog;
        showSessionDialog(dialog);
    }
    private void showOperations(){
        if(!operationsAllowed()){if(runtime.hasSession())showMaintenance();else showLogin();return;}
        LinearLayout root=page("运维配置管理");pageBack=this::showMaintenance;
        LinearLayout device=card(root);label(device,"设备管理");
        menu(device,"算法授权",()->{if(operationsAllowed())showActivation(this::showOperations);});
        menu(device,"管理员设置",this::enterBaiduSettings);
        LinearLayout data=card(root);label(data,"数据维护");
        menu(data,"记录备份与恢复",()->{if(operationsAllowed())showBackup(this::showOperations);});
        menu(data,"卸载或清除数据前检查",this::showUninstallCheck);
    }
    private void enterBaiduSettings(){
        if(!operationsAllowed())return;
        if(busy.get()){Toast.makeText(this,"算法授权处理中，请稍候",Toast.LENGTH_SHORT).show();return;}
        if(baiduSettingsOpen)return;
        if(camera!=null)camera.stop();
        final int owner=pageVersion,epoch=accessEpoch;
        baiduSettingsOpen=true;
        status.setText("密码验证成功，正在等待算法释放后打开设置…");Toast.makeText(this,"密码验证成功，正在打开管理员设置；本地库加载中可能需要等待",Toast.LENGTH_LONG).show();
        runtime.beginSettings(error->{
            if(owner!=pageVersion||epoch!=accessEpoch||!operationsAllowed()){
                baiduSettingsOpen=false;
                runtime.endSettings();
                if(owner==pageVersion&&!destroyed){
                    operationsSession="";
                    if(foreground)showOperations();else relockOperations=true;
                }
                return;
            }
            if(error!=null){baiduSettingsOpen=false;status.setText(error);new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this, dialogTheme())).setTitle("管理员设置未打开").setMessage(error).setPositiveButton("知道了",null).show();return;}
            try{
                TerminalApplication.unlock();
                Toast.makeText(this,"算法参数只影响本机，保存并返回后手动开始核验",Toast.LENGTH_LONG).show();
                startActivityForResult(new Intent().setClassName(this,"com.example.settinglibrary.SettingActivity")
                        .putExtra("algorithmAuthorizationVerified",license.state().authorized()),201);
            }catch(RuntimeException e){TerminalApplication.lock();baiduSettingsOpen=false;runtime.endSettings();status.setText("算法设置无法打开：当前安装包缺少设置页面，请联系管理员覆盖安装完整版本");}
        });
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==303){
            String snapshot=pendingDiagnostic;pendingDiagnostic="";
            if(result!=RESULT_OK)return;
            if(data==null||data.getData()==null||snapshot.isEmpty()){Toast.makeText(this,"诊断快照已失效，请重新导出",Toast.LENGTH_LONG).show();return;}
            android.net.Uri destination=data.getData();
            adminWorker.execute(()->{
                String message;
                try(java.io.OutputStream out=getContentResolver().openOutputStream(destination,"wt")){
                    if(out==null)throw new java.io.IOException("No output stream");
                    out.write(snapshot.getBytes(java.nio.charset.StandardCharsets.UTF_8));out.flush();message="诊断快照已保存";
                }catch(Exception e){message="诊断导出失败，请检查所选位置的写入权限与剩余空间";}
                final String feedback=message;main.post(()->{if(!destroyed)Toast.makeText(this,feedback,Toast.LENGTH_LONG).show();});
            });return;
        }
        if(request==301||request==302||request==304){
            int owner=backupRequestPage;backupRequestPage=-1;
            if(owner==pageVersion&&runtime.hasSession()&&result==RESULT_OK&&data!=null&&data.getData()!=null)
                backupPassword(data.getData(),request==302,request==304);
            return;
        }
        if(request==201){
            TerminalApplication.lock();
            if(!baiduSettingsOpen)return;
            baiduSettingsOpen=false;
            runtime.endSettings();
            // Android normally delivers the result before onResume. Recheck the
            // original operations session only after returning to the foreground.
            returnFromSettingsPage=pageVersion;
            resumeOperations();
        }
    }
    private void resumeOperations(){
        if(!foreground||destroyed||returnFromSettingsPage<0)return;
        int owner=returnFromSettingsPage;
        returnFromSettingsPage=-1;
        if(owner==pageVersion)showOperations();
    }
    private TextView status,communication,maintenanceConnection,maintenanceAuthorization,maintenanceAccount,maintenanceScenic,loginConnection;
    private Button activate,manualActivation,replaceActivation,activationContinue,syncAuthorization,loginButton,licenseRecovery;
    private TextView licenseBackup, hardwareFingerprintView;
    private TerminalLicenseManager license;
    private boolean activationPage,loginPage,loginSubmitted;
    private volatile boolean authorized;
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        brandImages=new TerminalBrandImages(getApplicationContext());
        voicePlayer=new TerminalPromptPlayer(getApplicationContext(),main);
        runtime=TerminalRuntime.get(this);runtime.attach(this);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        license=TerminalLicenseManager.get(this);authorized=license.state().authorized();license.attach(this);
        if(runtime.hasSession()&&runtime.sessionRestoreBlock().isEmpty())showAccount();else showLogin();
    }
    private boolean compact(){return getResources().getConfiguration().screenWidthDp<360||getResources().getConfiguration().fontScale>1.15f;}
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private GradientDrawable background(int color, int border) {
        GradientDrawable shape = new GradientDrawable(); shape.setColor(color); shape.setCornerRadius(dp(16));
        if(border != 0) shape.setStroke(dp(1),border); return shape;
    }
    private android.graphics.drawable.Drawable artwork(){return artwork("terminal-scenic-20261023.webp");}
    private android.graphics.drawable.Drawable artwork(String name){
        try{android.graphics.Bitmap bmp=artworkCache.get(name);if(bmp==null)try(java.io.InputStream in=getAssets().open(name)){android.graphics.BitmapFactory.Options opt=new android.graphics.BitmapFactory.Options();opt.inSampleSize=2;bmp=android.graphics.BitmapFactory.decodeStream(in,null,opt);artworkCache.put(name,bmp);}return new TerminalLandscapeDrawable(bmp,loginHeader);}catch(Exception e){return new TerminalHeaderDrawable();}
    }
    private void round(android.view.View v,int radius){v.setClipToOutline(true);v.setOutlineProvider(new android.view.ViewOutlineProvider(){public void getOutline(android.view.View view,android.graphics.Outline out){out.setRoundRect(0,0,view.getWidth(),view.getHeight(),dp(radius));}});}
    private LinearLayout iconLabel(String icon,String title,int color,int size){LinearLayout row=new LinearLayout(this);row.setGravity(android.view.Gravity.CENTER_VERTICAL);row.setPadding(0,0,0,dp(10));row.addView(new TerminalIconView(this,icon,color),new LinearLayout.LayoutParams(dp(size),dp(size)));TextView label=text(title,15,INK);label.setPadding(dp(5),0,0,0);row.addView(label);return row;}
    private TextView text(String value,int size,int color){TextView t=new TextView(this);t.setText(value);t.setTextSize(Math.max(14,size));t.setTextColor(color);t.setTypeface(android.graphics.Typeface.create("sans-serif",android.graphics.Typeface.NORMAL));t.setIncludeFontPadding(false);t.setLineSpacing(dp(3),1);if(Build.VERSION.SDK_INT>=29){t.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);}if(Build.VERSION.SDK_INT>=23){t.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);}return t;}
    private LinearLayout card(LinearLayout parent){LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(16),dp(16),dp(16),dp(16));box.setBackground(background(Color.WHITE,LINE));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(12);parent.addView(box,lp);return box;}
    private TextView label(LinearLayout box,String value){TextView t=text(value,18,INK);t.setTypeface(null,android.graphics.Typeface.BOLD);t.setPadding(0,0,0,dp(12));if(Build.VERSION.SDK_INT>=28)t.setAccessibilityHeading(true);box.addView(t);return t;}
    private Button action(LinearLayout box,String value,Runnable click,boolean primary){Button button=new Button(this);button.setText(value);styleButton(button,primary);box.addView(button);button.setOnClickListener(v->click.run());return button;}
    private void describeAction(android.view.View view,String title){
        view.setContentDescription(title);
        view.setMinimumHeight(Math.max(view.getMinimumHeight(),dp(48)));
        view.setFocusable(true);
        view.setAccessibilityDelegate(new android.view.View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(android.view.View host,android.view.accessibility.AccessibilityNodeInfo node){
                super.onInitializeAccessibilityNodeInfo(host,node);
                node.setClassName(Button.class.getName());
            }
        });
    }
    private void divider(LinearLayout parent){
        android.view.View line=new android.view.View(this);
        line.setBackgroundColor(LINE);
        parent.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
    }
    private Button[] pageActionPair(String primary,String secondary,Runnable first,Runnable second,boolean strong){
        if(compact())return new Button[]{action(pageActions,primary,first,strong),action(pageActions,secondary,second,false)};
        LinearLayout row=new LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        pageActions.addView(row,new LinearLayout.LayoutParams(-1,-2));
        Button other=action(row,secondary,second,false),mainAction=action(row,primary,first,strong);
        LinearLayout.LayoutParams otherSize=new LinearLayout.LayoutParams(0,-2,1);
        otherSize.rightMargin=dp(12);
        other.setLayoutParams(otherSize);
        mainAction.setLayoutParams(new LinearLayout.LayoutParams(0,-2,2));
        return new Button[]{mainAction,other};
    }
    private void menu(LinearLayout box,String title,Runnable click){
        boolean exit=title.contains("退出登录");
        String icon=exit?"logout":title.contains("权限")||title.contains("相机")?"scan":title.contains("算法")?"sdk":
            (title.contains("管理员")||title.contains("运维"))?"lock":title.contains("同步")?"upload":title.contains("语音")?"voice":
            title.contains("版本")||title.contains("重新验证")?"retry":title.contains("备份")||title.contains("记录")?"record":
            title.contains("统计")?"chart":title.contains("地址")?"settings":
            title.contains("连接")?"wifi":title.contains("卸载")?"alert":"settings";
        LinearLayout link=new LinearLayout(this);link.setGravity(android.view.Gravity.CENTER_VERTICAL);link.setPadding(0,dp(16),0,dp(16));
        link.addView(new TerminalIconView(this,icon,exit?0xffb62436:BLUE),new LinearLayout.LayoutParams(dp(22),dp(22)));
        TextView caption=text(title,16,exit?0xffb62436:INK);
        TextView detail=null;
        if(title.contains("版本"))detail=text(TerminalProtocol.VERSION.split("-")[0],14,MUTED);
        if("语音播报设置".equals(title))detail=text(runtime.voiceAllowed()&&localVoice()?"已开启":"已关闭",14,MUTED);
        if(CONNECTION_DIAGNOSTICS.equals(title)){
            diagnosticMenuRow=link;
            maintenanceDiagnostic=text("",14,MUTED);
            detail=maintenanceDiagnostic;
        }
        // On narrow screens or with large system fonts, give the title and
        // its status the same full width. Keep a single accessible button.
        LinearLayout labels=new LinearLayout(this);
        boolean stack=detail!=null&&compact();
        labels.setOrientation(stack?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        labels.setGravity(Gravity.CENTER_VERTICAL);
        labels.setPadding(dp(12),0,dp(6),0);
        labels.addView(caption,stack?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1));
        if(detail!=null){
            if(stack)detail.setPadding(0,dp(4),0,0);
            labels.addView(detail,new LinearLayout.LayoutParams(-2,-2));
        }
        link.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        link.addView(text("  ›",22,MUTED));
        box.addView(link,new LinearLayout.LayoutParams(-1,-2));
        link.setOnClickListener(v->click.run());
        describeAction(link,detail==null?title:title+"，"+detail.getText());
        if(CONNECTION_DIAGNOSTICS.equals(title))refreshDiagnosticLabel();
        link.setBackgroundResource(android.R.drawable.list_selector_background);
        android.view.View line=new android.view.View(this);line.setBackgroundColor(0xffedf2f8);box.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
    }
    private TextView miniRow(LinearLayout box,String key,String value){
        LinearLayout line=new LinearLayout(this);
        line.setPadding(0,dp(4),0,dp(4));
        boolean stack=compact();
        if(stack)line.setOrientation(LinearLayout.VERTICAL);
        line.addView(text(key,14,MUTED),new LinearLayout.LayoutParams(stack?-1:dp(94),-2));
        TextView field=text(value,15,INK);
        line.addView(field,new LinearLayout.LayoutParams(stack?-1:0,-2,stack?0:1));box.addView(line);
        return field;
    }
    private void defaultDeviceImage(ImageView device){try(java.io.InputStream in=getAssets().open("terminal-device-20261023.webp")){android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();options.inSampleSize=8;device.setImageBitmap(android.graphics.BitmapFactory.decodeStream(in,null,options));}catch(Exception ignored){device.setImageDrawable(new TerminalMarkDrawable());}}
    private LinearLayout deviceSummary(LinearLayout root,boolean details){
        LinearLayout card=card(root),line=new LinearLayout(this);line.setGravity(android.view.Gravity.TOP);ImageView device=new ImageView(this);device.setScaleType(ImageView.ScaleType.FIT_CENTER);device.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);brandDevice=device;defaultDeviceImage(device);requestBrandImage(deviceSlot,runtime.appConfig().optString("deviceImageUrl"));device.setBackground(background(0xfff0f3f8,0));line.addView(device,new LinearLayout.LayoutParams(dp(details?64:46),dp(details?80:54)));
        LinearLayout copy=new LinearLayout(this);copy.setOrientation(LinearLayout.VERTICAL);copy.setPadding(dp(14),0,0,0);
        line.addView(copy,new LinearLayout.LayoutParams(0,-2,1));deviceNameView=text(runtime.deviceName(),17,INK);
        deviceNameView.setTypeface(null,android.graphics.Typeface.BOLD);copy.addView(deviceNameView);
        line.setGravity(Gravity.CENTER_VERTICAL);card.addView(line);
        if(details){
            JSONObject profile=runtime.uiProfile();
            maintenanceAuthorization=text("算法授权："+authorizationStatus(license.state()),15,authorized?SUCCESS:MUTED);
            maintenanceAuthorization.setPadding(0,dp(6),0,dp(3));copy.addView(maintenanceAuthorization);
            maintenanceConnection=text("",14,SUCCESS);
            maintenanceConnection.setGravity(Gravity.CENTER);
            maintenanceConnection.setPadding(dp(10),dp(5),dp(10),dp(5));
            LinearLayout.LayoutParams badge=new LinearLayout.LayoutParams(-2,-2);
            badge.leftMargin=dp(6);
            if(compact()){
            badge.leftMargin=0;
            badge.topMargin=dp(3);
            copy.addView(maintenanceConnection,badge);
        }else line.addView(maintenanceConnection,badge);
            updateMaintenanceConnection(runtime.communicationStatus());
            maintenanceAccount=miniRow(card,"当前账号",profile.optString("accountName","等待同步"));
            maintenanceScenic=miniRow(card,"所属景区",profile.optString("scenicName","等待同步"));
            miniRow(card,"识别模式","RGB活体");
        }else{
            loginConnection=text(loginConnectionLabel(),14,BLUE);loginConnection.setPadding(0,dp(5),0,0);
            copy.addView(loginConnection);card.setOnClickListener(v->showDiagnostics());
        }
        return card;
    }
    private TextView summaryHeader(LinearLayout box,String heading,String detail){
        LinearLayout header=new LinearLayout(this);
        boolean stack=compact();
        header.setOrientation(stack?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0,0,0,dp(8));
        box.addView(header,new LinearLayout.LayoutParams(-1,-2));
        TextView title=label(header,heading);
        title.setPadding(0,0,0,0);
        title.setLayoutParams(new LinearLayout.LayoutParams(stack?-1:0,-2,stack?0:1));
        TextView caption=text(detail,14,MUTED);
        caption.setPadding(0,stack?dp(4):0,0,0);
        header.addView(caption);
        return caption;
    }
    private TextView[] metricCells(LinearLayout box,String[] labels,String[] icons,int[] colors){
        return metricCells(box,labels,null,icons,colors);
    }
    private TextView[] metricCells(LinearLayout box,String[] labels,String[] hints,String[] icons,int[] colors){
        TextView[] values=new TextView[labels.length];
        int columns=compact()||getResources().getConfiguration().screenWidthDp<388?2:4;
        LinearLayout strip=null;
        for(int i=0;i<labels.length;i++){
            if(i%columns==0){strip=new LinearLayout(this);box.addView(strip,new LinearLayout.LayoutParams(-1,-2));}
            LinearLayout cell=new LinearLayout(this);cell.setOrientation(LinearLayout.VERTICAL);cell.setGravity(Gravity.CENTER);
            cell.setPadding(dp(2),dp(4),dp(2),dp(4));
            cell.addView(new TerminalIconView(this,icons[i],colors[i]),new LinearLayout.LayoutParams(dp(23),dp(23)));
            TextView value=text("—",21,INK);value.setGravity(Gravity.CENTER);value.setTypeface(null,android.graphics.Typeface.BOLD);
            value.setPadding(0,dp(4),0,dp(3));
            cell.addView(value,new LinearLayout.LayoutParams(-1,-2));values[i]=value;
            TextView caption=text(labels[i],14,MUTED);caption.setGravity(Gravity.CENTER);
            cell.addView(caption,new LinearLayout.LayoutParams(-1,-2));
            if(hints!=null){
                TextView hint=text(hints[i],12,MUTED);hint.setGravity(Gravity.CENTER);
                cell.addView(hint,new LinearLayout.LayoutParams(-1,-2));
            }
            strip.addView(cell,new LinearLayout.LayoutParams(0,-2,1));
        }
        return values;
    }
    private void recordRow(LinearLayout parent,JSONObject item){
        LinearLayout row=new LinearLayout(this);row.setGravity(android.view.Gravity.CENTER_VERTICAL);row.setPadding(0,dp(12),0,dp(12));TerminalIconView avatar=new TerminalIconView(this,"person",0xff91b2e6);avatar.setBackground(background(0xffedf5ff,0));row.addView(avatar,new LinearLayout.LayoutParams(dp(44),dp(48)));
        String identity=(item.optString("name")+"  "+item.optString("identity")).trim();
        if(identity.isEmpty())identity="未匹配到人员";
        String place=(item.optString("scenicName",runtime.uiProfile().optString("scenicName",""))+"  "+item.optString("deviceName")).trim();
        String receipt=item.optBoolean("manual")?"无需设备回执":item.has("confirmed")?(item.optBoolean("confirmed")?"平台已确认":"等待平台确认"):"确认状态未知";
        String id=item.optString("id");
        String detailText=item.optString("time")+"\n"+identity+"\n"+place+"\n"+receipt+(id.isEmpty()?"":"\n记录编号 "+id)+"\n"+TerminalDecisionText.normalize(item.optString("text"));
        LinearLayout detail=new LinearLayout(this);detail.setOrientation(LinearLayout.VERTICAL);detail.setPadding(dp(10),0,0,0);
        row.addView(detail,new LinearLayout.LayoutParams(0,-2,1));
        TextView name=text(identity,16,INK);name.setTypeface(null,android.graphics.Typeface.BOLD);detail.addView(name);
        boolean pass=item.optBoolean("pass");
        TextView outcome=text(item.optString("title","待处理")+"  ·  "+receipt,15,pass?SUCCESS:ALERT);
        outcome.setPadding(0,dp(4),0,dp(4));detail.addView(outcome);
        detail.addView(text(item.optString("time"),14,MUTED));
        if(!place.isEmpty())detail.addView(text(place,14,MUTED));
        row.addView(text(" ›",21,MUTED));parent.addView(row,new LinearLayout.LayoutParams(-1,-2));row.setFocusable(true);
        int version=pageVersion;
        row.setOnClickListener(v->{
            if(version==pageVersion)showSessionDialog(new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this, dialogTheme()))
                .setTitle(item.optString("title","核验详情")).setMessage(detailText).setPositiveButton("关闭",null).create());
        });
        divider(parent);
    }
    private void pair(LinearLayout root,String first,Runnable a,String second,Runnable b){
        if(compact()){action(root,second,b,true);action(root,first,a,false);return;}
        LinearLayout bar=new LinearLayout(this);Button left=new Button(this),right=new Button(this);left.setText(first);right.setText(second);styleButton(left,false);styleButton(right);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.setMargins(0,dp(10),dp(5),0);bar.addView(left,lp);LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(0,-2,1);rp.setMargins(dp(5),dp(10),0,0);bar.addView(right,rp);root.addView(bar,new LinearLayout.LayoutParams(-1,-2));left.setOnClickListener(v->a.run());right.setOnClickListener(v->b.run());
    }
    private TextView row(LinearLayout box,String key,String value){
        LinearLayout line=new LinearLayout(this);line.setGravity(android.view.Gravity.CENTER_VERTICAL);line.setPadding(0,dp(12),0,dp(12));TextView title=text(key,14,MUTED),right=text(TerminalMessages.friendly(value),15,INK);
        if(compact()){line.setOrientation(LinearLayout.VERTICAL);line.addView(title);right.setPadding(0,dp(5),0,0);line.addView(right,new LinearLayout.LayoutParams(-1,-2));}
        else{line.addView(title,new LinearLayout.LayoutParams(dp(Math.max(96,Math.min(132,key.length()*16+8))),-2));right.setGravity(android.view.Gravity.END);line.addView(right,new LinearLayout.LayoutParams(0,-2,1));}
        box.addView(line,new LinearLayout.LayoutParams(-1,-2));return right;
    }
    private String scenicTitle(){
        String name=runtime.uiProfile().optString("scenicName","").trim();
        return name.isEmpty()?"正在获取景区信息":name;
    }
    private static String diagnosticLabel(boolean connected,boolean expired,boolean reachable,boolean checking,String registration){
        if(registration.contains("已停用"))return "已停用";
        if(registration.contains("设备已删除"))return "已删除";
        if(!connected)return "网络断开";
        if(expired)return "需登录";
        if(reachable&&registration.startsWith("平台通信：在线"))return "正常";
        if(checking||registration.contains("正在")||registration.contains("等待"))return "检查中";
        if(!reachable)return "平台未连接";
        if(registration.contains("尚未登记"))return "未登记";
        return "未连接";
    }
    private void refreshDiagnosticLabel(){
        if(maintenanceDiagnostic==null)return;
        String label=diagnosticLabel(runtime.syncConnected(),runtime.loginExpired(),runtime.platformReachable(),
                runtime.connectionChecking(),runtime.communicationStatus());
        if(label.contentEquals(maintenanceDiagnostic.getText()))return;
        maintenanceDiagnostic.setText(label);
        maintenanceDiagnostic.setTextColor("正常".equals(label)?SUCCESS:"检查中".equals(label)?MUTED:ALERT);
        android.view.View row=diagnosticMenuRow;
        if(row!=null)row.setContentDescription(CONNECTION_DIAGNOSTICS+"，"+label);
    }
    private void updateMaintenanceConnection(String value){
        refreshDiagnosticLabel();
        if(maintenanceConnection==null)return;
        boolean disabled=value.contains("已停用");
        boolean connected=runtime.syncConnected();
        boolean online=connected&&!disabled&&runtime.platformReachable()&&value.startsWith("平台通信：在线");
        boolean waiting=connected&&(value.contains("等待")||value.contains("正在")||runtime.connectionChecking());
        String label=disabled?"已停用":!connected?"网络断开":online?"在线":waiting?"连接中":"未连接";
        maintenanceConnection.setText(label);
        maintenanceConnection.setTextColor(online?SUCCESS:waiting?MUTED:ALERT);
        maintenanceConnection.setBackground(background(online?0xffe6f8f1:waiting?0xffeff3f9:0xfffff0ed,0));
        maintenanceConnection.setContentDescription("设备状态，"+label);
    }
    private String connectionLabel(){
        String registration=runtime.communicationStatus();
        if(registration.contains("已停用"))return "已停用";
        if(registration.contains("设备已删除"))return "已删除";
        if(!runtime.syncConnected())return "网络断开";
        if(runtime.connectionHealthy())return "平台在线";
        if(runtime.platformReachable())return "平台可达";
        return runtime.connectionChecking()?"连接中":"等待重连";
    }
    private Runnable pendingConnectionCheck;
    private void cancelConnectionCheck(){
        if(pendingConnectionCheck!=null)main.removeCallbacks(pendingConnectionCheck);
        pendingConnectionCheck=null;
    }
    private void startConnectionCheck(){
        cancelConnectionCheck();
        if(!foreground||(!loginPage&&!diagnosticsPage))return;
        final int owner=pageVersion;
        pendingConnectionCheck=new Runnable(){
            private int sent;
            @Override public void run(){
                if(this!=pendingConnectionCheck||destroyed||owner!=pageVersion||!foreground)return;
                if(loginPage&&runtime.hasSession())return;
                if(sent>0&&runtime.connectionHealthy())return;
                if(sent>0&&(runtime.connectionChecking()||runtime.signingIn())){
                    main.postDelayed(this,1500);
                    return;
                }
                if(diagnosticsPage){
                    license.refreshHardwareFingerprint();
                    if(sent==0)status.setText("正在检查连接与同步…");
                }
                runtime.retryConnection();
                if(loginConnection!=null)loginConnection.setText(loginConnectionLabel());
                // Normal background polls take over after these two short retries.
                sent++;
                if(sent<3)main.postDelayed(this,sent==1?3500:9000);
            }
        };
        pendingConnectionCheck.run();
    }
    private String loginConnectionLabel(){
        String registration=runtime.communicationStatus();
        if(!runtime.syncConnected())return "网络断开  ·  等待自动重连  ›";
        if(runtime.connectionHealthy())return "已连接平台  ·  查看诊断  ›";
        if("请检查平台连接地址".equals(runtime.platformReachability()))return "请检查平台连接地址  ›";
        if(!runtime.platformReachable())return runtime.connectionChecking()?"正在连接平台…  ›":"等待自动重连  ·  查看诊断  ›";
        if(registration.contains("设备已删除"))return "平台可达 · 设备状态待核对  ›";
        if(registration.contains("尚未登记"))return "平台可达 · 登录后登记设备  ›";
        return runtime.connectionChecking()?"平台可达 · 正在核对设备  ›":"平台可达 · 查看设备状态  ›";
    }
    // Account-bound dialogs die with their page. The independent updater
    // and public login diagnostics must survive an account handover.
    private android.app.Dialog sessionDialog;
    private int backupRequestPage=-1;
    private void dismissSessionDialog(){
        android.app.Dialog dialog=sessionDialog;
        sessionDialog=null;
        if(dialog!=null)dialog.dismiss();
    }
    private void showSessionDialog(android.app.Dialog dialog){
        if(destroyed||!runtime.hasSession())return;
        dismissSessionDialog();
        sessionDialog=dialog;
        dialog.setOnDismissListener(d->{if(sessionDialog==dialog)sessionDialog=null;if(operationsPrompt==dialog)operationsPrompt=null;});
        dialog.show();
    }
    private boolean returnAfterRelease(){
        if(runtime.hasSession()||loginPage||baiduSettingsOpen||!pageOpenedWithSession)return false;
        cancelUpdateCheck();
        pendingDiagnostic="";
        backupRequestPage=-1;
        showLogin();
        return true;
    }
    private LinearLayout page(String title){return page(title,true);}
    private LinearLayout page(String title,boolean navigation){
        retirePassBanner=null;
        cancelConnectionCheck();
        cancelPendingStart();
        dismissModeDialog();
        if(replacementDialog!=null)replacementDialog.dismiss();
        replaceActivation=null;
        clearContinuousFeedback();
        liveBanner=null;liveTitle=null;scanIndicator=null;liveIcon=null;rescanButton=null;
        dismissSessionDialog();
        pageBack=null;
        setupStep=null;setupSession="";grantAttempted=false;grantButton=null;helperButton=null;
        stopSpeech();
        voiceRows.clear();
        refreshPermissions=null;
        previewGuide=null;connectionState=null;registrationState=null;maintenanceDiagnostic=null;diagnosticMenuRow=null;retryReceipt=null;loginRestoreMessage="";
        boolean login="登录".equals(title),home="一卡通核验端".equals(title),result="核验结果".equals(title);
        if(home||login||"设备维护".equals(title)||"核验记录".equals(title))operationsSession="";
        // A tap queued on a previous tab can race the release notification.
        // Keep its owner until we actually rebuild the login page.
        pageOpenedWithSession=!login&&(pageOpenedWithSession||runtime.hasSession());
        boolean portraitControls=result||"人脸核验".equals(title)||"连续核验".equals(title);
        boolean branded=login||home;
        if(camera!=null){camera.stop();camera=null;}else if(runtime!=null)runtime.pauseCamera();
        if(refreshHomeStatistics!=null){main.removeCallbacks(refreshHomeStatistics);refreshHomeStatistics=null;}
        if(refreshDiagnostics!=null){main.removeCallbacks(refreshDiagnostics);refreshDiagnostics=null;}
        resumeRecordQuery=null;
        resetBrandImages();if(scanStartupTimeout!=null){main.removeCallbacks(scanStartupTimeout);scanStartupTimeout=null;}scanState=ScanState.PAUSED;precheckVisible=false;startButton=null;
        brandHeading=null;brandSubtitle=null;brandSupport=null;appNotice=null;deviceNameView=null;brandIcon=null;brandDevice=null;brandBanner=null;voiceStatusView=null;maintenanceConnection=null;maintenanceAuthorization=null;maintenanceAccount=null;maintenanceScenic=null;loginConnection=null;loginPage=false;loginSubmitted=false;loginButton=null;activationPage=false;manualActivation=null;licenseRecovery=null;licenseBackup=null;hardwareFingerprintView=null;accountPage=false;scanPage=false;resultPage=result;pageActions=null;syncPage=false;syncAuthorization=null;maintenancePage=false;diagnosticsPage=false;maintenanceMetrics=null;homeAccount=null;homeIcons=null;homeChips=null;resultReceipt=null;continueVerification=null;displayedOutcome=null;staffNotice=null;recoveryNotice=null;loadRing=null;loadText=null;syncDetail=null;pageVersion++;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);getWindow().setStatusBarColor(Color.TRANSPARENT);getWindow().setNavigationBarColor(Color.WHITE);if(android.os.Build.VERSION.SDK_INT>=28){WindowManager.LayoutParams windowParams=getWindow().getAttributes();windowParams.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;getWindow().setAttributes(windowParams);}
        getWindow().getDecorView().setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE|android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|(android.os.Build.VERSION.SDK_INT>=23&&!home?android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR:0)|(android.os.Build.VERSION.SDK_INT>=26?android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR:0));
        LinearLayout shell=new LinearLayout(this);shell.setOrientation(LinearLayout.VERTICAL);shell.setBackgroundColor(Color.TRANSPARENT);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);shell.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout outer=new LinearLayout(this);outer.setOrientation(LinearLayout.VERTICAL);scroll.addView(outer);
        loginHeader=login;
        LinearLayout banner=new LinearLayout(this);
        banner.setOrientation(LinearLayout.VERTICAL);
        banner.setGravity(android.view.Gravity.CENTER_VERTICAL);
        banner.setPadding(dp(login?30:16),dp(login?16:8),dp(16),dp(branded?20:8));
        banner.setBackgroundColor(branded?Color.TRANSPARENT:Color.WHITE);
        int headerHeight=dp(login?148:home?88:56);
        banner.setMinimumHeight(headerHeight);
        outer.addView(banner,new LinearLayout.LayoutParams(-1,-2));
        if(login){brandIcon=new ImageView(this);brandIcon.setImageDrawable(new TerminalMarkDrawable());brandIcon.setContentDescription("核验端应用图标");brandIcon.setBackground(background(Color.WHITE,0));brandIcon.setClipToOutline(true);LinearLayout.LayoutParams iconLp=new LinearLayout.LayoutParams(dp(64),dp(64));iconLp.bottomMargin=dp(12);banner.addView(brandIcon,iconLp);}
        LinearLayout top=new LinearLayout(this);top.setGravity(android.view.Gravity.CENTER_VERTICAL);
        if(!home&&!login&&!"设备维护".equals(title)&&!"使用前设置".equals(title)){TerminalIconView back=new TerminalIconView(this,"back",INK);back.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES);top.addView(back,new LinearLayout.LayoutParams(dp(48),dp(48)));describeAction(back,"返回");back.setBackground(interactiveBackground(Color.TRANSPARENT,0,0xffeef4fd,BLUE));back.setOnClickListener(v->onBackPressed());}
        TextView heading=text(login?"年票核验端":home?"年票核验端":title,login?27:home?24:20,home?Color.WHITE:INK);if(home||login)brandHeading=heading;heading.setTypeface(null,android.graphics.Typeface.BOLD);if(Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);if(!home&&!login&&!"设备维护".equals(title))heading.setGravity(android.view.Gravity.CENTER);top.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        if("使用前设置".equals(title))top.addView(new android.view.View(this),0,new LinearLayout.LayoutParams(dp(48),1));
        if(home)top.addView(new TerminalIconView(this,"scan",Color.WHITE),new LinearLayout.LayoutParams(dp(26),dp(26)));
        if(!home&&!login&&!"设备维护".equals(title))top.addView(new android.view.View(this),new LinearLayout.LayoutParams(dp(48),1));banner.addView(top,new LinearLayout.LayoutParams(-1,-2));
        if(home){TextView subtitle=text(scenicTitle(),15,Color.WHITE);brandSubtitle=subtitle;subtitle.setPadding(0,dp(5),0,0);banner.addView(subtitle);}
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(16),0,dp(16),dp(16));LinearLayout.LayoutParams content=new LinearLayout.LayoutParams(-1,-2);content.topMargin=dp(branded?-8:12);outer.addView(root,content);
        communication=text(runtime.communicationStatus(),12,MUTED);communication.setPadding(dp(4),0,0,dp(6));root.addView(communication);communication.setVisibility(android.view.View.GONE);
        appNotice=text("",15,0xff923800);
        appNotice.setPadding(dp(14),dp(12),dp(14),dp(12));appNotice.setMinimumHeight(dp(48));
        appNotice.setBackground(background(0xfffff5e8,0));appNotice.setMaxLines(2);appNotice.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status=text("",16,INK);
        status.setPadding(dp(12),dp(9),dp(12),dp(9));
        status.setVisibility(android.view.View.GONE);
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setBackground(background(0xffeef4fd,LINE));
        status.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence text,int start,int count,int after){}
            public void onTextChanged(CharSequence text,int start,int before,int count){
                status.setVisibility(text.length()==0?android.view.View.GONE:android.view.View.VISIBLE);
            }
            public void afterTextChanged(android.text.Editable text){}
        });
        LinearLayout.LayoutParams noticeParams=new LinearLayout.LayoutParams(-1,-2);
        noticeParams.bottomMargin=dp(10);root.addView(appNotice,0,noticeParams);
        addStaffNotice(root);
        LinearLayout.LayoutParams statusParams=new LinearLayout.LayoutParams(-1,-2);
        // Keep the working camera and start action in place while the roster changes.
        // Detailed sync diagnostics remain on the personnel page.
        statusParams.bottomMargin=dp(10);
        if(!home)root.addView(status,statusParams);
        if(portraitControls){
            divider(shell);
            pageActions=new LinearLayout(this);
            pageActions.setOrientation(LinearLayout.VERTICAL);
            pageActions.setPadding(dp(16),dp(8),dp(16),dp(8));
            pageActions.setBackgroundColor(Color.WHITE);
            shell.addView(pageActions,new LinearLayout.LayoutParams(-1,-2));
        }
        if(runtime.hasSession()&&navigation&&!setupLocked){LinearLayout nav=new LinearLayout(this);nav.setBackgroundColor(Color.WHITE);String[] names={"核验","记录","维护"},icons={"home","record","settings"};int selected=home?0:"核验记录".equals(title)?1:"设备维护".equals(title)?2:-1;for(int i=0;i<3;i++){final int index=i;LinearLayout tab=new LinearLayout(this);tab.setOrientation(LinearLayout.VERTICAL);tab.setGravity(android.view.Gravity.CENTER);int tint=i==selected?BLUE:MUTED;tab.addView(new TerminalIconView(this,icons[i],tint),new LinearLayout.LayoutParams(dp(23),dp(23)));TextView caption=text(names[i],11,tint);caption.setPadding(0,dp(3),0,0);caption.setGravity(android.view.Gravity.CENTER);tab.addView(caption,new LinearLayout.LayoutParams(-1,-2));tab.setMinimumHeight(dp(59));tab.setPadding(0,dp(8),0,dp(8));tab.setSelected(i==selected);describeAction(tab,names[i]);tab.setBackground(interactiveBackground(Color.WHITE,0,0xffeef4fd,BLUE));nav.addView(tab,new LinearLayout.LayoutParams(0,-2,1));tab.setOnClickListener(v->{if(index==0)showAccount();else if(index==1)showLocalRecords();else showMaintenance();});}shell.addView(nav,new LinearLayout.LayoutParams(-1,-2));}
        if(!portraitControls)addSupport(outer);
        FrameLayout frame=new FrameLayout(this);
        frame.setBackgroundColor(PAGE);
        LinearLayout backdrop=new LinearLayout(this);
        backdrop.setBackground(branded?artwork():background(Color.WHITE,0));
        if(branded){
            brandBanner=backdrop;
            banner.setOnClickListener(v->retryBrandImages());
        }
        frame.addView(backdrop,new FrameLayout.LayoutParams(-1,headerHeight));
        frame.addView(shell,new FrameLayout.LayoutParams(-1,-1));
        final int[] headerInset={0};
        banner.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            android.view.ViewGroup.LayoutParams lp=backdrop.getLayoutParams();
            int height=banner.getHeight()+headerInset[0];
            if(lp.height!=height){lp.height=height;backdrop.setLayoutParams(lp);}
        });
        frame.setOnApplyWindowInsetsListener((view,insets)->{
            int topInset=insets.getSystemWindowInsetTop();
            int leftInset=insets.getSystemWindowInsetLeft(),rightInset=insets.getSystemWindowInsetRight(),bottomInset=insets.getSystemWindowInsetBottom();
            if(Build.VERSION.SDK_INT>=28&&insets.getDisplayCutout()!=null){
                android.view.DisplayCutout cutout=insets.getDisplayCutout();
                topInset=Math.max(topInset,cutout.getSafeInsetTop());
                leftInset=Math.max(leftInset,cutout.getSafeInsetLeft());
                rightInset=Math.max(rightInset,cutout.getSafeInsetRight());
                bottomInset=Math.max(bottomInset,cutout.getSafeInsetBottom());
            }
            headerInset[0]=topInset;
            shell.setPadding(leftInset,topInset,rightInset,bottomInset);
            android.view.ViewGroup.LayoutParams headerLp=backdrop.getLayoutParams();
            headerLp.height=banner.getHeight()+topInset;
            backdrop.setLayoutParams(headerLp);
            return insets.consumeSystemWindowInsets();
        });
        setContentView(frame);frame.requestApplyInsets();applyAppConfig();return root;
    }
    private void addSupport(LinearLayout shell){
        TextView support=text(runtime.appConfig().optString("supportText","河北领路人科技有限公司 提供技术支持"),11,MUTED);brandSupport=support;support.setGravity(android.view.Gravity.CENTER);support.setPadding(dp(8),dp(9),dp(8),dp(9));support.setMinHeight(dp(40));support.setBackgroundColor(Color.WHITE);applySupportConfig();shell.addView(support,new LinearLayout.LayoutParams(-1,-2));
    }
    private Runnable refreshPermissions;

    private TextView permissionRow(LinearLayout parent,String name,String hint,Runnable open){
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0,dp(12),0,dp(12));
        LinearLayout copy=new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        copy.addView(text(name,16,INK));
        TextView explanation=text(hint,13,MUTED);
        explanation.setPadding(0,dp(4),dp(8),0);
        copy.addView(explanation);
        TextView state=text("",14,BLUE);
        if(compact()){
            copy.addView(state);
            state.setPadding(0,dp(6),0,0);
        }
        row.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        if(!compact())row.addView(state);
        row.addView(text("  ›",22,MUTED));
        row.setOnClickListener(v->{if(foreground&&runtime.hasSession()&&!runtime.exitingSession())open.run();});
        row.setMinimumHeight(dp(56));
        row.setFocusable(true);
        row.setBackgroundResource(android.R.drawable.list_selector_background);
        parent.addView(row,new LinearLayout.LayoutParams(-1,-2));
        return state;
    }
    private void showPermissions(){
        LinearLayout root=page("APP权限管理");
        pageBack=this::showMaintenance;
        status.setText("");
        final TerminalPermissionSettings settings=new TerminalPermissionSettings(this);
        boolean mi=TerminalPermissionSettings.isXiaomi();
        java.util.Map<Item,TextView> fields=new java.util.EnumMap<>(Item.class);
        LinearLayout verify=card(root);
        label(verify,"现场核验");
        fields.put(Item.CAMERA,permissionRow(verify,"相机","请选择「仅在使用中允许」",()->{
            if(cameraAllowed())settings.open(Item.CAMERA);else requestCamera(false);
        }));
        LinearLayout background=card(root);
        label(background,"息屏同步");
        fields.put(Item.NOTIFICATIONS,permissionRow(background,"同步通知","开启通知和「核验端数据同步」",()->settings.open(Item.NOTIFICATIONS)));
        divider(background);
        fields.put(Item.BATTERY,permissionRow(background,mi?"省电策略":"电池优化",
                mi?"选择「无限制」，减少息屏中断":"允许本应用在后台运行",()->settings.open(Item.BATTERY)));
        if(Build.VERSION.SDK_INT>=28){
            divider(background);
            fields.put(Item.BACKGROUND,permissionRow(background,"后台运行","检查系统对应用的后台限制",()->settings.open(Item.BACKGROUND)));
        }
        LinearLayout other=card(root);
        label(other,"更新与系统");
        fields.put(Item.INSTALL,permissionRow(other,"安装更新","仅在手动安装新版本时需要",()->settings.open(Item.INSTALL)));
        root.addView(text("省电策略以系统设置为准。",14,MUTED));
        refreshPermissions=()->{
            for(java.util.Map.Entry<Item,TextView> entry:fields.entrySet()){
                TerminalPermissionSettings.State value=settings.read(entry.getKey());
                entry.getValue().setText(value.label);
                entry.getValue().setTextColor(value==TerminalPermissionSettings.State.REVIEW?BLUE:
                        value==TerminalPermissionSettings.State.ALLOWED||value==TerminalPermissionSettings.State.ENABLED||
                        value==TerminalPermissionSettings.State.EXEMPT||value==TerminalPermissionSettings.State.UNRESTRICTED?
                        0xff08765b:0xffa34700);
            }
        };
        refreshPermissions.run();
    }
    private boolean cameraAllowed(){return Build.VERSION.SDK_INT<23||checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED;}
    private boolean setupLocked;
    private Step setupStep;
    private String setupSession="";
    private android.content.SharedPreferences setupPreferences(){
        return getSharedPreferences("terminal_permissions",MODE_PRIVATE);
    }
    private Step nextSetupStep(){
        TerminalPermissionSettings reader=new TerminalPermissionSettings(this);
        return TerminalSetup.next(reader::read);
    }
    private boolean setupOwner(Step step,int page){
        return !destroyed&&foreground&&runtime.hasSession()&&!runtime.exitingSession()&&
                !runtime.loginExpired()&&page==pageVersion&&step==setupStep&&
                !setupSession.isEmpty()&&setupSession.equals(runtime.currentSessionId());
    }
    private boolean requireSetup(){
        if(!runtime.hasSession())return false;
        Step step=nextSetupStep();
        if(step==null){setupLocked=false;return false;}
        showSetup(step);
        return true;
    }
    private void showSetup(Step step){
        setupLocked=true;
        operationsSession="";
        LinearLayout root=page("使用前设置",false);
        setupStep=step;
        setupSession=runtime.currentSessionId();
        pageBack=()->moveTaskToBack(true);
        int owner=pageVersion;
        status.setText("");
        LinearLayout box=card(root);
        TextView progress=text("第 "+(step.ordinal()+1)+" 步",15,BLUE);
        progress.setPadding(0,0,0,dp(10));
        box.addView(progress);
        label(box,step.title);
        TextView help=text(step.help,16,INK);
        help.setLineSpacing(dp(5),1);
        help.setPadding(0,0,0,dp(14));
        box.addView(help);
        grantButton=action(box,"重新申请",()->requestSetupGrant(step,owner),true);
        helperButton=action(box,"管理员处理",()->{
            if(setupOwner(step,owner))new TerminalPermissionSettings(this).open(step.item);
        },false);
        helperButton.setVisibility(android.view.View.GONE);
        main.post(()->requestSetupGrant(step,owner));
        TextView note=text("设置期间，人员同步和记录补传照常进行。",14,MUTED);
        note.setPadding(dp(4),dp(8),dp(4),dp(8));
        root.addView(note);
    }
    private static final int GRANT_CAMERA=220,GRANT_NOTICES=221;
    private Button grantButton,helperButton;
    private int grantOwner=-1;
    private boolean grantAttempted;

    private String grantPermission(Step step){
        if(step==Step.CAMERA)return Manifest.permission.CAMERA;
        if(step==Step.NOTIFICATIONS&&Build.VERSION.SDK_INT>=33)return Manifest.permission.POST_NOTIFICATIONS;
        throw new IllegalArgumentException("此系统不支持该权限申请");
    }
    private boolean canRequestGrant(Step step){
        if(Build.VERSION.SDK_INT<23)return false;
        if(step!=Step.CAMERA&&(step!=Step.NOTIFICATIONS||Build.VERSION.SDK_INT<33))return false;
        String permission=grantPermission(step);
        return TerminalSetup.canPrompt(step,Build.VERSION.SDK_INT,
                checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED,
                setupPreferences().getBoolean("denied_"+permission,false),
                shouldShowRequestPermissionRationale(permission));
    }
    private void grantHelp(Step step){
        boolean retry=canRequestGrant(step);
        grantButton.setEnabled(true);
        helperButton.setVisibility(retry?android.view.View.GONE:android.view.View.VISIBLE);
        grantButton.setText(retry?"重新申请":"重新检查");
        status.setText(retry?"还没有允许，请点「重新申请」。":
                "系统无法再弹出授权窗口，请联系管理员协助开启"+(step==Step.CAMERA?"相机。":"通知。"));
    }
    private void requestSetupGrant(Step step,int owner){
        if(!setupOwner(step,owner)||grantOwner>=0||!runtime.requiredUpdateVersion().isEmpty())return;
        if(nextSetupStep()!=step){showAccount();return;}
        grantAttempted=true;
        if(!canRequestGrant(step)){
            grantHelp(step);
            return;
        }
        if(Build.VERSION.SDK_INT>=23){
            grantOwner=owner;
            grantButton.setEnabled(false);
            status.setText("");
            try{
                requestPermissions(new String[]{grantPermission(step)},step==Step.CAMERA?GRANT_CAMERA:GRANT_NOTICES);
            }catch(RuntimeException unavailable){
                grantOwner=-1;
                grantButton.setEnabled(true);
                helperButton.setVisibility(android.view.View.VISIBLE);
                status.setText("暂时无法申请权限，请重试或联系管理员。");
            }
        }
    }
    private void setupGrantResult(int request,int[] grants){
        Step step=request==GRANT_CAMERA?Step.CAMERA:Step.NOTIFICATIONS;
        int owner=grantOwner;
        grantOwner=-1;
        if(destroyed||owner!=pageVersion||setupStep!=step||!setupSession.equals(runtime.currentSessionId()))return;
        if(grants.length>0&&(step==Step.CAMERA||Build.VERSION.SDK_INT>=33))setupPreferences().edit().putBoolean("denied_"+grantPermission(step),
                grants[0]!=PackageManager.PERMISSION_GRANTED).apply();
        // The OS may deliver this before onResume. Never enter the home page
        // based on a dialog result alone or immediately reopen a dismissed prompt.
        main.post(this::resumeSetup);
    }
    private void resumeSetup(){
        if(!foreground||destroyed||!runtime.hasSession()||grantOwner>=0)return;
        Step step=setupStep;
        if(step==null){
            if(accountPage&&!runtime.exitingSession()&&!runtime.loginExpired())requireSetup();
            return;
        }
        if(!setupOwner(step,pageVersion))return;
        if(nextSetupStep()!=step){showAccount();return;}
        if(grantAttempted)grantHelp(step);
        else {
            int owner=pageVersion;
            main.post(()->{if(!grantAttempted)requestSetupGrant(step,owner);});
        }
    }
    private void openAppPermissions(){
        try{startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+getPackageName())));}
        catch(RuntimeException e){Toast.makeText(this,"请在手机设置的应用管理中选择年票核验端",Toast.LENGTH_LONG).show();}
    }
    private void requestCamera(boolean start){
        requestedScanPage=grantedScanPage=-1;
        if(cameraAllowed()){if(start)showScan();return;}
        boolean asked=getSharedPreferences("terminal_permissions",MODE_PRIVATE).getBoolean("cameraAsked",false);
        if(asked&&!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)){
            new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this, dialogTheme())).setTitle("相机权限尚未开启").setMessage("系统可能已停止弹出授权窗口，请到系统权限设置中开启相机。同步和统计仍可使用。")
                .setPositiveButton("打开设置",(d,w)->openAppPermissions()).setNegativeButton("取消",null).show();return;
        }
        getSharedPreferences("terminal_permissions",MODE_PRIVATE).edit().putBoolean("cameraAsked",true).apply();
        if(start){
            requestedScanPage=pageVersion;
            permissionSession=runtime.currentSessionId();
            permissionNetwork=runtime.startNetworkGeneration();
        }
        requestPermissions(new String[]{Manifest.permission.CAMERA},200);
    }
    private void styleInput(EditText field, String hint) {
        field.setHint(hint);field.setTextSize(16);field.setSingleLine();field.setPadding(dp(14),dp(12),dp(14),dp(12));
        field.setTextColor(Color.rgb(28,46,73));field.setHintTextColor(MUTED);
        field.setBackground(interactiveBackground(0xfff7f9fc,0xffd6dfea,Color.WHITE,BLUE));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);field.setMinHeight(dp(52));params.bottomMargin=dp(14);field.setLayoutParams(params);
    }
    private void addInputLabel(LinearLayout form,String icon,String title,EditText field){
        field.setId(android.view.View.generateViewId());
        LinearLayout label=iconLabel(icon,title,BLUE,22);
        label.getChildAt(1).setLabelFor(field.getId());
        form.addView(label);
    }
    private android.graphics.drawable.Drawable interactiveBackground(int fill,int stroke,int focus,int focusStroke){
        return interactiveBackground(fill,stroke,focus,focusStroke,fill,stroke);
    }
    private android.graphics.drawable.Drawable interactiveBackground(int fill,int stroke,int focus,int focusStroke,int disabled,int disabledStroke){
        android.graphics.drawable.StateListDrawable states=new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{-android.R.attr.state_enabled},background(disabled,disabledStroke));
        states.addState(new int[]{android.R.attr.state_focused},background(focus,focusStroke));
        states.addState(new int[]{},background(fill,stroke));
        return new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22000000),states,null);
    }
    private void styleButton(Button button){styleButton(button,true);}
    private void styleButton(Button button,boolean primary) {
        button.setTextColor(primary?android.content.res.ColorStateList.valueOf(Color.WHITE):
            new android.content.res.ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled},new int[]{}},new int[]{MUTED,BLUE}));
        button.setTextSize(16);button.setTypeface(android.graphics.Typeface.create("sans-serif-medium",android.graphics.Typeface.NORMAL));button.setAllCaps(false);button.setPadding(dp(12),dp(12),dp(12),dp(12));button.setMinWidth(0);button.setMinimumWidth(0);button.setIncludeFontPadding(false);
        button.setBackground(primary?interactiveBackground(BLUE,0,0xff104dbf,0,0xff677a95,0):
            interactiveBackground(Color.WHITE,0xffc6dcff,0xffeef4fd,BLUE,0xffedf2f8,LINE));
        button.setStateListAnimator(null);button.setMinHeight(dp(52));
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.topMargin=dp(8);params.bottomMargin=dp(12);button.setLayoutParams(params);
    }
    private void addPlatformAddress(LinearLayout root,Button check,int version){
        String blocked=runtime.platformChangeBlock();
        if(!blocked.isEmpty()){
            root.addView(text(blocked,14,MUTED));
            return;
        }
        LinearLayout settings=card(root);label(settings,"平台地址");
        EditText address=new EditText(this);styleInput(address,"请输入 HTTPS 接口地址");
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(runtime.platformOrigin());address.setContentDescription("平台接口地址");settings.addView(address);
        settings.addView(text("仅填写管理员提供的 HTTPS 域名。连接检查通过后才会保存新地址。",14,MUTED));
        Button save=action(settings,"检查并保存地址",()->{},true);
        save.setOnClickListener(v->{
            try{
                String candidate=TerminalEndpointPolicy.requestOrigin(address.getText().toString());
                save.setEnabled(false);check.setEnabled(false);address.setEnabled(false);
                save.setText("正在检查连接…");status.setText("");
                runtime.probePlatform(candidate,(config,error)->{
                    if(destroyed||version!=pageVersion)return;
                    save.setEnabled(true);check.setEnabled(true);address.setEnabled(true);
                    save.setText("检查并保存地址");
                    if(error!=null){
                        address.setError("检查未通过，原地址已保留");
                        address.requestFocus();status.setTextColor(ALERT);status.setText(TerminalMessages.friendly(error));return;
                    }
                    try{
                        runtime.commitProbedPlatform(candidate,config);
                        showLogin();status.setTextColor(SUCCESS);status.setText("连接检查通过，请登录景区账号");
                    }catch(IllegalArgumentException|IllegalStateException blockedNow){address.setError(blockedNow.getMessage());}
                });
            }catch(IllegalArgumentException invalid){address.setError(invalid.getMessage());address.requestFocus();}
        });
    }
    private void showActivation() {
        Runnable parent=syncPage?this::showSyncPage:maintenancePage?this::showMaintenance:this::showAccount;
        showActivation(parent);
    }
    private void showActivation(Runnable parent) {
        LinearLayout root=page("算法授权");activationPage=true;pageBack=parent;deviceNameView=row(root,"设备名称",runtime.deviceName());
        LinearLayout archive=card(root);
        label(archive,"算法硬件指纹（摘要）");
        hardwareFingerprintView = text(hardwareFingerprintText(), 14, INK);
        hardwareFingerprintView.setTextIsSelectable(true);
        archive.addView(hardwareFingerprintView);
        license.refreshHardwareFingerprint();
        label(archive,"授权码备份");
        licenseBackup=text("",15,INK);licenseBackup.setLineSpacing(dp(4),1);archive.addView(licenseBackup);
        licenseRecovery=action(root,"找回原授权",()->{
            if(license.replacing()||license.state().busy())return;
            if(license.state().authorized()||license.replacementPending())license.retryBackup();else license.findOriginal();
            renderActivation(license.state());
        },false);
        activate=action(root,"重试算法授权",()->{
            if(license.replacing()||license.state().authorized()||license.state().busy())return;
            license.tryAutomatic();renderActivation(license.state());
        },false);
        manualActivation=action(root,"输入授权码",this::showManualActivation,true);
        replaceActivation=action(root,"更换激活码",this::showLicenseReplacement,false);
        activationContinue=action(root,"返回上一级",this::onBackPressed,true);
        action(root,"设备诊断",()->showDiagnostics(()->showActivation(parent)),false);
        renderActivation(license.state());
    }
    private void showManualActivation(){
        if(license.state().busy()||license.state().authorized()||license.replacing()||license.replacementPending()||license.canReplace())return;
        EditText code=new EditText(this);styleInput(code,"算法授权码");
        code.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        android.app.AlertDialog dialog=new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this,dialogTheme()))
            .setTitle("算法授权").setView(dialogInput(code)).setNegativeButton("取消",null)
            .setPositiveButton("校验",null).create();
        dialog.setOnShowListener(d->dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                if(license.canReplace()||license.replacing()||license.replacementPending()){
                    dialog.dismiss();renderActivation(license.state());return;
                }
                license.start(code.getText().toString());
                renderActivation(license.state());
                dialog.dismiss();
            }catch(IllegalArgumentException e){
                code.setError(e.getMessage());
                code.requestFocus();
            }
        }));
        dialog.show();
    }
    private boolean replacementAllowed(){
        if(!activationPage||!foreground||destroyed||isFinishing())return false;
        if(!runtime.hasSession()||runtime.currentSessionId().isEmpty()||runtime.loginExpired()||runtime.exitingSession()||runtime.accountRequiresExit()){
            Toast.makeText(this,"请先确认本机账号已正常登录",Toast.LENGTH_LONG).show();return false;
        }
        if(baiduSettingsOpen||busy.get()||license.state().busy()||license.replacing()||license.replacementPending()||!license.canReplace()){
            renderActivation(license.state());
            Toast.makeText(this,"授权状态已变化，请核对后再操作",Toast.LENGTH_LONG).show();return false;
        }
        return true;
    }
    private void showLicenseReplacement(){
        if(replacementDialog!=null||!replacementAllowed())return;
        final int version=pageVersion;
        final String session=runtime.currentSessionId(),origin=runtime.platformOrigin();
        LinearLayout form=new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);form.setPadding(dp(20),dp(12),dp(20),0);
        ScrollView scroll=new ScrollView(this);scroll.addView(form);
        form.addView(text("本机  "+runtime.deviceName(),16,INK));
        TextView notice=text("换码期间暂停核验。请确认新码用于本机，校验通过后将更新后台备份。",15,MUTED);
        notice.setPadding(0,dp(6),0,dp(12));form.addView(notice);
        EditText code=new EditText(this);styleInput(code,"新激活码（4 组，每组 4 位）");
        code.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        code.setSaveEnabled(false);form.addView(code);
        android.widget.CheckBox reveal=new android.widget.CheckBox(this);reveal.setText("显示新激活码");
        reveal.setOnCheckedChangeListener((v,show)->{
            code.setTransformationMethod(show?null:PasswordTransformationMethod.getInstance());
            code.setSelection(code.length());
        });
        form.addView(reveal);
        TextView help=text("请在后台设备列表为本机生成一次性维护码，10 分钟内有效。",14,MUTED);
        help.setPadding(0,dp(8),0,dp(8));form.addView(help);
        EditText password=new EditText(this);styleInput(password,"本机一次性维护码");
        password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);form.addView(password);
        android.widget.CheckBox global=new android.widget.CheckBox(this);global.setText("使用全平台维护密码");
        global.setOnCheckedChangeListener((v,checked)->{
            password.setText("");password.setHint(checked?"全平台维护密码":"本机一次性维护码");
            help.setText(checked?"请输入后台设置的全平台维护密码。":"请在后台设备列表为本机生成一次性维护码，10 分钟内有效。");
        });
        form.addView(global);
        if(Build.VERSION.SDK_INT>=26)form.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        android.app.AlertDialog dialog=new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this,dialogTheme()))
            .setTitle("更换激活码").setView(scroll).setNegativeButton("取消",null).setPositiveButton("验证并更换",null).create();
        replacementDialog=dialog;
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d->{
            if(replacementDialog==dialog)replacementDialog=null;
            password.setText("");code.setText("");
        });
        dialog.setOnShowListener(d->{
            Button submit=dialog.getButton(-1);
            submit.setOnClickListener(v->{
                if(!submit.isEnabled()||replacementDialog!=dialog||!dialog.isShowing())return;
                if(version!=pageVersion||!session.equals(runtime.currentSessionId())||!origin.equals(runtime.platformOrigin())||!replacementAllowed()){
                    dialog.dismiss();return;
                }
                final String next;
                try{next=TerminalActivationGate.normalizeCode(code.getText().toString());}
                catch(IllegalArgumentException invalid){code.setError(invalid.getMessage());code.requestFocus();return;}
                final String secret=password.getText().toString();
                final boolean useGlobal=global.isChecked();
                if(secret.isEmpty()){
                    password.setError(useGlobal?"请输入全平台维护密码":"请输入本机一次性维护码");password.requestFocus();return;
                }
                submit.setEnabled(false);submit.setText("验证中…");
                reveal.setChecked(false);password.setText("");
                for(android.view.View field:new android.view.View[]{code,password,global,reveal})field.setEnabled(false);
                adminWorker.execute(()->{
                    String result=null,failure=null;
                    try{result=unlockMaintenance(origin,useGlobal,secret,next);}
                    catch(Exception error){failure=error.getMessage()==null?"维护权限验证失败":error.getMessage();}
                    final String proof=result,problem=failure;
                    main.post(()->{
                        if(destroyed||replacementDialog!=dialog||!dialog.isShowing())return;
                        if(version!=pageVersion||!session.equals(runtime.currentSessionId())||!origin.equals(runtime.platformOrigin())||!replacementAllowed()){
                            dialog.dismiss();return;
                        }
                        if(problem!=null){
                            for(android.view.View field:new android.view.View[]{code,password,global,reveal})field.setEnabled(true);
                            submit.setEnabled(true);submit.setText("验证并更换");
                            password.setError(problem);password.requestFocus();return;
                        }
                        dialog.dismiss();
                        try{
                            if(!license.replace(next,proof))Toast.makeText(this,"未提交换码，请核对授权状态后重试",Toast.LENGTH_LONG).show();
                        }catch(IllegalArgumentException invalid){
                            Toast.makeText(this,invalid.getMessage(),Toast.LENGTH_LONG).show();
                        }
                        renderActivation(license.state());
                    });
                });
            });
        });
        dialog.show();
    }
    private void updateLicenseBackup(){
        if(licenseBackup==null)return;
        String summary=license.backupStatus();
        if(summary.isEmpty())summary=license.lookingUp()?"正在查找本机原授权…":license.recoveryMessage();
        if(summary.isEmpty())summary="首次激活成功后自动备份。重装时登录原景区账号，系统会尝试找回原码。";
        licenseBackup.setText(summary);
    }
    private String hardwareFingerprintText() {
        String fingerprint = license.hardwareFingerprintSummary();
        return fingerprint.isEmpty() ? "暂未读取" : fingerprint;
    }

    private void renderActivation(TerminalActivationGate.State state){
        if(!activationPage)return;
        if (hardwareFingerprintView != null) {
            String fingerprint = hardwareFingerprintText();
            if (!fingerprint.contentEquals(hardwareFingerprintView.getText())) {
                hardwareFingerprintView.setText(fingerprint);
            }
        }
        updateLicenseBackup();
        boolean replacing=license.replacing(),pending=license.replacementPending();
        boolean canReplace=license.canReplace(),processing=state.busy()||replacing||license.waitingForOnline();
        boolean retry=(state.authorized()||pending)&&license.canRetryBackup();
        boolean initial=!state.authorized()&&!pending&&!replacing;
        licenseRecovery.setText(state.authorized()||pending?"重试备份":"找回原授权");
        licenseRecovery.setEnabled(!processing&&runtime.hasSession());
        licenseRecovery.setVisibility(retry||initial&&!processing?android.view.View.VISIBLE:android.view.View.GONE);
        activationContinue.setVisibility(state.authorized()&&!replacing?android.view.View.VISIBLE:android.view.View.GONE);
        // A pending replacement can survive a restart. Verify its local file
        // before retrying the backup, without recovering or entering a code.
        activate.setText(pending?"重试本机授权校验":"重试算法授权");
        activate.setEnabled(!processing);
        activate.setVisibility(!state.authorized()&&!replacing?android.view.View.VISIBLE:android.view.View.GONE);
        manualActivation.setEnabled(!processing);
        manualActivation.setVisibility(initial&&!canReplace&&!license.waitingForOnline()?android.view.View.VISIBLE:android.view.View.GONE);
        replaceActivation.setVisibility(canReplace&&!pending&&!replacing?android.view.View.VISIBLE:android.view.View.GONE);
        replaceActivation.setEnabled(!processing&&runtime.hasSession());
        String message;
        switch(state.phase){
            case "PREPARING":message=license.lookingUp()?"正在核对本机授权…":"正在初始化算法设备指纹（尝试 "+state.attempts+" / "+TerminalActivationGate.MAX_FINGERPRINT_ATTEMPTS+"），请稍候";break;
            case "VERIFYING":message="正在校验算法授权…";break;
            case "SLOW":message="正在复查本机授权，请保持联网，无需重复操作。";break;
            case "FAILED":message=state.error==1005&&!license.recoveryMessage().isEmpty()?"请核对本机授权":TerminalActivationGate.describe(state.error);break;
            case "AUTHORIZED":message=("找回原授权".equals(license.authorizationSource())?"原授权已找回，算法校验通过":"算法授权已通过")+(license.persistenceWarning().isEmpty()?"":"\n"+license.persistenceWarning());break;
            default:message="算法授权未就绪";
        }
        String replacement=license.replacementStatus();
        if(!replacement.isEmpty())message=replacement;
        else if(replacing)message="正在更换本机激活码，请保持联网";
        else if(pending)message="新激活码尚未完成后台备份，请保持联网";
        status.setText(message);
    }
    private String authorizationStatus(TerminalActivationGate.State state){
        if(state.authorized())return "已授权";
        if("SLOW".equals(state.phase)||TerminalActivationGate.transientFailure(state.error))return "自动复查中";
        return state.busy()?"校验中":"未就绪";
    }
    private String libraryStatus(TerminalActivationGate.State state){
        if(!state.authorized())return "待授权";
        if(runtime.libraryFailed())return "加载失败";
        return runtime.libraryReady()?"已就绪":"准备中";
    }
    private void refreshAlgorithmStatus(TerminalActivationGate.State state){
        if(homeChips!=null){
            homeChips[0].setText(authorizationStatus(state));homeChips[2].setText(libraryStatus(state));
            homeChips[0].setTextColor(state.authorized()?SUCCESS:INK);
            homeIcons[0].setSymbol(state.authorized()?"check":"lock",state.authorized()?0xff00a870:ALERT);
            homeIcons[2].setSymbol("sdk",runtime.libraryFailed()?ALERT:BLUE);
        }
        if(maintenanceAuthorization!=null){
            maintenanceAuthorization.setText("算法授权："+authorizationStatus(state));
            maintenanceAuthorization.setTextColor(state.authorized()?SUCCESS:MUTED);
        }
    }
    @Override public void changed(TerminalActivationGate.State state){
        if(destroyed)return;authorized=state.authorized();
        checkingAuthorization=state.busy()&&!"SLOW".equals(state.phase);
        updateLicenseBackup();renderActivation(state);
        refreshAlgorithmStatus(state);
        if(syncPage)updateSync();
        if(accountPage&&startButton!=null)startButton.setText(homeAction());
        progressPendingStart();
    }
    private boolean loginAllowed(){
        return runtime.sessionRestoreBlock().isEmpty()&&!loginSubmitted&&!runtime.signingIn();
    }
    private boolean resumeRestoredAccount(){
        if(!loginPage||!foreground||!loginAllowed()||!runtime.hasSession())return false;
        showAccount();
        return true;
    }
    private void showLogin(){showLogin("",false);}
    private void showLogin(String suggestedUser,boolean changed){
        setupLocked=false;
        LinearLayout root=page("登录");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        loginPage=true;deviceSummary(root,false);int version=pageVersion;
        String restoring=runtime.sessionRestoreBlock();
        loginRestoreMessage=restoring;
        status.setText(!restoring.isEmpty()?restoring:runtime.signingIn()?"正在验证景区账号，请稍候":"");
        LinearLayout form=card(root);
        EditText user=new EditText(this);styleInput(user,"请输入工作人员账号");addInputLabel(form,"person","工作人员账号",user);form.addView(user);
        PasswordInput entry=new PasswordInput(form,"登录密码","请输入密码",true);
        EditText password=entry.field;
        user.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        user.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        user.setText(suggestedUser);user.setSelection(user.length());
        if(changed){status.setTextColor(SUCCESS);status.setText("密码已修改，请用新密码登录");}
        root.removeView(status);form.addView(status,new LinearLayout.LayoutParams(-1,-2));
        Button login=action(form,"登录",()->{},true);loginButton=login;login.setEnabled(loginAllowed());
        Button modify=action(form,"修改密码",()->{
            if(!loginAllowed()||runtime.hasSession()){status.setTextColor(ALERT);status.setText("请先完成原账号同步退出，再修改密码");return;}
            password.setText("");
            showChangePassword(user.getText().toString().trim());
        },false);
        password.setOnEditorActionListener((field,id,event)->{
            if(id!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE)return false;
            if(login.isEnabled())login.performClick();return true;
        });
        login.setOnClickListener(v->{
            if(!loginAllowed())return;
            String name=user.getText().toString().trim(),secret=password.getText().toString();
            status.setTextColor(ALERT);
            if(name.isEmpty()||secret.isEmpty()){
                EditText missing=name.isEmpty()?user:password;
                String prompt=name.isEmpty()?"请输入工作人员账号":"请输入密码";
                status.setText(prompt);missing.requestFocus();return;
            }
            loginSubmitted=true;login.setEnabled(false);login.setText("正在登录…");status.setText("");
            user.setEnabled(false);entry.enable(false);modify.setEnabled(false);
            final String origin=runtime.platformOrigin();
            TerminalRuntime.Done finished=error->{
                if(destroyed||version!=pageVersion)return;
                loginSubmitted=false;
                if(error!=null){
                    login.setEnabled(loginAllowed());login.setText("登录");
                    user.setEnabled(true);entry.enable(true);modify.setEnabled(true);
                    status.setTextColor(ALERT);status.setText(TerminalMessages.recoveryGuidance(error));
                    if(runtime.platformReachable())password.requestFocus();
                    return;
                }
                password.setText("");if(runtime.hasSession())showAccount();else showLogin();
            };
            if(runtime.platformReachable()||runtime.hasSession()){
                runtime.login(origin,name,secret,finished);
                return;
            }
            // Never replay a login. Only this explicit tap may submit credentials
            // after the public configuration check returns to the same page.
            final long active=accessEpoch;
            login.setText("正在连接…");
            runtime.checkAppConfig(error->{
                if(destroyed||version!=pageVersion)return;
                if(!foreground||isFinishing()||active!=accessEpoch||runtime.hasSession()||!origin.equals(runtime.platformOrigin())){
                    finished.done("连接状态已变化，请重新点击登录");return;
                }
                if(error!=null||!runtime.platformReachable()){
                    finished.done("暂时连不上平台，请检查网络后再点登录");return;
                }
                login.setText("正在登录…");
                runtime.login(origin,name,password.getText().toString(),finished);
            });
        });
        if(restoring.isEmpty()&&runtime.hasSession()){status.setText("原会话尚未退出，只能重新验证原账号");action(root,"返回原账号同步",this::showAccount,false);}
        startConnectionCheck();
    }
    private final class PasswordInput {
        final EditText field=new EditText(TerminalEntryActivity.this);
        final TextView toggle=text("显示",15,BLUE);
        PasswordInput(LinearLayout form,String label,String hint,boolean last){
            styleInput(field,hint);
            field.setSaveEnabled(false);
            if(Build.VERSION.SDK_INT>=26)field.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
            field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
            field.setImeOptions(last?android.view.inputmethod.EditorInfo.IME_ACTION_DONE:android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
            field.setPadding(dp(14),dp(12),dp(72),dp(12));
            addInputLabel(form,"lock",label,field);
            FrameLayout box=new FrameLayout(TerminalEntryActivity.this);
            box.setMinimumHeight(dp(52));
            LinearLayout.LayoutParams layout=new LinearLayout.LayoutParams(-1,-2);
            layout.bottomMargin=dp(14);
            form.addView(box,layout);
            box.addView(field,new FrameLayout.LayoutParams(-1,-2));
            toggle.setGravity(Gravity.CENTER);
            describeAction(toggle,"显示"+label);
            toggle.setBackground(interactiveBackground(Color.TRANSPARENT,0,0xffeef4fd,BLUE));
            box.addView(toggle,new FrameLayout.LayoutParams(dp(68),-1,Gravity.RIGHT));
            toggle.setOnClickListener(v->{
                boolean hidden=field.getTransformationMethod()!=null;
                field.setTransformationMethod(hidden?null:PasswordTransformationMethod.getInstance());
                toggle.setText(hidden?"隐藏":"显示");
                toggle.setContentDescription((hidden?"隐藏":"显示")+label);
                field.setSelection(field.length());
            });
        }
        void enable(boolean enabled){field.setEnabled(enabled);toggle.setEnabled(enabled);}
    }
    private void showChangePassword(String account){
        LinearLayout root=page("修改密码",false);
        final int version=pageVersion;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout form=card(root);
        EditText user=new EditText(this);
        styleInput(user,"请输入工作人员账号");
        user.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        user.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        user.setText(account);user.setSelection(user.length());
        addInputLabel(form,"person","工作人员账号",user);form.addView(user);
        PasswordInput current=new PasswordInput(form,"原密码","请输入原密码",false);
        PasswordInput next=new PasswordInput(form,"新密码","请输入 6 至 20 个字符",false);
        PasswordInput repeat=new PasswordInput(form,"确认新密码","请再次输入新密码",true);
        TextView note=text("修改后，使用此账号的设备需要用新密码重新验证。忘记原密码请联系管理员重置。",15,MUTED);
        note.setPadding(0,0,0,dp(10));form.addView(note);
        root.removeView(status);form.addView(status);
        Button submit=action(form,"确认修改",()->{},true);
        pageBack=()->{
            if(!submit.isEnabled()){status.setText("正在修改密码，请稍候");return;}
            showLogin(user.getText().toString().trim(),false);
        };
        submit.setOnClickListener(v->{
            if(!submit.isEnabled()||version!=pageVersion)return;
            String name=user.getText().toString().trim();
            String old=current.field.getText().toString(),fresh=next.field.getText().toString();
            String invalid=TerminalPassword.validate(name,old,fresh,repeat.field.getText().toString());
            status.setTextColor(ALERT);
            if(invalid!=null){status.setText(invalid);return;}
            status.setText("");submit.setEnabled(false);submit.setText("正在修改…");
            user.setEnabled(false);current.enable(false);next.enable(false);repeat.enable(false);
            runtime.changePassword(name,old,fresh,error->{
                if(destroyed||version!=pageVersion)return;
                if(error!=null){
                    submit.setEnabled(true);submit.setText("确认修改");
                    user.setEnabled(true);current.enable(true);next.enable(true);repeat.enable(true);
                    status.setText(error);return;
                }
                current.field.setText("");next.field.setText("");repeat.field.setText("");
                showLogin(name,true);
            });
        });
        repeat.field.setOnEditorActionListener((field,id,event)->{
            if(id!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE)return false;
            if(submit.isEnabled())submit.performClick();
            return true;
        });
    }
    private void showAccount(){
        if(!runtime.hasSession()){showLogin();return;}
        if(requireSetup())return;
        LinearLayout root=page("一卡通核验端");accountPage=true;
        LinearLayout state=card(root),chips=new LinearLayout(this);
        state.setPadding(dp(12),dp(12),dp(12),dp(12));
        TerminalActivationGate.State authorization=license.state();
        String[] labels={"算法授权","平台","人员库"};
        String[] statusValues={authorizationStatus(authorization),connectionLabel(),libraryStatus(authorization)};
        String[] icons={"check","wifi","sdk"};
        homeChips=new TextView[3];homeIcons=new TerminalIconView[3];
        for(int i=0;i<labels.length;i++){
            LinearLayout cell=new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(android.view.Gravity.CENTER);
            cell.setPadding(dp(4),0,dp(4),0);
            homeIcons[i]=new TerminalIconView(this,icons[i],BLUE);
            cell.addView(homeIcons[i],new LinearLayout.LayoutParams(dp(22),dp(22)));
            TextView value=text(statusValues[i],16,i==0&&authorized?SUCCESS:INK);
            value.setGravity(android.view.Gravity.CENTER);
            value.setTypeface(null,android.graphics.Typeface.BOLD);
            value.setPadding(0,dp(5),0,0);
            homeChips[i]=value;
            cell.addView(value);
            homeIcons[i].setContentDescription(labels[i]);
            chips.addView(cell,new LinearLayout.LayoutParams(0,-2,1));
        }
        state.addView(chips);
        refreshAlgorithmStatus(authorization);

        LinearLayout workspace=card(root);
        workspace.setPadding(dp(12),dp(12),dp(12),dp(4));
        FrameLayout hero=new FrameLayout(this);
        hero.setBackgroundColor(0xff172b46);
        round(hero,12);
        int width=getResources().getConfiguration().screenWidthDp;
        int previewHeight=Math.max(150,Math.min(222,Math.round((width-56)*.55f)));
        workspace.addView(hero,new LinearLayout.LayoutParams(-1,dp(previewHeight)));
        TextureView preview=new TextureView(this);
        hero.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        hero.addView(new TerminalFaceGuide(this,false),new FrameLayout.LayoutParams(-1,-1));
        boolean supportsRecognition=runtime.recognitionNetworkBlock().isEmpty();
        TextView guide=text(!supportsRecognition?"此设备暂不支持联网核验":cameraAllowed()?"相机预览":"开始核验后可授权相机",15,Color.WHITE);
        previewGuide=guide;
        guide.setGravity(android.view.Gravity.CENTER);
        guide.setPadding(dp(8),dp(7),dp(8),dp(7));
        guide.setBackground(background(0xd1253345,0));
        FrameLayout.LayoutParams previewLabel=new FrameLayout.LayoutParams(-2,-2,android.view.Gravity.BOTTOM|android.view.Gravity.CENTER_HORIZONTAL);
        previewLabel.setMargins(dp(12),0,dp(12),dp(10));
        hero.addView(guide,previewLabel);
        camera=new TerminalCamera(this,runtime,preview,currentLens,error->{lastCameraError=error;guide.setText(error);});
        if(supportsRecognition&&cameraAllowed())camera.preview();
        startButton=action(workspace,homeAction(),()->{
            if(pendingStart!=null){cancelPendingStart();return;}
            if(!runtime.requiredUpdateVersion().isEmpty()){showAppUpdate();return;}
            if(runtime.loginExpired()&&!runtime.exitingSession()){showReauthentication();return;}
            if(runtime.hasReview()){showRecoveryReview();return;}
            if(runtime.accountRequiresExit()){showMaintenance();return;}
            if(!runtime.recognitionNetworkBlock().isEmpty()){showDiagnostics();return;}
            if(!authorized&&checkingAuthorization){waitForStart(null);return;}
            if(!authorized){showActivation();return;}
            if(!runtime.canStartScan()){waitForStart(null);return;}
            if(cameraAllowed())showScan();else requestCamera(true);
        },true);
        LinearLayout metrics=card(root);
        TextView scope=summaryHeader(metrics,"当前账号入园概况","加载中…");
        TextView[] values=TerminalAdmissionView.addTotals(metrics);
        LinearLayout summary=card(root);label(summary,"最近核验记录");
        LinearLayout recent=new LinearLayout(this);recent.setOrientation(LinearLayout.VERTICAL);summary.addView(recent);
        recent.addView(text("正在读取记录…",15,MUTED));
        menu(summary,"查看全部核验记录",this::showLocalRecords);
        final int version=pageVersion;
        refreshHomeStatistics=new Runnable(){
            private boolean loading,reading;
            private String displayedScope="",wantedKey="",recentKey="";
            private long nextRead;
            private void schedule(){
                main.removeCallbacks(this);main.postDelayed(this,16000);
            }
            private void refreshRecent(String requestScope,String key){
                wantedKey=key;
                long started=SystemClock.elapsedRealtime();
                if(reading||(key.equals(recentKey)&&started<nextRead))return;
                reading=true;
                runtime.recentRecords((data,error)->{
                    reading=false;
                    if(destroyed||pageVersion!=version||!foreground||!key.equals(wantedKey)
                            ||!requestScope.equals(runtime.recordScope()))return;
                    recent.removeAllViews();
                    JSONArray rows=data==null?null:data.optJSONArray("items");
                    if(error!=null||rows==null){
                        recentKey="";
                        recent.addView(text("暂时无法读取记录，稍后自动重试",15,ALERT));return;
                    }
                    boolean pending=false;
                    if(rows.length()==0)recent.addView(text("今日暂无平台核验记录",15,MUTED));
                    else for(int i=0;i<Math.min(3,rows.length());i++){
                        JSONObject item=rows.optJSONObject(i);
                        if(item==null)continue;
                        if(item.has("confirmed")&&!item.optBoolean("confirmed"))pending=true;
                        recordRow(recent,item);
                    }
                    // Another device can confirm a row without changing today's totals.
                    // Use the next ordinary poll while pending, never a separate timer.
                    recentKey=key;nextRead=pending?started+15000:SystemClock.elapsedRealtime()+120000;
                });
            }
            public void run(){
                if(destroyed||pageVersion!=version||!foreground||loading)return;
                String requestScope=runtime.recordScope();
                if(!requestScope.equals(displayedScope)||requestScope.isEmpty()){
                    displayedScope=requestScope;recentKey=wantedKey="";
                    for(TextView value:values)value.setText("—");
                    scope.setText(requestScope.isEmpty()?"请先登录":"加载中…");
                    recent.removeAllViews();
                    recent.addView(text(requestScope.isEmpty()?"登录后可查看记录":"正在读取记录…",15,MUTED));
                }
                if(requestScope.isEmpty()){schedule();return;}
                loading=true;
                runtime.today((data,error)->{
                    loading=false;
                    if(destroyed||pageVersion!=version||!foreground)return;
                    // The first heartbeat may finish while the cold-start summary
                    // is in flight. Drop it and promptly read the verified scope.
                    if(!requestScope.equals(runtime.recordScope())){
                        main.removeCallbacks(this);
                        main.postDelayed(this,250);
                        return;
                    }
                    schedule();
                    JSONObject counts=data==null?null:data.optJSONObject("counts");
                    if(error!=null||!TerminalAdmissionView.valid(counts)){
                        for(TextView value:values)value.setText("—");
                        scope.setText(error!=null?"统计暂不可用":"请更新平台");
                        recent.removeAllViews();recent.addView(text("记录暂未刷新，可点击下方查看全部",15,MUTED));recentKey=wantedKey="";
                    }else{
                        String date=data.optString("date",runtime.platformDay());
                        TerminalAdmissionView.bind(values,counts);
                        // A rejection can change the recent rows without changing either admission measure.
                        String key=requestScope+"\n"+date+"/"+counts.optLong("total")+"/"+counts.optLong("settlement")+"/"+counts.optLong("passed");
                        scope.setText(date);refreshRecent(requestScope,key);
                    }
                });
            }
        };if(foreground)refreshHomeStatistics.run();
    }
    private void setScanState(ScanState state){
        if(scanStartupTimeout!=null){main.removeCallbacks(scanStartupTimeout);scanStartupTimeout=null;}
        scanState=state;
        refreshScanIndicator();
        if(state!=ScanState.RUNNING){
            precheckVisible=false;
            clearContinuousFeedback();
            if(resultView!=null)resultView.setTextColor(INK);
        }
        if(state!=ScanState.RUNNING&&liveBanner!=null&&voicePlayer.busy())stopSpeech();
        updateRescanButton();
        if(!scanPage||startButton==null)return;
        startButton.setText(state==ScanState.RUNNING?"暂停核验":state==ScanState.STARTING?"正在启动相机…":"开始核验");
        startButton.setEnabled(state==ScanState.RUNNING||(state!=ScanState.STARTING&&runtime.canStartScan()));
    }
    private void showScan(){
        showScan(runtime.verifyModes().forStart(resultPage&&scanMode==VerifyMode.SINGLE));
    }
    private void dismissModeDialog(){
        if(modeDialog!=null){modeDialog.dismiss();modeDialog=null;}
    }
    private void chooseVerifyMode(){
        if(modeDialog!=null&&modeDialog.isShowing())return;
        final int owner=pageVersion;
        final String session=runtime.currentSessionId();
        final long network=runtime.startNetworkGeneration();
        LinearLayout options=new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setPadding(dp(20),dp(16),dp(20),0);
        ScrollView scroll=new ScrollView(this);
        scroll.addView(options);
        android.app.AlertDialog dialog=new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this,dialogTheme()))
            .setTitle("选择核验模式").setView(scroll).setNegativeButton("取消",null).create();
        for(VerifyMode mode:new VerifyMode[]{VerifyMode.SINGLE,VerifyMode.CONTINUOUS}){
            boolean continuous=mode==VerifyMode.CONTINUOUS;
            String title=continuous?"连续核验":"单次核验";
            String hint=continuous?"换人后自动核验，适合排队入园":"每次查看结果，点「继续核验」再刷脸";
            LinearLayout row=card(options);
            row.setOrientation(LinearLayout.HORIZONTAL);row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(interactiveBackground(Color.WHITE,LINE,0xffeef4fd,BLUE));
            row.addView(new TerminalIconView(this,continuous?"scan":"person",BLUE),new LinearLayout.LayoutParams(dp(28),dp(28)));
            LinearLayout copy=new LinearLayout(this);copy.setOrientation(LinearLayout.VERTICAL);
            copy.setPadding(dp(12),0,0,0);
            TextView name=text(title,19,INK);name.setTypeface(null,android.graphics.Typeface.BOLD);copy.addView(name);
            TextView detail=text(hint,15,MUTED);detail.setPadding(0,dp(5),0,0);copy.addView(detail);
            row.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
            describeAction(row,title+"，"+hint);
            row.setOnClickListener(v->{
                if(destroyed||!foreground||owner!=pageVersion||modeDialog!=dialog)return;
                dismissModeDialog();
                if(!session.equals(runtime.currentSessionId())||network!=runtime.startNetworkGeneration())return;
                showScan(mode);
            });
        }
        dialog.setOnDismissListener(d->{if(modeDialog==dialog)modeDialog=null;});
        modeDialog=dialog;
        dialog.show();
    }
    private void showScan(VerifyMode requested){
        if(destroyed||!foreground)return;
        if(!runtime.requiredUpdateVersion().isEmpty()){showAppUpdate();return;}
        if(runtime.loginExpired()&&!runtime.exitingSession()){showReauthentication();return;}
        if(runtime.hasReview()){showRecoveryReview();return;}
        if(runtime.accountRequiresExit()){showMaintenance();return;}
        if(requireSetup())return;
        if(!runtime.canStartScan()){waitForStart(requested);return;}
        VerifyMode allowed=runtime.verifyModes();
        if(allowed==VerifyMode.CHOOSE&&requested==VerifyMode.CHOOSE){chooseVerifyMode();return;}
        if(!allowed.allows(requested)){
            Toast.makeText(this,"平台已调整核验模式，请返回首页重新开始",Toast.LENGTH_LONG).show();
            if(!accountPage)showAccount();
            return;
        }
        scanMode=requested;
        boolean continuous=scanMode==VerifyMode.CONTINUOUS;
        LinearLayout content=page(continuous?"连续核验":"人脸核验",false);
        scanPage=true;
        // Do not put an optional update or announcement dialog over live results.
        appNotice.setVisibility(android.view.View.GONE);
        appNotice.setOnClickListener(null);
        final int scanVersion=pageVersion;
        int width=getResources().getConfiguration().screenWidthDp,height=getResources().getConfiguration().screenHeightDp;
        boolean twoColumns=width>=680&&width>height;
        LinearLayout body=new LinearLayout(this);body.setOrientation(twoColumns?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);LinearLayout.LayoutParams bodyLp=new LinearLayout.LayoutParams(-1,-2);bodyLp.topMargin=dp(8);content.addView(body,bodyLp);
        FrameLayout frame=new FrameLayout(this);frame.setBackgroundColor(0xff24384b);frame.setMinimumHeight(dp(240));round(frame,16);
        int previewHeight=twoColumns?Math.max(240,Math.min(420,height-148)):Math.max(210,Math.min(360,Math.round(width*.78f)));
        LinearLayout.LayoutParams previewLp=twoColumns?new LinearLayout.LayoutParams(0,dp(previewHeight),1):new LinearLayout.LayoutParams(-1,dp(previewHeight));
        if(twoColumns)previewLp.rightMargin=dp(16);body.addView(frame,previewLp);
        cameraPreview=new TextureView(this);frame.addView(cameraPreview,new FrameLayout.LayoutParams(-1,-1));frame.addView(new TerminalFaceGuide(this,true),new FrameLayout.LayoutParams(-1,-1));
        if(continuous){
            addLiveBanner(frame);
            scanIndicator=text("正在准备相机",15,Color.WHITE);
            scanIndicator.setTypeface(null,android.graphics.Typeface.BOLD);
            scanIndicator.setGravity(Gravity.CENTER);
            scanIndicator.setPadding(dp(10),dp(7),dp(10),dp(7));
            scanIndicator.setBackgroundColor(0xdd142a44);
            frame.addView(scanIndicator,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
        }
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);LinearLayout.LayoutParams panelLp=twoColumns?new LinearLayout.LayoutParams(dp(280),-2):new LinearLayout.LayoutParams(-1,-2);if(!twoColumns)panelLp.topMargin=dp(16);body.addView(panel,panelLp);
        LinearLayout information=card(panel);
        TextView scenic=text(runtime.uiProfile().optString("scenicName","等待景区信息"),13,MUTED);
        scenic.setPadding(0,0,0,dp(8));
        Button options;
        if(continuous){
            LinearLayout heading=new LinearLayout(this);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.addView(scenic,new LinearLayout.LayoutParams(0,-2,1));
            options=action(heading,"更多操作",()->{},false);
            options.setBackground(interactiveBackground(Color.TRANSPARENT,0,0xffeef4fd,BLUE));
            options.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
            information.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        }else{
            information.addView(scenic);
            options=null;
        }
        resultView=text("正在启动相机",continuous?23:20,INK);
        resultView.setTypeface(null,android.graphics.Typeface.BOLD);
        resultView.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        information.addView(resultView,new LinearLayout.LayoutParams(-1,-2));
        diagnosticView=text("请保持面部无遮挡",continuous?18:16,INK);
        diagnosticView.setPadding(0,dp(8),0,0);
        diagnosticView.setMinHeight(dp(44));
        information.addView(diagnosticView,new LinearLayout.LayoutParams(-1,-2));
        Button[] controls=pageActionPair("开始核验",continuous?"重新核验":"更多操作",()->{
            if(scanState==ScanState.RUNNING){
                if(camera!=null)camera.stop();
                runtime.pauseCamera();setScanState(ScanState.PAUSED);
                resultView.setText("核验已暂停");
                diagnosticView.setText("点击开始核验后继续");
            }else startScanning();
        },()->{if(continuous)rescanCurrent();},true);
        startButton=controls[0];
        if(continuous){
            rescanButton=controls[1];
            rescanButton.setText("同一人重扫");
            if(!compact()){
                LinearLayout.LayoutParams second=(LinearLayout.LayoutParams)rescanButton.getLayoutParams();
                second.weight=2;
                rescanButton.setLayoutParams(second);
            }
        }
        final Button more=continuous?options:controls[1];
        more.setOnClickListener(v->{
            if(camera==null)return;
            android.widget.PopupMenu menu=new android.widget.PopupMenu(this,more);
            menu.getMenu().add("切换摄像头（当前"+camera.lensName()+"）").setOnMenuItemClickListener(item->{
                boolean resume=scanState==ScanState.RUNNING;
                if(camera.selectOtherLens()){
                    setScanState(ScanState.PAUSED);
                    resultView.setText("已切换至"+camera.lensName()+"摄像头");
                    diagnosticView.setText(resume?"正在恢复核验，请正对镜头":"点击开始核验后使用当前镜头");
                    if(resume)startScanning();
                }
                return true;
            });
            boolean sound=localVoice();
            menu.getMenu().add(sound?"关闭本机播报":"开启本机播报").setOnMenuItemClickListener(item->{
                getSharedPreferences("terminal_audio",MODE_PRIVATE).edit().putBoolean("enabled",!sound).apply();
                if(sound)stopSpeech();
                return true;
            });
            if(!continuous)menu.getMenu().add("重新识别当前人员").setEnabled(runtime.ready()).setOnMenuItemClickListener(item->{
                if(!runtime.ready())return true;
                if(scanState!=ScanState.RUNNING&&scanState!=ScanState.STARTING)startScanning();
                if(scanState==ScanState.RUNNING||scanState==ScanState.STARTING)runtime.nextAttempt();
                return true;
            });
            menu.show();
        });
        camera=new TerminalCamera(this,runtime,cameraPreview,currentLens,error->{
            if(destroyed||scanVersion!=pageVersion||!scanPage)return;
            lastCameraError=error;diagnosticView.setText(error);resultView.setText("相机未能启动，核验已暂停");setScanState(ScanState.ERROR);
        });
        camera.setStateListener(running->{
            if(destroyed||scanVersion!=pageVersion||!scanPage)return;
            if(running){
                if(!foreground||scanState!=ScanState.STARTING)return;
                setScanState(ScanState.RUNNING);
                if(scanOwnerChanged()||!runtime.canStartScan()){updateScanReadiness(lastState,runtime.ready());return;}
                renderScanPrompt(runtime.preparingScan());
            }else if(scanState==ScanState.RUNNING||scanState==ScanState.STARTING){
                setScanState(ScanState.PAUSED);resultView.setText("相机画面已停止，核验已暂停");diagnosticView.setText("点击开始核验重新打开相机；若仍无画面，请返回设备诊断检查权限和相机占用。");
            }
        });
        addSupport(content);
        startScanning(true);
    }
    private void addLiveBanner(FrameLayout frame){
        liveBanner=new LinearLayout(this);
        liveBanner.setGravity(Gravity.CENTER);
        liveBanner.setPadding(dp(12),dp(12),dp(12),dp(12));
        liveBanner.setVisibility(android.view.View.GONE);
        liveIcon=new TerminalIconView(this,"check",Color.WHITE);
        liveBanner.addView(liveIcon,new LinearLayout.LayoutParams(dp(32),dp(32)));
        liveTitle=text("",26,Color.WHITE);
        liveTitle.setTypeface(null,android.graphics.Typeface.BOLD);
        liveTitle.setPadding(dp(10),0,0,0);
        liveTitle.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE);
        liveBanner.addView(liveTitle,new LinearLayout.LayoutParams(-2,-2));
        frame.addView(liveBanner,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
    }
    @Override public boolean canPromptRepeat(boolean returning){
        return foreground&&scanPage&&scanMode==VerifyMode.CONTINUOUS&&scanState==ScanState.RUNNING
            &&!waitingForLiveReceipt&&runtime.ready()&&(returning||(clearLiveResult==null&&!voicePlayer.busy()));
    }
    private void refreshScanIndicator(){
        if(scanIndicator==null||!scanPage)return;
        String text;
        int color=0xdd142a44;
        if(scanState==ScanState.STARTING)text="正在启动相机";
        else if(scanState!=ScanState.RUNNING){
            text="已暂停 · 暂不可核验";
            color=0xff8c3a0b;
        }else if(runtime.waitingForDecision()||waitingForLiveReceipt){
            text="正在确认 · 暂勿换人";
            color=0xff834508;
        }else if(runtime.preparingScan()){
            text="人脸预检中 · 暂勿放行";
            color=0xff834508;
        }else if(!runtime.ready()){
            text="等待平台确认";
        }else{
            text="连续核验中 · 在线";
        }
        scanIndicator.setText(text);
        scanIndicator.setBackgroundColor(color);
    }
    private void updateRescanButton(){
        refreshScanIndicator();
        if(rescanButton!=null)rescanButton.setEnabled(scanState==ScanState.RUNNING&&runtime.canRescan());
    }
    private void rescanCurrent(){
        if(!scanPage||scanState!=ScanState.RUNNING||!runtime.canRescan())return;
        runtime.nextAttempt();
    }
    private void clearContinuousFeedback(){
        if(clearLiveResult!=null)main.removeCallbacks(clearLiveResult);
        clearLiveResult=null;
        waitingForLiveReceipt=false;
        nextVisitorPending=false;
        if(liveBanner!=null)liveBanner.setVisibility(android.view.View.GONE);
    }
    private void showNextVisitorIfReady(){
        if(!nextVisitorPending||destroyed||!foreground||!scanPage||scanMode!=VerifyMode.CONTINUOUS
                ||scanState!=ScanState.RUNNING||clearLiveResult!=null||waitingForLiveReceipt
                ||!runtime.ready()||runtime.hasReview()||runtime.waitingForDecision()||!runtime.visitorLeft())return;
        if(voicePlayer.busy())return;
        nextVisitorPending=false;
        if(liveBanner!=null)liveBanner.setVisibility(android.view.View.GONE);
        JSONObject item=runtime.feedbackMessage("nextVisitor");
        String prompt=item==null?"请下一位正对镜头":item.optString("text","请下一位正对镜头");
        resultView.setTextColor(0xff162741);
        resultView.setText(prompt);
        diagnosticView.setText("请将面部移入取景框");
        String words=item==null?"请下一位正对镜头":item.optString("speech");
        if(!words.isEmpty()&&localVoice()&&runtime.voiceAllowed())speakResult("nextVisitor",words,false);
    }
    private void resumeContinuousPrompt(){
        if(liveBanner==null||liveBanner.getVisibility()!=android.view.View.VISIBLE){
            resultView.setTextColor(0xff162741);
            resultView.setText("连续核验中");
            diagnosticView.setText("请逐一正对镜头，换人后自动核验");
        }
        showNextVisitorIfReady();
    }
    private void renderContinuousResult(String value,String voice,boolean open,String type){
        clearContinuousFeedback();
        nextVisitorPending=!"duplicate".equals(type);
        String title="noMatch".equals(type)?"人员不存在":TerminalResultType.title(type);
        liveBanner.setBackgroundColor(open?0xff007a50:0xffb33423);
        liveIcon.setSymbol(open?"check":"alert",Color.WHITE);
        liveBanner.setVisibility(android.view.View.VISIBLE);
        liveTitle.setText(title);
        String detail=TerminalDecisionText.resultDetail(type,value);
        resultView.setTextColor(open?0xff006b46:0xffad291c);
        resultView.setText("noMatch".equals(type)?title:detail.isEmpty()?title:detail);
        diagnosticView.setText(open?"请当前游客通过，下一位稍候":
            "noMatch".equals(type)?"未放行。请确认已录入本人照片，或点「同一人重扫」":
            "liveness".equals(type)?"请本人正对镜头，露出完整面部后重扫":"未放行。换人自动核验，复核请点「同一人重扫」");
        speakResult(type,voice,open);
        updateRescanButton();
        // Only dismiss the announcement. Never reset the presentation gate on a timer.
        clearLiveResult=new Runnable(){public void run(){
            if(this!=clearLiveResult||destroyed||!foreground||!scanPage||scanState!=ScanState.RUNNING)return;
            clearLiveResult=null;
            if(open||!nextVisitorPending)liveBanner.setVisibility(android.view.View.GONE);
            waitingForLiveReceipt=runtime.hasReview()||!runtime.ready();
            updateRescanButton();
            if(waitingForLiveReceipt){
                if(open)resultView.setText("正在确认上一笔记录");
                diagnosticView.setText("请稍候，确认后继续核验");
            }else resumeContinuousPrompt();
        }};
        main.postDelayed(clearLiveResult,open?1500:2500);
    }
    private boolean syncPage,maintenancePage,diagnosticsPage;
    private Runnable diagnosticsReturn;
    private Runnable pageBack;
    private String count(JSONObject data,String key){return data!=null&&data.has(key)&&!data.isNull(key)?String.valueOf(data.optLong(key)):"等待平台返回";}
    private void updateSync(){
        if(loadRing==null)return;
        TerminalActivationGate.State authorization=license.state();
        long total=runtime.loadTotal(),loaded=runtime.loadedFaces();JSONObject p=runtime.uiProfile();long local=p.optLong("localFaces");
        boolean loadedReady=runtime.libraryReady(),failed=runtime.libraryFailed();loadRing.setState(loadedReady&&!runtime.loginExpired(),failed||runtime.loginExpired());loadRing.setProgress(loadedReady?local:loaded,loadedReady?local:total);
        loadText.setText(runtime.loginExpired()?"登录已失效\n请先重新验证当前账号":!authorization.authorized()?"算法授权："+authorizationStatus(authorization)+"\n授权后处理人员特征":failed?"本地特征加载失败\n请在维护页打开连接与诊断页":loadedReady?(p.has("localFaces")?"当前本地特征："+local+" 人\n"+(local==0?"暂无可检索人员特征":"本地检索库已就绪"):"算法已就绪\n本地人数等待平台状态刷新"):(loaded+" / "+total+" 人\n加载用时 "+runtime.loadElapsed()/1000+" 秒"));
        JSONObject ops=p.optJSONObject("syncOperations");
        if(syncValues!=null){syncValues[0].setText(count(ops,"upsert"));syncValues[1].setText(count(ops,"delete"));syncValues[2].setText(count(p,"pendingReceipts"));syncValues[3].setText(count(p,"pendingEvents"));}
        String stamp=p.optString("serverTime");
        if(stamp.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}.*"))stamp=stamp.substring(0,19).replace('T',' ');
        syncDetail.setText("待同步人员任务  "+count(p,"pendingPeople")+"\n平台配置  "+(p.optBoolean("platformSynced")?"已同步":"等待同步")
            +(p.optBoolean("deferredSync")?"\n后台正在核对新增会员":"")
            +"\n最近同步  "+(stamp.isEmpty()?"尚未获取":stamp));
        if(syncAuthorization!=null)syncAuthorization.setVisibility(authorization.authorized()?android.view.View.GONE:android.view.View.VISIBLE);
    }
    private LinearLayout dialogInput(EditText input){LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);input.setTextSize(16);input.setMinimumHeight(dp(52));box.setPadding(dp(24),dp(8),dp(24),dp(8));input.setBackground(background(0xfff3f7fc,0xffdbe6f3));input.setPadding(dp(14),dp(12),dp(14),dp(12));box.addView(input,new LinearLayout.LayoutParams(-1,-2));return box;}
    // Only an explicit tap can reserve a start. A fresh decision and the
    // camera guard are still required after local startup finishes.
    private Runnable pendingStart;
    private boolean checkingAuthorization;
    private void refreshStartAction(){
        if(accountPage&&startButton!=null)startButton.setText(homeAction());
        if(resultPage)updateContinueVerification();
    }
    private void cancelPendingStart(){
        if(pendingStart==null)return;
        main.removeCallbacks(pendingStart);
        pendingStart=null;
        if(previewGuide!=null&&"正在准备核验".contentEquals(previewGuide.getText()))
            previewGuide.setText(cameraAllowed()?"相机预览":"开始核验后可授权相机");
        refreshStartAction();
    }
    private void progressPendingStart(){
        if(pendingStart!=null)pendingStart.run();
    }
    private String startProblem(){
        if(runtime.startNetworkGeneration()<0)return "请先连接网络再开始核验";
        if(runtime.libraryFailed())return "人员库启动失败，请在维护中检查设备";
        if(!runtime.appBlockedReason().isEmpty())return "平台已暂停核验，请联系管理员";
        if(runtime.verifyModes()==VerifyMode.UNAVAILABLE)return "平台未开放核验模式，请联系管理员";
        if(runtime.exitingSession())return "当前账号正在退出";
        return "";
    }
    private void waitForStart(VerifyMode requested){
        if(destroyed||!foreground||(!accountPage&&!resultPage)||pendingStart!=null)return;
        final int owner=pageVersion;
        final String session=runtime.currentSessionId();
        final long network=runtime.startNetworkGeneration(),until=SystemClock.elapsedRealtime()+15000;
        if(session.isEmpty()||!runtime.hasSession()){showLogin();return;}
        pendingStart=new Runnable(){
            @Override public void run(){
                if(pendingStart!=this)return;
                if(destroyed||!foreground||owner!=pageVersion||(!accountPage&&!resultPage)
                        ||!runtime.hasSession()||!session.equals(runtime.currentSessionId())
                        ||!runtime.requiredUpdateVersion().isEmpty()||runtime.loginExpired()
                        ||runtime.hasReview()||runtime.accountRequiresExit()||(!authorized&&!checkingAuthorization)){
                    cancelPendingStart();
                    return;
                }
                String problem=startProblem();
                if(problem.isEmpty()&&network!=runtime.startNetworkGeneration())problem="网络已切换，请重新开始核验";
                if(problem.isEmpty()&&SystemClock.elapsedRealtime()>=until)
                    problem="暂时无法启动核验，请检查网络或在维护中查看设备状态";
                if(!problem.isEmpty()){
                    cancelPendingStart();
                    Toast.makeText(TerminalEntryActivity.this,problem,Toast.LENGTH_LONG).show();
                    return;
                }
                if(!authorized||!runtime.canStartScan())return;
                cancelPendingStart();
                if(!cameraAllowed()){requestCamera(true);return;}
                if(requested==null)showScan();else showScan(requested);
            }
        };
        if(previewGuide!=null)previewGuide.setText("正在准备核验");
        refreshStartAction();
        main.postDelayed(pendingStart,15000);
        progressPendingStart();
        if(pendingStart!=null)runtime.retry();
    }
    private String homeAction(){
        if(!runtime.requiredUpdateVersion().isEmpty())return "更新 APP 后继续核验";
        if(runtime.loginExpired()&&!runtime.exitingSession())return "重新验证后继续核验";
        if(runtime.hasReview())return "查看上一笔核验结果";
        if(runtime.accountRequiresExit())return "账号规则已变更，前往同步退出";
        if(!authorized&&!checkingAuthorization)return "算法授权";
        if(!runtime.recognitionNetworkBlock().isEmpty())return "查看核验要求";
        return pendingStart==null?"开始核验":"取消启动";
    }
    private void addStaffNotice(LinearLayout parent){
        staffNotice=notice(parent);
        recoveryNotice=notice(parent);
        recoveryNotice.setText("有一笔核验记录待处理，点击查看");
        recoveryNotice.setOnClickListener(v->showRecoveryReview());
        updateStaffNotice();
    }
    private TextView notice(LinearLayout parent){
        TextView view=text("",15,0xff923800);
        view.setTypeface(null,android.graphics.Typeface.BOLD);
        view.setPadding(dp(12),dp(8),dp(12),dp(8));
        view.setMinimumHeight(dp(48));
        view.setBackground(background(0xffffeeda,0xfff1c58e));
        view.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams spacing=new LinearLayout.LayoutParams(-1,-2);
        spacing.bottomMargin=dp(8);
        parent.addView(view,spacing);
        return view;
    }
    private void updateStaffNotice(){
        if(staffNotice==null)return;
        String required=runtime.requiredUpdateVersion();
        String networkBlock=runtime.recognitionNetworkBlock();
        boolean expired=runtime.loginExpired()&&runtime.hasSession()&&!runtime.exitingSession();
        boolean review=!setupLocked&&runtime.hasReview()&&!resultPage&&(!scanPage||scanState!=ScanState.RUNNING);
        staffNotice.setVisibility(!required.isEmpty()||expired||!networkBlock.isEmpty()?android.view.View.VISIBLE:android.view.View.GONE);
        recoveryNotice.setVisibility(review?android.view.View.VISIBLE:android.view.View.GONE);
        if(review){
            JSONObject pending=runtime.reviewOutcome();
            recoveryNotice.setText(TerminalDecisionText.reviewNotice(
                pending.optString("result"),pending.optBoolean("localPayloadUnreadable")));
        }
        if(!required.isEmpty()){
            staffNotice.setText("平台要求更新 APP 至 "+required+" 或更高版本\n点击下载并安装更新");
            staffNotice.setOnClickListener(v->showAppUpdate());
        }else if(expired){
            staffNotice.setText("登录已过期，核验暂停\n点击重新验证账号");
            staffNotice.setOnClickListener(v->showReauthentication());
        }else if(!networkBlock.isEmpty()){
            staffNotice.setText(networkBlock);
            staffNotice.setOnClickListener(null);
        }
    }
    private void promptExpiredAccount(){
        if(!runtime.loginExpired()||runtime.exitingSession()){promptedSession="";return;}
        String id=runtime.currentSessionId();
        if(!foreground||baiduSettingsOpen||isFinishing()||!runtime.requiredUpdateVersion().isEmpty()||id.isEmpty()||id.equals(promptedSession))return;
        showReauthentication();
    }
    private void showRecoveryReview(){
        JSONObject review=runtime.reviewOutcome();
        String event=review.optString("eventId"),result=review.optString("result");
        if(event.isEmpty())return;
        if(isSavedLocalDenial(review)){
            renderReviewedResult(review);
            finishResultReview(review,false);
            return;
        }
        boolean unreadable=review.optBoolean("localPayloadUnreadable");
        boolean confirmedReceiptUnreadable=review.optBoolean("localReceiptUnreadable")&&review.optBoolean("previouslyConfirmed");
        String details=unreadable?"原核验记录无法读取，请联系管理员核对。":
            confirmedReceiptUnreadable?"本机回执无法读取，请联系管理员通过原设备备份恢复后核对平台回执。":
            result.isEmpty()?"正在等待平台确认，请先不要让同一游客重复刷脸。":
            "PASS".equals(result)?"平台已记为核验通过，可能已计入次数。请核对现场情况后再处理。":
                "DEVICE_CLOCK_INVALID".equals(review.optString("reason"))?"旧记录的设备时间异常，平台已补存为未通过。核对后可重新核验。":
                    "平台确认本次未通过。核对后可重新核验。";
        TerminalDialogBuilder builder=new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this,dialogTheme()));
        builder.setTitle(resultPage&&displayedOutcome!=null&&event.equals(displayedOutcome.optString("eventId"))?"本次核验结果":"上一笔核验结果").setMessage(details+"\n记录编号 "+event).setNegativeButton("关闭",null);
        if(!unreadable&&!confirmedReceiptUnreadable&&result.isEmpty())builder.setPositiveButton("重试同步",(d,w)->runtime.retry());
        if(!result.isEmpty())builder.setPositiveButton("已核对",(d,w)->finishResultReview(review,true));
        showSessionDialog(builder.create());
    }
    private static boolean isSavedLocalDenial(JSONObject review){
        String result=review.optString("result");
        return review.optBoolean("localDenial")&&!result.isEmpty()&&!"PASS".equals(result);
    }
    private boolean showPausedDenial(){
        if(!foreground||!scanPage||scanState==ScanState.RUNNING||scanState==ScanState.STARTING||!isSavedLocalDenial(runtime.reviewOutcome()))return false;
        showRecoveryReview();
        return true;
    }
    private void finishResultReview(JSONObject review,boolean renderAfterReview){
        int version=pageVersion;
        runtime.finishReview(review.optString("eventId"),error->{
            if(destroyed||version!=pageVersion)return;
            if(error!=null){
                status.setText(error);
                Toast.makeText(this,error,Toast.LENGTH_LONG).show();
                return;
            }
            if(renderAfterReview)renderReviewedResult(review);
            else updateContinueVerification();
        });
    }
    private void renderReviewedResult(JSONObject review){
        String result=review.optString("result"),reason=review.optString("reason");
        boolean pass="PASS".equals(result);
        String description=pass?"平台已记为核验通过，可能已计入次数。请按现场已核对的情况处理。":
            TerminalDecisionText.describe(review.optBoolean("matchedFace"),reason,review.optString("displayText","本次未通过核验"));
        String type=pass?"reviewedPass":TerminalResultType.of(result,reason,false);
        renderResult(description,"",false,type,review);
    }
    private void showReauthentication(){
        if(!runtime.hasSession()){showLogin();return;}
        if(reauthDialog!=null&&reauthDialog.isShowing())return;
        final String expectedSessionId=runtime.currentSessionId();
        final EditText password=new EditText(this);password.setSingleLine();password.setHint("请输入当前账号密码");
        password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout fields=dialogInput(password);
        TextView errorText=text("",16,0xffa33500);
        errorText.setPadding(0,dp(8),0,0);errorText.setMinHeight(dp(32));
        errorText.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        fields.addView(errorText,new LinearLayout.LayoutParams(-1,-2));
        final android.app.AlertDialog dialog=new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this, dialogTheme()))
            .setTitle("重新验证当前账号")
            .setMessage("当前账号  "+runtime.currentUsername()+"\n验证后继续同步，已保存的人员和核验记录会保留。")
            .setView(fields).setPositiveButton("验证并恢复",null).setNegativeButton("稍后",null).create();
        reauthDialog=dialog;
        if(runtime.loginExpired())promptedSession=expectedSessionId;
        dialog.setOnDismissListener(d->{if(reauthDialog==dialog)reauthDialog=null;});
        password.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        password.setOnEditorActionListener((field,id,event)->{
            if(id!=android.view.inputmethod.EditorInfo.IME_ACTION_DONE)return false;
            if(dialog.getButton(-1).isEnabled())dialog.getButton(-1).performClick();return true;
        });
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{
            String value=password.getText().toString();
            if(value.isEmpty()){errorText.setText("请输入密码");password.requestFocus();return;}
            errorText.setText("");
            dialog.getButton(-1).setEnabled(false);dialog.getButton(-1).setText("验证中…");password.setText("");password.setEnabled(false);
            runtime.reauthenticate(expectedSessionId,value,error->{
                if(destroyed||!dialog.isShowing())return;
                if(error==null){dialog.dismiss();showSyncPage();}
                else {dialog.getButton(-1).setText("验证并恢复");dialog.getButton(-1).setEnabled(true);password.setEnabled(true);errorText.setText(TerminalMessages.friendly(error));password.requestFocus();}
            });
        }));dialog.show();
    }
    private void addSyncAction(LinearLayout box){
        final int owner=pageVersion;
        final String session=runtime.currentSessionId();
        action(box,"立即同步",()->{
            if(destroyed||!foreground||!syncPage||owner!=pageVersion||session.isEmpty()
                ||!session.equals(runtime.currentSessionId()))return;
            runtime.syncNow(session);
        },true);
    }
    private void showSyncPage(){
        showSyncPage(maintenancePage?this::showMaintenance:this::showAccount);
    }
    private void showSyncPage(Runnable parent){
        LinearLayout root=page("人员同步");syncPage=true;pageBack=parent;status.setText(TerminalMessages.friendly(lastState));
        LinearLayout loading=card(root);label(loading,"本机人员库");LinearLayout progress=new LinearLayout(this);progress.setGravity(android.view.Gravity.CENTER_VERTICAL);loadRing=new TerminalProgressView(this);int ring=compact()?76:96;progress.addView(loadRing,new LinearLayout.LayoutParams(dp(ring),dp(ring)));loadText=text("",compact()?16:17,INK);loadText.setPadding(dp(16),0,0,0);progress.addView(loadText,new LinearLayout.LayoutParams(0,-2,1));loading.addView(progress);
        addSyncAction(loading);
        LinearLayout changes=card(root);label(changes,"同步进度");syncValues=new TextView[4];String[] labels={"待写入人员","待删除人员","人员待回执","核验待确认"};for(int i=0;i<labels.length;i++)syncValues[i]=row(changes,labels[i],"读取中…");
        syncDetail=text("",13,MUTED);syncDetail.setPadding(0,dp(12),0,0);changes.addView(syncDetail);
        syncAuthorization=action(root,"算法授权",()->showActivation(()->showSyncPage(parent)),true);updateSync();
        changes.addView(text("人员回执用于确认名单更新。核验记录由本机自动补传，请勿重复刷脸。",14,MUTED));
        if(runtime.loginExpired())action(root,"重新验证当前账号",this::showReauthentication,false);
        if(operationsAllowed())action(root,"返回上一级",this::onBackPressed,false);
        else action(root,"返回核验首页",this::showAccount,false);
    }
    private String deviceTime(long time){if(time<=0)return "尚无记录";SimpleDateFormat fmt=new SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA);fmt.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));return fmt.format(new java.util.Date(time));}
    private void exportDiagnostic(String snapshot){
        if(snapshot.isEmpty())return;
        if(!pendingDiagnostic.isEmpty()){Toast.makeText(this,"请先完成当前文件选择",Toast.LENGTH_SHORT).show();return;}
        pendingDiagnostic=snapshot;
        Intent picker=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain");
        picker.putExtra(Intent.EXTRA_TITLE,"yikatong-diagnostic-"+System.currentTimeMillis()+".txt");
        try{startActivityForResult(picker,303);}catch(android.content.ActivityNotFoundException e){pendingDiagnostic="";Toast.makeText(this,"系统文件选择器不可用，请使用复制诊断信息",Toast.LENGTH_LONG).show();}
    }
    private String deviceResources(){
        android.app.ActivityManager.MemoryInfo memory=new android.app.ActivityManager.MemoryInfo();
        android.app.ActivityManager manager=(android.app.ActivityManager)getSystemService(ACTIVITY_SERVICE);
        if(manager!=null)manager.getMemoryInfo(memory);
        android.os.StatFs disk=new android.os.StatFs(getFilesDir().getAbsolutePath());
        long mib=1024L*1024;
        return "\n设备型号："+Build.MANUFACTURER+" / "+Build.MODEL+"\nCPU架构："+android.text.TextUtils.join(", ",Build.SUPPORTED_ABIS)
            +"\n应用Java堆已用/上限："+(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/mib+" / "+Runtime.getRuntime().maxMemory()/mib+" MiB"
            +"\n应用原生堆已分配："+android.os.Debug.getNativeHeapAllocatedSize()/mib+" MiB"
            +"\n系统可用内存："+(manager==null?"不可用":memory.availMem/mib+" MiB")+"\n应用分区可用空间："+disk.getAvailableBytes()/mib+" MiB";
    }
    private void showDiagnostics(){
        showDiagnostics(!runtime.hasSession()?this::showLogin:maintenancePage?this::showMaintenance:this::showAccount);
    }
    private void showDiagnostics(Runnable returnTo){
        LinearLayout root=page(CONNECTION_DIAGNOSTICS);
        diagnosticsPage=true;diagnosticsReturn=returnTo;
        final int version=pageVersion;
        final String[] copy={""};

        LinearLayout connection=card(root);label(connection,"平台连接");
        TextView host=text(runtime.platformOrigin(),15,INK);
        host.setTextIsSelectable(true);host.setPadding(0,0,0,dp(8));connection.addView(host);
        connectionState=miniRow(connection,"平台服务",runtime.platformReachability());
        registrationState=miniRow(connection,"设备登记",runtime.communicationStatus().replace("平台通信：",""));
        Button check=action(connection,"立即检查连接与同步",()->{},true);
        check.setEnabled(false);
        check.setOnClickListener(v->{
            check.setEnabled(false);startConnectionCheck();
        });
        if(runtime.hasSession()){
            TextView note=text(runtime.platformChangeBlock(),13,MUTED);
            note.setPadding(0,dp(6),0,0);connection.addView(note);
        }else addPlatformAddress(root,check,version);

        LinearLayout box=card(root);label(box,"诊断信息");
        TextView report=text("正在读取…",14,INK);report.setTextIsSelectable(true);
        report.setLineSpacing(dp(5),1);report.setVisibility(android.view.View.GONE);
        Button toggle=action(box,"展开诊断详情",()->{},false);
        toggle.setOnClickListener(v->{
            boolean expand=report.getVisibility()!=android.view.View.VISIBLE;
            report.setVisibility(expand?android.view.View.VISIBLE:android.view.View.GONE);
            toggle.setText(expand?"收起诊断详情":"展开诊断详情");
        });
        box.addView(report);
        LinearLayout tools=new LinearLayout(this);box.addView(tools);
        Button copyButton=action(tools,"复制信息",()->{
            android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            if(clipboard!=null&&!copy[0].isEmpty()){
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("一卡通设备诊断",copy[0]));
                Toast.makeText(this,"诊断信息已复制",Toast.LENGTH_SHORT).show();
            }
        },false);
        Button exportButton=action(tools,"导出 TXT",()->exportDiagnostic(copy[0]),false);
        copyButton.setEnabled(false);exportButton.setEnabled(false);
        LinearLayout.LayoutParams left=new LinearLayout.LayoutParams(0,-2,1);
        left.rightMargin=dp(10);copyButton.setLayoutParams(left);
        exportButton.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        box.addView(text("诊断信息不含人员、证件、照片、特征、密码或访问凭据。",13,MUTED));
        refreshDiagnostics=new Runnable(){public void run(){if(destroyed||version!=pageVersion||!foreground)return;runtime.diagnostics((data,error)->{
            if(destroyed||version!=pageVersion||!foreground)return;
            if(error!=null){if(!report.hasSelection())report.setText(TerminalMessages.friendly(error));copy[0]="";copyButton.setEnabled(false);exportButton.setEnabled(false);check.setEnabled(true);status.setText("未能读取设备诊断，可以重新检查");}else{
                JSONObject q=data.optJSONObject("sync");long age=data.optLong("heartbeatAgeSeconds",-1);
                connectionState.setText(data.optString("platformReachability"));
                registrationState.setText(data.optString("registration").replace("平台通信：",""));
                String info="APP："+data.optString("appVersion")+"\nAndroid："+Build.VERSION.RELEASE+"\n平台："+runtime.platformOrigin()
                    +"\n平台连通性："+data.optString("platformReachability")+"\n设备登记通信："+data.optString("registration").replace("平台通信：","")
                    +"\n本机标识摘要："+deviceIdentitySummary()+"\n算法硬件指纹（摘要）："+hardwareFingerprintText()+"\n激活阶段："+TerminalActivationGate.phaseText(license.state().phase)+"\n最近激活尝试："+deviceTime(license.lastAttempt())+"\n激活错误："+(license.state().error==0?"无":TerminalActivationGate.describe(license.state().error))
                    +"\n设备名称："+data.optString("deviceName")+"\nAPP配置版本："+data.optLong("appConfigRevision")+"\nAPP限制原因："+data.optString("appBlockedReason","无")+"\n算法授权："+(data.optBoolean("authorized")?"已完成":"未完成")+"\n底层算法授权："+license.nativeAuthorization()
                    +(license.authorizationSource().isEmpty()?"":"\n授权校验来源："+license.authorizationSource())
                    +(license.persistenceWarning().isEmpty()?"":"\n授权保存："+license.persistenceWarning())
                    +"\n账号会话："+(data.optBoolean("loginExpired")?"登录已失效，需重新验证":data.optBoolean("hasSession")?"已保存登录会话":"未登录")+"\n最近同步错误："+data.optString("lastSyncError","")
                    +"\n人脸算法："+(data.optBoolean("modelFailed")?"加载失败":data.optBoolean("sdkReady")?"就绪":data.optBoolean("loading")?"加载中":"等待初始化")
                    +"\n当前可核验："+(data.optBoolean("ready")?"是":"否")+"\n相机权限："+(cameraAllowed()?"已开启":"未开启")
                    +"\n本地特征："+data.optLong("localFaces")+" 人\n启动加载："+data.optLong("loadedFaces")+" / "+data.optLong("loadTotal")+" 人，"+data.optLong("loadElapsed")/1000+" 秒"
                    +"\n待确认记录："+data.optLong("pendingEvents")+" 条\n待同步人员："+count(q,"pendingPeople")+"\n人员待回执："+count(q,"pendingReceipts")
                    +"\n息屏同步："+TerminalSyncService.diagnostics()
                    +"\n当前同步步骤："+data.optString("syncStep")+"（"+data.optLong("syncStepSeconds")+"秒）"
                    +"\n最近成功心跳请求耗时："+data.optLong("lastSyncRequestMs")+" ms；连续同步失败："+data.optInt("syncFailures")+"；下次同步检查："+data.optLong("retrySeconds")+"秒后"
                    +"\n最近人员批次尝试耗时："+data.optLong("lastPersonnelBatchMs")+" ms（含下载、算法和回执）；最近人员回执尝试："+data.optLong("lastPersonnelAckMs")+" ms（0表示尚无采样或不足1ms）"
                    +"\n平台名单："+(q!=null&&q.optJSONObject("roster")!=null?q.optJSONObject("roster").optString("message"):"尚未取得平台名单诊断，请先完成登录并检查连接")
                    +"\n最近设备上报："+deviceTime(data.optLong("lastAttempt"))+"\n最近设备上报成功："+deviceTime(data.optLong("lastSuccess"))
                    +"\n连续设备上报失败："+data.optInt("consecutiveFailures")+" 次\n设备登记检查："+(data.optBoolean("checking")?"进行中":data.optString("failureKind").isEmpty()?"无待处理错误":data.optString("failureKind"))
                    +"\n最近业务心跳："+deviceTime(data.optLong("lastHeartbeat"))+(age<0?"":"（"+age+" 秒前）")
                    +"\n最近识别诊断："+data.optString("frameAnalysis","尚无识别采样")
                    +"\n最近相机异常："+lastCameraError+deviceResources()+"\n\n"+voiceDetails();
                if(!report.hasSelection()&&!android.text.TextUtils.equals(report.getText(),info))report.setText(info);
                boolean recovered=copy[0].isEmpty()&&"未能读取设备诊断，可以重新检查".contentEquals(status.getText());
                copy[0]="一卡通设备诊断 · "+deviceTime(System.currentTimeMillis())+"\n"+info;copyButton.setEnabled(true);exportButton.setEnabled(true);
                boolean checking=data.optBoolean("checking");
                if(!checking&&(recovered||"正在检查连接与同步…".contentEquals(status.getText())
                        ||"正在自动重连，请检查网络".contentEquals(status.getText())))
                    status.setText(runtime.platformReachable()?"连接状态已刷新":"正在自动重连，请检查网络");
                check.setEnabled(!checking);
            }
            main.removeCallbacks(this);main.postDelayed(this,2000);
        });}};
        startConnectionCheck();
        if(foreground)refreshDiagnostics.run();
    }
    private void showMaintenance(){
        LinearLayout root=page("设备维护");maintenancePage=true;JSONObject p=runtime.uiProfile();deviceSummary(root,true);
        LinearLayout sync=card(root);label(sync,"数据与同步");
        maintenanceMetrics=metricCells(sync,new String[]{"本地人员","待同步","待回执","待确认"},
            new String[]{"person","upload","clock","record"},new int[]{BLUE,0xff00a870,0xffe88700,0xff8a51db});
        final int version=pageVersion;
        showMaintenanceCounts(p);
        JSONArray configured=runtime.appConfig().optJSONArray("maintenanceMenu");
        String[] ids=null;
        if(configured!=null && configured.length()<=7){
            ids=new String[configured.length()];
            for(int i=0;i<ids.length;i++)ids[i]=configured.optString(i,"");
        }
        java.util.List<String> order=TerminalAppPolicy.maintenanceMenu(ids);
        LinearLayout menus=null;
        for(String key:order){
            if("sync".equals(key)&&menus==null&&"sync".equals(order.get(0))){
                menu(sync,"查看人员同步与核验回执",this::showSyncPage);
                continue;
            }
            if("entries".equals(key)&&menus==null){
                LinearLayout business=card(root);label(business,"入园数据");
                menu(business,"景区入园统计",this::showStatistics);
                continue;
            }
            if(menus==null){menus=card(root);label(menus,"设备设置");}
            switch(key){
                case "sync": menu(menus,"查看人员同步与核验回执",this::showSyncPage);break;
                case "entries": menu(menus,"景区入园统计",this::showStatistics);break;
                case "voice": menu(menus,"语音播报设置",this::showVoiceSettings);break;
                case "permissions": menu(menus,"APP权限管理",this::showPermissions);break;
                case "diagnostics": menu(menus,CONNECTION_DIAGNOSTICS,this::showDiagnostics);break;
                case "operations": menu(menus,"运维配置管理",this::openOperations);break;
                case "updates": menu(menus,"APP版本更新",this::checkAppUpdate);break;
            }
        }
        LinearLayout actions=card(root);
        menu(actions,"账号退出登录",()->{
            String owner=runtime.currentSessionId();
            showSessionDialog(new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this,dialogTheme()))
            .setTitle("退出当前账号？").setMessage("确认原账号入园记录、撤权和人员回执后退出。本机授权保留，共享人员库中未下发的普通更新可在下次登录后继续。")
            .setNegativeButton("取消",null).setPositiveButton("同步并退出",(dialog,which)->{
                if(!busy.compareAndSet(false,true))return;
                status.setText("正在同步并确认原账号记录…");
                runtime.exit(owner,error->{
                    busy.set(false);if(destroyed||version!=pageVersion)return;
                    if(error!=null)status.setText(error);
                    else returnAfterRelease();
                });
            }).create());
        });
    }
    private void showMaintenanceCounts(JSONObject profile){
        if(maintenanceMetrics==null)return;
        maintenanceAccount.setText(profile.optString("accountName","等待同步"));
        maintenanceScenic.setText(profile.optString("scenicName","等待同步"));
        String[] keys={"localFaces","pendingPeople","pendingReceipts","pendingEvents"};
        for(int i=0;i<keys.length;i++)maintenanceMetrics[i].setText(profile.has(keys[i])?String.valueOf(profile.optLong(keys[i])):"—");
    }
    private void startScanning(){startScanning(false);}
    private void startScanning(boolean newRound){
        if(destroyed||!foreground||!scanPage)return;
        if(runtime.hasReview()){showRecoveryReview();return;}
        if(!runtime.verifyModes().allows(scanMode)){
            showAccount();
            Toast.makeText(this,"当前核验模式已关闭，请重新开始核验",Toast.LENGTH_LONG).show();
            return;
        }
        scanSession=runtime.currentSessionId();
        scanNetwork=runtime.startNetworkGeneration();
        if(camera==null||!runtime.startCamera(newRound,scanMode)){
            setScanState(ScanState.UNAVAILABLE);
            if(status!=null)status.setText("当前设备暂时无法核验");
            if(scanPage&&resultView!=null){resultView.setText("暂时无法开始核验");diagnosticView.setText("请检查网络，在维护中查看设备状态。");}
            return;
        }
        setScanState(ScanState.STARTING);cameraPreview.setVisibility(android.view.View.VISIBLE);
        resultView.setText("正在启动相机，请稍候");diagnosticView.setText("请正对镜头，保持面部无遮挡");
        final int version=pageVersion;
        scanStartupTimeout=()->{
            if(destroyed||version!=pageVersion||!scanPage||scanState!=ScanState.STARTING)return;
            if(camera!=null)camera.stop();runtime.pauseCamera();setScanState(ScanState.ERROR);cameraPreview.setVisibility(android.view.View.INVISIBLE);
            lastCameraError="相机预览超过8秒仍未就绪，请重新开始；若再次失败，请返回首页并检查相机权限或其他应用占用";
            resultView.setText("相机启动超时，核验已暂停");diagnosticView.setText(lastCameraError);
        };
        main.postDelayed(scanStartupTimeout,8000);
        if(!camera.start()){runtime.pauseCamera();setScanState(ScanState.ERROR);}
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(request,permissions,grants);
        if(request==GRANT_CAMERA||request==GRANT_NOTICES){setupGrantResult(request,grants);return;}
        if(request!=200)return;
        if(refreshPermissions!=null)refreshPermissions.run();
        int owner=requestedScanPage;requestedScanPage=-1;
        if(grants.length>0&&grants[0]==PackageManager.PERMISSION_GRANTED){
            Toast.makeText(this,"相机已授权",Toast.LENGTH_SHORT).show();
            if(owner==pageVersion){grantedScanPage=owner;resumeGrantedScan();}
        }else{status.setText("相机权限未授权；可继续同步和统计，需要核验时请打开权限管理");}
    }

    private void resumeGrantedScan(){
        if(!foreground||grantedScanPage<0)return;
        int owner=grantedScanPage;grantedScanPage=-1;
        if(owner==pageVersion&&(accountPage||resultPage)&&cameraAllowed()
                &&permissionSession.equals(runtime.currentSessionId())&&permissionNetwork==runtime.startNetworkGeneration())showScan();
    }
    @Override protected void onPostResume(){super.onPostResume();resumeGrantedScan();}

    private void showUninstallCheck(){
        if(!operationsAllowed())return;
        LinearLayout root=page("卸载或清除数据前检查");pageBack=this::showOperations;final int version=pageVersion;
        LinearLayout checkCard=card(root);label(checkCard,"卸载前检查");TextView report=text("正在检查本机记录…",15,INK);report.setLineSpacing(dp(6),1);checkCard.addView(report);
        runtime.localRecords((data,error)->{if(destroyed||version!=pageVersion)return;
            if(error!=null){report.setText("未能读取本机记录："+TerminalMessages.friendly(error)+"；尚不能判断数据是否已上传，请勿卸载或清除数据。");return;}
            long pending=data.optLong("pending");
            report.setText(TerminalSyncSchedule.uninstallNotice(pending,runtime.hasSession()));
        });
        LinearLayout authCard=card(root);label(authCard,"授权码备份");
        licenseBackup=text("",15,INK);licenseBackup.setLineSpacing(dp(4),1);authCard.addView(licenseBackup);
        updateLicenseBackup();
        action(root,"查看算法授权",()->showActivation(this::showUninstallCheck),false);
        action(root,"查看同步进度",()->showSyncPage(this::showUninstallCheck),true);
        action(root,"记录备份与恢复",()->showBackup(this::showUninstallCheck),false);
        action(root,"返回运维配置管理",this::showOperations,false);
    }

    private void showBackup(Runnable parent){
        if(!operationsAllowed())return;
        LinearLayout root=page("记录备份与恢复");pageBack=parent;status.setText("");
        LinearLayout info=card(root);label(info,"本机会话记录");TextView help=text("备份范围\n完整备份包含当前会话的核验记录和回执。只导出待处理记录时，保留未确认记录及待查看的结果。\n\n恢复条件\n原设备、原平台、原会话。恢复后由平台重新确认。\n\n记录备份不含人员特征和设置。授权码请在「算法授权」中单独检查。",14,MUTED);help.setLineSpacing(dp(5),1);info.addView(help);
        action(root,"导出完整加密备份",()->chooseBackup(false,false),true);
        action(root,"只导出待处理记录",()->chooseBackup(false,true),false);
        action(root,"选择备份并恢复记录",()->chooseBackup(true,false),false);
        TextView note=text("恢复后自动核对平台回执，不重新放行。密码至少12位；忘记密码无法解密。",13,MUTED);note.setPadding(dp(4),dp(12),dp(4),dp(12));root.addView(note);
    }
    private void chooseBackup(boolean restore,boolean pendingOnly){
        if(!runtime.hasSession()){status.setText("请先登录原账号后操作");return;}
        if(busy.get()){Toast.makeText(this,"正在处理，请稍候",Toast.LENGTH_SHORT).show();return;}
        Intent picker=new Intent(restore?Intent.ACTION_OPEN_DOCUMENT:Intent.ACTION_CREATE_DOCUMENT);picker.addCategory(Intent.CATEGORY_OPENABLE);picker.setType("application/octet-stream");
        if(!restore)picker.putExtra(Intent.EXTRA_TITLE,(pendingOnly?"yikatong-pending-":"yikatong-records-")+System.currentTimeMillis()+".yktbackup");
        backupRequestPage=pageVersion;
        try{startActivityForResult(picker,restore?302:pendingOnly?304:301);}catch(android.content.ActivityNotFoundException e){status.setText("系统文件选择器不可用，请检查系统文件应用");}
    }
    private void backupPassword(android.net.Uri uri,boolean restore,boolean pendingOnly){
        int version=pageVersion;
        LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);form.setPadding(dp(20),dp(8),dp(20),0);
        EditText secret=new EditText(this);secret.setHint("请输入至少12位备份密码");secret.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);form.addView(secret);
        EditText confirm=new EditText(this);confirm.setHint("再次输入备份密码");confirm.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);if(!restore)form.addView(confirm);
        android.app.AlertDialog dialog=new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this, dialogTheme())).setTitle(restore?"恢复核验记录":"加密备份记录").setView(form).setPositiveButton(restore?"校验并恢复":"开始备份",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->dialog.getButton(-1).setOnClickListener(v->{String value=secret.getText().toString();if(value.length()<12){secret.setError("密码至少12位");return;}if(!restore&&!value.equals(confirm.getText().toString())){confirm.setError("两次密码不一致");return;}if(!busy.compareAndSet(false,true))return;
            char[] password=value.toCharArray();secret.setText("");confirm.setText("");dialog.dismiss();status.setText(restore?"正在校验并合并记录，请稍候…":"正在加密备份，请稍候…");runtime.recordBackup(uri,password,restore,runtime.platformOrigin(),fingerprint(),pendingOnly,(error,incomplete)->{busy.set(false);if(destroyed||version!=pageVersion||!runtime.hasSession())return;String result=error==null?(restore?"恢复完成，记录将自动核对平台回执":"加密备份已保存，请妥善保管密码"):"操作未完成："+TerminalMessages.friendly(error);if(error==null&&incomplete>0)result+="。该备份有 "+incomplete+" 条记录的内容或回执不完整，请保留本机记录并联系管理员核对。";showSessionDialog(new TerminalDialogBuilder(new android.view.ContextThemeWrapper(this, dialogTheme())).setTitle(error==null?"操作完成":"操作未完成").setMessage(result).setPositiveButton("知道了",null).create());status.setText(result);});
        }));showSessionDialog(dialog);
    }
    private int dialogTheme(){int theme=getResources().getIdentifier("YktDialogTheme","style",getPackageName());return theme==0?android.R.style.Theme_Material_Light_Dialog_Alert:theme;}
    private ArrayAdapter<String> filterAdapter(String[] labels){return filterAdapter(java.util.Arrays.asList(labels));}
    private ArrayAdapter<String> filterAdapter(java.util.List<String> labels){
        return new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,labels){
            public android.view.View getView(int position,android.view.View convert,android.view.ViewGroup parent){TextView value=text(getItem(position)+" ▾",12,INK);value.setSingleLine(true);value.setEllipsize(android.text.TextUtils.TruncateAt.END);value.setGravity(android.view.Gravity.CENTER_VERTICAL);value.setPadding(dp(8),0,dp(4),0);value.setMinHeight(dp(44));return value;}
            public android.view.View getDropDownView(int position,android.view.View convert,android.view.ViewGroup parent){TextView value=text(getItem(position),15,INK);value.setGravity(android.view.Gravity.CENTER_VERTICAL);value.setPadding(dp(16),dp(12),dp(16),dp(12));value.setMinHeight(dp(48));value.setBackgroundColor(Color.WHITE);return value;}
        };
    }
    private void selectRecordRange(Button[] choices,int selected){
        for(int i=0;i<choices.length;i++){
            Button button=choices[i];boolean active=i==selected;button.setSelected(active);
            button.setTextColor(active?Color.WHITE:MUTED);
            button.setBackground(active?interactiveBackground(BLUE,0,0xff104dbf,0):interactiveBackground(Color.WHITE,LINE,0xffeef4fd,BLUE));
        }
    }
    private Calendar platformCalendar(){
        String[] parts=runtime.platformDay().split("-");
        Calendar day=Calendar.getInstance();
        day.clear();
        day.set(Integer.parseInt(parts[0]),Integer.parseInt(parts[1])-1,Integer.parseInt(parts[2]),12,0);
        return day;
    }
    private void showLocalRecords(){
        LinearLayout root=page("核验记录");pageBack=this::showAccount;final int version=pageVersion;String today=runtime.platformDay();String[] dates={today,today},applied={today,today,"","",""};long[] appliedScenic={0};int[] selectedPage={1};boolean[] pendingApply={false};java.util.ArrayList<Long> scenicIds=new java.util.ArrayList<>();scenicIds.add(0L);
        TerminalRecordPages pages=new TerminalRecordPages();
        LinearLayout dateBox=card(root),quick=new LinearLayout(this);dateBox.addView(quick,new LinearLayout.LayoutParams(-1,-2));String[] names={"今日","7天","30天","自定义"};Button[] shortcuts=new Button[4];
        LinearLayout secondRow=compact()?new LinearLayout(this):quick;
        if(secondRow!=quick){LinearLayout.LayoutParams dateRow=new LinearLayout.LayoutParams(-1,-2);dateRow.topMargin=dp(8);dateBox.addView(secondRow,dateRow);}
        LinearLayout summary=card(root);
        summaryHeader(summary,"数据统计","仅限当前账号数据");
        TextView period=text("今日 · "+today,14,MUTED);summary.addView(period);
        TextView[] metrics=TerminalAdmissionView.addTotals(summary);
        LinearLayout filters=card(root),filterRow=new LinearLayout(this);boolean stackedFilters=compact();
        filterRow.setOrientation(stackedFilters?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);filters.addView(filterRow,new LinearLayout.LayoutParams(-1,-2));
        Spinner outcome=new TerminalChoiceSpinner(new androidx.appcompat.view.ContextThemeWrapper(this,getResources().getIdentifier("YktChoiceTheme","style",getPackageName()))),receipt=new TerminalChoiceSpinner(new androidx.appcompat.view.ContextThemeWrapper(this,getResources().getIdentifier("YktChoiceTheme","style",getPackageName()))),scenic=new TerminalChoiceSpinner(new androidx.appcompat.view.ContextThemeWrapper(this,getResources().getIdentifier("YktChoiceTheme","style",getPackageName())));String[] outcomes={"","PASS","DENIED","NOT_EFFECTIVE","UNMATCHED"},receipts={"","CONFIRMED","PENDING"};outcome.setAdapter(filterAdapter(new String[]{"全部结果","核验通过","核验拒绝","未生效","异常未匹配"}));receipt.setAdapter(filterAdapter(new String[]{"全部状态","已确认","待确认"}));scenic.setAdapter(filterAdapter(new String[]{"全部景区"}));
        for(Spinner field:new Spinner[]{outcome,receipt,scenic}){
            field.setMinimumHeight(dp(48));field.setBackground(interactiveBackground(0xfff3f7fc,LINE,0xffeef4fd,BLUE));field.setPadding(dp(4),0,dp(4),0);
            LinearLayout.LayoutParams fieldLp=stackedFilters?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1);
            fieldLp.bottomMargin=dp(8);if(!stackedFilters&&field!=outcome)fieldLp.leftMargin=dp(8);filterRow.addView(field,fieldLp);
        }
        outcome.setPrompt("核验结果");receipt.setPrompt("平台回执");scenic.setPrompt("授权景区");outcome.setContentDescription("核验结果");receipt.setContentDescription("平台回执");scenic.setContentDescription("授权景区");
        EditText search=new EditText(this);styleInput(search,"输入完整姓名");search.setTextSize(15);LinearLayout searchRow=new LinearLayout(this);searchRow.setGravity(android.view.Gravity.CENTER_VERTICAL);searchRow.addView(search,new LinearLayout.LayoutParams(0,-2,1));Button query=new Button(this);query.setText("查询");styleButton(query);query.setTextSize(15);query.setPadding(dp(4),dp(8),dp(4),dp(8));LinearLayout.LayoutParams queryLp=new LinearLayout.LayoutParams(dp(76),-2);queryLp.leftMargin=dp(8);searchRow.addView(query,queryLp);filters.addView(searchRow);
        LinearLayout list=card(root);TextView heading=text("记录列表",17,INK);heading.setTypeface(null,android.graphics.Typeface.BOLD);if(Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);list.addView(heading);LinearLayout rows=new LinearLayout(this);rows.setOrientation(LinearLayout.VERTICAL);list.addView(rows);LinearLayout paging=new LinearLayout(this);Button previous=new Button(this),next=new Button(this);previous.setText("上一页");next.setText("下一页");
        for(Button button:new Button[]{previous,next}){styleButton(button,false);LinearLayout.LayoutParams pageLp=new LinearLayout.LayoutParams(0,-2,1);if(button==next)pageLp.leftMargin=dp(8);paging.addView(button,pageLp);}
        paging.setPadding(0,dp(16),0,0);
        list.addView(paging);
        Runnable load=new Runnable(){
            @Override public void run(){
                if(destroyed||version!=pageVersion)return;
                if(!foreground){resumeRecordQuery=this;return;}
                if(pendingApply[0]){pendingApply[0]=false;query.setEnabled(true);query.performClick();return;}
                read(pages.begin(runtime.recordScope(),applied,appliedScenic[0],selectedPage[0],SystemClock.elapsedRealtime()));
            }
            private void read(TerminalRecordPages.Request request){
                query.setEnabled(false);query.setText("查询中");previous.setEnabled(false);next.setEnabled(false);
                status.setText("");period.setText(request.filters[0]+" 至 "+request.filters[1]);
                if(request.key.isEmpty()){for(TextView metric:metrics)metric.setText("—");}
                heading.setText("正在读取记录");rows.removeAllViews();rows.addView(text("正在查询…",13,MUTED));
                String[] filter=request.filters;
                runtime.records(filter[0],filter[1],filter[2],filter[3],filter[4],request.scenic,request.page,request.key,(data,error)->{
                    if(destroyed||version!=pageVersion||!pages.current(request))return;
                    if(!foreground){resumeRecordQuery=this;return;}
                    query.setEnabled(true);query.setText("查询");
                    if(pendingApply[0]){pendingApply[0]=false;query.performClick();return;}
                    rows.removeAllViews();
                    JSONObject counts=data==null?null:data.optJSONObject("counts");
                    JSONArray choices=data==null?null:data.optJSONArray("scenics");
                    JSONArray items=data==null?null:data.optJSONArray("items");
                    long total=data==null?-1:data.optLong("total",-1);
                    boolean unchanged=data!=null&&data.optBoolean("summaryUnchanged");
                    String currentScope=runtime.recordScope();
                    long now=SystemClock.elapsedRealtime();
                    if(error==null&&unchanged&&items!=null&&items.length()<=20){
                        TerminalRecordPages.Request refresh=pages.refreshExpired(request,currentScope,
                            data.optInt("page"),total,data.optString("summaryKey"),now);
                        if(refresh!=null){read(refresh);return;}
                    }
                    if(error!=null||items==null||items.length()>20||!pages.accept(request,currentScope,
                        data.optInt("page"),total,data.optString("summaryKey"),unchanged,counts!=null&&choices!=null,now)){
                        pages.clear();
                        for(TextView metric:metrics)metric.setText("—");
                        heading.setText("记录读取失败");
                        rows.addView(text(error==null?"记录或查询范围已变化，请重新查询":error,14,0xffba522d));
                        rows.addView(text("请检查连接后重新查询，当前空列表不代表没有记录。",14,MUTED));
                        appliedScenic[0]=0;scenicIds.clear();scenicIds.add(0L);
                        scenic.setAdapter(filterAdapter(new String[]{"全部景区"}));
                        return;
                    }
                    if(!unchanged){
                        TerminalAdmissionView.bind(metrics,counts);
                        if(!TerminalAdmissionView.valid(counts))status.setText("入园统计暂不可用，请更新平台后重试");
                        java.util.ArrayList<String> labels=new java.util.ArrayList<>();labels.add("全部景区");
                        scenicIds.clear();scenicIds.add(0L);
                        for(int i=0;i<choices.length();i++){
                            JSONObject choice=choices.optJSONObject(i);
                            if(choice!=null){scenicIds.add(choice.optLong("id"));labels.add(choice.optString("name"));}
                        }
                        scenic.setAdapter(filterAdapter(labels));
                        scenic.setSelection(Math.max(0,scenicIds.indexOf(request.scenic)));
                    }
                    heading.setText("记录列表（"+total+"条） · 第"+request.page+"页");
                    if(items.length()==0)rows.addView(text(total==0?"所选条件下暂无记录":"当前页已无记录，请返回上一页",14,MUTED));
                    else for(int i=0;i<items.length();i++){JSONObject item=items.optJSONObject(i);if(item!=null)recordRow(rows,item);}
                    previous.setEnabled(request.page>1);next.setEnabled(request.page<100000&&request.page*20L<total);
                });
            }
        };
        query.setOnClickListener(v->{
            if(dates[0].compareTo(dates[1])>0){status.setText("开始日期不能晚于结束日期");return;}
            int oi=outcome.getSelectedItemPosition(),ri=receipt.getSelectedItemPosition(),si=scenic.getSelectedItemPosition();
            if(oi<0||ri<0||si<0||si>=scenicIds.size()){status.setText("请选择有效查询条件");return;}
            pages.clear();
            applied[0]=dates[0];applied[1]=dates[1];applied[2]=outcomes[oi];applied[3]=receipts[ri];
            applied[4]=search.getText().toString().trim();appliedScenic[0]=scenicIds.get(si);selectedPage[0]=1;
            load.run();
        });
        previous.setOnClickListener(v->{selectedPage[0]--;load.run();});
        next.setOnClickListener(v->{selectedPage[0]++;load.run();});
        search.setOnEditorActionListener((v,id,event)->{
            if(id!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)return false;
            if(query.isEnabled())query.performClick();else pendingApply[0]=true;
            return true;
        });
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        android.widget.AdapterView.OnItemSelectedListener applySelection=new android.widget.AdapterView.OnItemSelectedListener(){
            public void onNothingSelected(android.widget.AdapterView<?> parent){}
            public void onItemSelected(android.widget.AdapterView<?> parent,android.view.View view,int position,long id){
                int oi=outcome.getSelectedItemPosition(),ri=receipt.getSelectedItemPosition(),si=scenic.getSelectedItemPosition();
                if(oi<0||ri<0||si<0||si>=scenicIds.size())return;
                if(outcomes[oi].equals(applied[2])&&receipts[ri].equals(applied[3])&&scenicIds.get(si)==appliedScenic[0])return;
                if(query.isEnabled())query.performClick();else pendingApply[0]=true;
            }
        };
        outcome.setOnItemSelectedListener(applySelection);receipt.setOnItemSelectedListener(applySelection);scenic.setOnItemSelectedListener(applySelection);
        for(int i=0;i<4;i++){
            final int index=i;Button button=new Button(this);shortcuts[i]=button;button.setText(names[i]);styleButton(button);button.setTextSize(15);button.setPadding(0,dp(10),0,dp(10));
            LinearLayout.LayoutParams shortcutLp=new LinearLayout.LayoutParams(0,-2,1);
            if(i!=0&&(i!=2||secondRow==quick))shortcutLp.leftMargin=dp(8);
            (i<2?quick:secondRow).addView(button,shortcutLp);
            button.setOnClickListener(v->{
                Calendar now=platformCalendar();
                if(index<3){
                    dates[1]=runtime.platformDay();dates[0]=runtime.platformDay(index==0?0:index==1?6:29);
                    selectRecordRange(shortcuts,index);
                    if(query.isEnabled())query.performClick();else pendingApply[0]=true;
                    return;
                }
                DatePickerDialog from=new DatePickerDialog(this,dialogTheme(),(d,y,m,day)->{
                    if(version!=pageVersion||!runtime.hasSession())return;
                    String start=String.format(Locale.US,"%04d-%02d-%02d",y,m+1,day);
                    DatePickerDialog to=new DatePickerDialog(this,dialogTheme(),(dd,yy,mm,dy)->{
                        if(version!=pageVersion||!runtime.hasSession())return;
                        String end=String.format(Locale.US,"%04d-%02d-%02d",yy,mm+1,dy);
                        if(start.compareTo(end)>0){status.setText("开始日期不能晚于结束日期，请重新选择");return;}
                        dates[0]=start;dates[1]=end;selectRecordRange(shortcuts,index);
                        if(query.isEnabled())query.performClick();else pendingApply[0]=true;
                    },now.get(Calendar.YEAR),now.get(Calendar.MONTH),now.get(Calendar.DAY_OF_MONTH));
                    to.setTitle("结束日期");to.getDatePicker().setMaxDate(now.getTimeInMillis());showSessionDialog(to);
                },now.get(Calendar.YEAR),now.get(Calendar.MONTH),now.get(Calendar.DAY_OF_MONTH));
                from.setTitle("开始日期");from.getDatePicker().setMaxDate(now.getTimeInMillis());showSessionDialog(from);
            });
        }
        selectRecordRange(shortcuts,0);
        query.performClick();
    }
    private void showStatistics(){
        LinearLayout root=page("景区入园统计");pageBack=this::showMaintenance;int version=pageVersion;status.setText("仅统计本账号核验通过和归属本账号的人工补录。");
        LinearLayout filters=card(root);label(filters,"选择日期范围");
        Button from=new Button(this),to=new Button(this);
        from.setText(runtime.platformDay(6));to.setText(runtime.platformDay());styleButton(from,false);styleButton(to,false);
        LinearLayout range=new LinearLayout(this);boolean stack=compact();
        if(stack)range.setOrientation(LinearLayout.VERTICAL);
        for(Button field:new Button[]{from,to}){
            LinearLayout group=new LinearLayout(this);group.setOrientation(LinearLayout.VERTICAL);
            String label=field==from?"开始日期":"结束日期";
            group.addView(text(label,14,MUTED));group.addView(field);
            LinearLayout.LayoutParams dim=new LinearLayout.LayoutParams(stack?-1:0,-2,stack?0:1);
            if(field==to&&!stack)dim.leftMargin=dp(10);range.addView(group,dim);
        }
        filters.addView(range);
        LinearLayout quick=new LinearLayout(this);filters.addView(quick);
        Button query=action(root,"查询入园统计",()->{},true);
        LinearLayout results=new LinearLayout(this);results.setOrientation(LinearLayout.VERTICAL);root.addView(results);
        android.view.View.OnClickListener date=v->{
            Button button=(Button)v;String[] parts=button.getText().toString().split("-");
            DatePickerDialog dialog=new DatePickerDialog(this,dialogTheme(),(picker,y,m,d)->{
                if(version!=pageVersion||!runtime.hasSession())return;
                button.setText(String.format(Locale.US,"%04d-%02d-%02d",y,m+1,d));
                results.removeAllViews();status.setText("日期已更改，请点击查询入园统计");
            },Integer.parseInt(parts[0]),Integer.parseInt(parts[1])-1,Integer.parseInt(parts[2]));
            dialog.getDatePicker().setMaxDate(platformCalendar().getTimeInMillis());showSessionDialog(dialog);
        };
        from.setOnClickListener(date);to.setOnClickListener(date);
        String[] shortcuts={"今天","近7天","近30天"};int[] days={0,6,29};
        for(int i=0;i<3;i++){
            final int offset=days[i];TextView link=text(shortcuts[i],15,BLUE);
            link.setGravity(Gravity.CENTER);link.setPadding(dp(3),dp(12),dp(3),dp(12));describeAction(link,shortcuts[i]);
            link.setBackground(interactiveBackground(0xfff1f6ff,0,0xffe0ecff,BLUE));
            LinearLayout.LayoutParams quickLp=new LinearLayout.LayoutParams(0,-2,1);if(i>0)quickLp.leftMargin=dp(8);
            quick.addView(link,quickLp);
            link.setOnClickListener(v->{to.setText(runtime.platformDay());from.setText(runtime.platformDay(offset));query.performClick();});
        }
        class CalendarQuery {
            final TerminalRecordPages pages=new TerminalRecordPages();
            TextView[] values;
            LinearLayout daily;
            boolean busy;

            void lock(boolean loading){
                busy=loading;
                query.setEnabled(!loading);
                query.setText(loading?"正在查询…":"查询入园统计");
                from.setEnabled(!loading);
                to.setEnabled(!loading);
                for(int i=0;i<quick.getChildCount();i++)quick.getChildAt(i).setEnabled(!loading);
            }

            void clear(){
                pages.clear();
                results.removeAllViews();
                values=null;
                daily=null;
            }

            void request(int target){
                if(busy||destroyed||version!=pageVersion)return;
                String start=from.getText().toString(),end=to.getText().toString();
                if(target==1&&start.compareTo(end)>0){
                    clear();status.setText("开始日期不能晚于结束日期，请重新选择");return;
                }
                read(pages.begin(runtime.recordScope(),new String[]{start,end},0,target,SystemClock.elapsedRealtime()));
            }

            void read(TerminalRecordPages.Request request){
                if(!foreground){resumeRecordQuery=()->read(request);return;}
                lock(true);
                if(daily!=null)daily.removeAllViews();
                if(request.key.isEmpty())results.removeAllViews();
                status.setText("正在读取平台统计…");
                String start=request.filters[0],end=request.filters[1];
                runtime.statistics(start,end,request.page,request.key,(data,error)->{
                    if(destroyed||version!=pageVersion||!pages.current(request))return;
                    if(!foreground){resumeRecordQuery=()->read(request);return;}
                    lock(false);
                    if(error!=null||data==null){
                        clear();
                        status.setText(error==null?"统计读取失败，请重新查询":TerminalMessages.friendly(error));
                        return;
                    }
                    long now=SystemClock.elapsedRealtime();
                    String scope=runtime.recordScope(),key=data.optString("summaryKey");
                    long days=data.optLong("total",-1);
                    int page=data.optInt("page");
                    boolean unchanged=data.optBoolean("summaryUnchanged");
                    JSONArray items=data.optJSONArray("items");
                    if(unchanged){
                        TerminalRecordPages.Request refresh=pages.refreshExpired(request,scope,page,days,key,now);
                        if(refresh!=null){read(refresh);return;}
                    }
                    if(!TerminalAdmissionView.validPage(data,start,end,items)||
                            (unchanged&&(values==null||daily==null))||
                            !pages.accept(request,scope,page,days,key,unchanged,TerminalAdmissionView.valid(data),now)){
                        clear();
                        status.setText(data.has("page")?"统计或查询范围已变化，请重新查询":"请更新平台后重新查询入园统计");
                        return;
                    }
                    status.setText("仅统计本账号核验通过和归属本账号的人工补录。");
                    if(!unchanged){
                        results.removeAllViews();
                        LinearLayout total=card(results);
                        label(total,start.equals(end)?start:start+" 至 "+end);
                        values=TerminalAdmissionView.addTotals(total);
                        TerminalAdmissionView.bind(values,data);
                        total.addView(text("同一范围内，每人每天计 1 人，次日重新计数。",14,MUTED));
                        daily=card(results);
                    }
                    int last=(int)((days+19)/20);
                    summaryHeader(daily,"按日明细",last==1?"共 "+days+" 天":"第 "+page+" / "+last+" 页");
                    TerminalAdmissionView.addDays(daily,items);
                    if(last>1){
                        LinearLayout nav=new LinearLayout(TerminalEntryActivity.this);
                        nav.setPadding(0,dp(12),0,0);
                        for(int delta:new int[]{-1,1}){
                            Button button=new Button(TerminalEntryActivity.this);
                            styleButton(button,false);
                            button.setText(delta<0?"上一页":"下一页");
                            button.setEnabled(page+delta>0&&page+delta<=last);
                            button.setOnClickListener(v->request(page+delta));
                            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);
                            if(delta>0)lp.leftMargin=dp(8);
                            nav.addView(button,lp);
                        }
                        daily.addView(nav);
                    }
                    results.post(()->{
                        if(!destroyed&&version==pageVersion&&pages.current(request)&&results.isAttachedToWindow()){
                            results.requestRectangleOnScreen(new android.graphics.Rect(0,0,results.getWidth(),dp(180)),true);
                        }
                    });
                });
            }
        }
        CalendarQuery calendar=new CalendarQuery();
        query.setOnClickListener(v->{if(!calendar.busy){calendar.clear();calendar.request(1);}});
        query.performClick();
    }
    @Override public void status(String value,boolean ready,boolean hasSession){
        if(destroyed)return;
        if(appUpdater!=null)appUpdater.sessionChanged();
        if(foreground&&!isFinishing())TerminalSyncService.ensureStarted(this,runtime,false);
        if(modeDialog!=null&&(runtime.verifyModes()!=VerifyMode.CHOOSE||!runtime.canStartScan()||runtime.hasReview()))dismissModeDialog();
        if(scanPage&&foreground&&runtime.hasSession()&&!runtime.verifyModes().allows(scanMode)){
            stopSpeech();
            showAccount();
            Toast.makeText(this,"当前核验模式已被平台关闭，请重新开始核验",Toast.LENGTH_LONG).show();
        }
        if((!runtime.hasSession()||runtime.exitingSession())&&reauthDialog!=null)reauthDialog.dismiss();
        applyAppConfig();updateStaffNotice();promptRequiredUpdate();promptExpiredAccount();if(voicePlayer.busy()&&!voiceEnabled())stopSpeech();updateVoiceStatus();lastState=value;if(maintenancePage){updateMaintenanceConnection(runtime.communicationStatus());status.setText(ready?"":TerminalMessages.friendly(value));showMaintenanceCounts(runtime.uiProfile());}if(syncPage){status.setText(TerminalMessages.friendly(value));updateSync();}
        if(loginPage){
            if(loginButton!=null)loginButton.setEnabled(loginAllowed());
            if(loginConnection!=null)loginConnection.setText(loginConnectionLabel());
            String restoring=runtime.sessionRestoreBlock();
            if(!restoring.isEmpty()){status.setText(restoring);loginRestoreMessage=restoring;}
            else if(!loginRestoreMessage.isEmpty()){if(loginRestoreMessage.contentEquals(status.getText()))status.setText("");loginRestoreMessage="";}
            if(resumeRestoredAccount())return;
        }
        if(returnAfterRelease())return;
        if(accountPage){JSONObject p=runtime.uiProfile();refreshAlgorithmStatus(license.state());if(homeChips!=null)homeChips[1].setText(connectionLabel());if(homeAccount!=null)homeAccount.setText(p.optString("scenicName","等待景区同步")+" · "+p.optString("accountName","等待账号同步"));if(startButton!=null){startButton.setText(homeAction());startButton.setEnabled(true);}}
        progressPendingStart();
        if(resultPage){
            updateResultReceipt();
            updateContinueVerification();
        }
        if(scanPage){
            updateScanReadiness(value,runtime.ready());
            showPausedDenial();
        }
    }
    private void updateScanReadiness(String value,boolean ready){
        // The runtime pauses when the route changes. A delayed UI callback
        // may already see the next route's healthy heartbeat.
        if((scanState==ScanState.RUNNING||scanState==ScanState.STARTING)&&scanOwnerChanged()){
            if(camera!=null)camera.stop();
            if(cameraPreview!=null)cameraPreview.setVisibility(android.view.View.INVISIBLE);
            setScanState(ScanState.PAUSED);
            resultView.setText("核验已暂停");
            diagnosticView.setText("账号或网络已变化，就绪后请重新开始核验。");
            return;
        }
        boolean precheck=!ready&&runtime.preparingScan();
        if(scanState==ScanState.RUNNING&&precheck!=precheckVisible&&(precheck||ready)
                &&!runtime.waitingForDecision()&&!waitingForLiveReceipt&&clearLiveResult==null){
            // A warm camera stays open. Only the runtime can promote a fresh
            // frame to full verification after the approved heartbeat.
            renderScanPrompt(precheck);
        }
        if(waitingForLiveReceipt&&ready&&!runtime.hasReview()&&scanState==ScanState.RUNNING&&clearLiveResult==null){
            waitingForLiveReceipt=false;
            resumeContinuousPrompt();
        }
        if(!ready&&runtime.waitingForDecision()&&scanState==ScanState.RUNNING&&scanMode==VerifyMode.CONTINUOUS){
            waitingForLiveReceipt=true;
            if(clearLiveResult==null){
                resultView.setText("正在确认上一笔记录");
                diagnosticView.setText("请稍候，确认后自动继续");
            }
        }
        if(!ready&&!precheck&&!runtime.waitingForDecision()){
            if(camera!=null)camera.stop();
            if(cameraPreview!=null)cameraPreview.setVisibility(android.view.View.INVISIBLE);
            setScanState(ScanState.UNAVAILABLE);
            if(resultView!=null)resultView.setText(runtime.loginExpired()?"登录已过期，核验已暂停":"核验已暂停");
            if(diagnosticView!=null)diagnosticView.setText(value!=null&&value.startsWith("正在加载本地特征")
                ?"暂不可核验，请在维护中查看设备状态。":TerminalMessages.friendly(value));
        }else if((ready||precheck)&&scanState==ScanState.UNAVAILABLE){
            setScanState(ScanState.PAUSED);
            if(resultView!=null)resultView.setText(precheck?"可开始人脸预检":"平台已就绪");
            if(diagnosticView!=null)diagnosticView.setText("点击开始核验后重新打开相机。");
        }
        if(startButton!=null)startButton.setEnabled((ready||precheck||runtime.waitingForDecision())&&scanState!=ScanState.STARTING);
        updateRescanButton();
        updateStaffNotice();
    }
    private boolean scanOwnerChanged(){
        return scanNetwork!=runtime.startNetworkGeneration()||!scanSession.equals(runtime.currentSessionId());
    }
    private void renderScanPrompt(boolean precheck){
        precheckVisible=precheck;
        boolean continuous=scanMode==VerifyMode.CONTINUOUS;
        resultView.setTextColor(precheck?0xff8f3e13:0xff162741);
        resultView.setText(precheck?"人脸预检中，暂勿放行":continuous?"连续核验中":"正在核验");
        diagnosticView.setText(precheck?"请正对镜头，就绪后自动核验":continuous?"请逐一正对镜头，换人后自动核验":"请正对镜头，保持面部无遮挡");
    }
    @Override public void diagnostics(String value){
        if(destroyed||!foreground||!scanPage||diagnosticView==null||scanState!=ScanState.RUNNING||scanOwnerChanged())return;
        if(waitingForLiveReceipt)return;
        if(scanMode==VerifyMode.CONTINUOUS&&"人员重复扫描".equals(value)){
            showRepeatedScan();
            return;
        }
        if(clearLiveResult!=null)return;
        updateRescanButton();
        if(scanMode==VerifyMode.CONTINUOUS&&nextVisitorPending){
            showNextVisitorIfReady();
            if(nextVisitorPending)return;
        }
        diagnosticView.setText(value);
    }
    @Override public void communication(String value){if(!destroyed&&communication!=null){if(connectionState!=null)connectionState.setText(runtime.platformReachability());if(registrationState!=null)registrationState.setText(value.replace("平台通信：",""));if(loginConnection!=null)loginConnection.setText(loginConnectionLabel());if(deviceNameView!=null)deviceNameView.setText(runtime.deviceName());communication.setText(TerminalMessages.friendly(value));updateMaintenanceConnection(value);if(accountPage&&homeChips!=null)homeChips[1].setText(connectionLabel());}}
    private android.media.AudioManager audioManager(){return (android.media.AudioManager)getSystemService(AUDIO_SERVICE);}
    private void stopSpeech(){
        if(voicePlayer!=null&&voicePlayer.busy()){
            voicePlayer.stop();
            speechStatus="播报已停止";
        }
    }

    private boolean voiceEnabled(){
        return foreground&&!destroyed&&runtime.hasSession()&&!runtime.exitingSession()
                &&!runtime.loginExpired()&&localVoice()&&runtime.voiceAllowed();
    }

    private String volumeLabel(){
        android.media.AudioManager audio=audioManager();
        if(audio==null)return "无法读取媒体音量";
        int level=audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
        return level==0?"媒体已静音，请按音量键调高":
                "媒体音量 "+level+" / "+audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
    }

    private String voiceDetails(){
        return "本机播报："+(localVoice()?"已开启":"已关闭")+"\n平台播报："+(runtime.voiceAllowed()?"允许":"已关闭")+
                "\n内置普通话女声\n"+volumeLabel()+(speechStatus.isEmpty()?"":"\n"+speechStatus);
    }

    private final java.util.List<Runnable> voiceRows=new java.util.ArrayList<>();
    private void updateVoiceStatus(){
        if(voiceStatusView==null)return;
        String message=!runtime.voiceAllowed()?"平台已关闭语音播报":!localVoice()?"本机已关闭语音播报":speechStatus;
        String line=volumeLabel()+(message.isEmpty()?"":"\n"+message);
        if(!line.contentEquals(voiceStatusView.getText()))voiceStatusView.setText(line);
        for(Runnable refresh:voiceRows)refresh.run();
    }

    private void speakResult(String type,String words,boolean open){
        // Even a silent refusal must interrupt the preceding visitor's audio.
        playVoice(TerminalVoice.decision(type,words,open),false);
    }

    private void playVoice(TerminalVoice.Clip clip,boolean preview){
        stopSpeech();
        if(clip==null||!voiceEnabled()){
            updateVoiceStatus();
            return;
        }
        int page=pageVersion;
        String session=runtime.currentSessionId();
        speechStatus=preview?"正在试听":"正在播报";
        updateVoiceStatus();
        voicePlayer.play(clip,new TerminalPromptPlayer.Listener(){
            public boolean canPlay(){
                return page==pageVersion&&voiceEnabled()&&session.equals(runtime.currentSessionId());
            }
            public void finished(String error){
                if(destroyed||page!=pageVersion)return;
                speechStatus=error==null?(preview?"试听结束":"播报结束"):error;
                updateVoiceStatus();
                if(!preview&&error==null)showNextVisitorIfReady();
            }
        });
    }
    private void addVoiceToggle(LinearLayout box){
        LinearLayout line=new LinearLayout(this);line.setGravity(android.view.Gravity.CENTER_VERTICAL);TextView title=text("开启语音播报",16,INK);line.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        Switch toggle=new Switch(new android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Light_NoActionBar));toggle.setText("");toggle.setShowText(false);toggle.setSwitchMinWidth(dp(52));toggle.setMinHeight(dp(48));toggle.setChecked(localVoice());toggle.setContentDescription("开启或关闭本机核验语音");
        int[][] states={new int[]{android.R.attr.state_checked},new int[]{}};
        // Drawable tinting supports API 21; Switch tint setters require API 23.
        // Mutate each instance so the colors cannot affect another control.
        android.graphics.drawable.Drawable thumb=toggle.getThumbDrawable(),track=toggle.getTrackDrawable();
        if(thumb!=null)thumb.mutate().setTintList(new android.content.res.ColorStateList(states,new int[]{BLUE,0xff8995a5}));
        if(track!=null)track.mutate().setTintList(new android.content.res.ColorStateList(states,new int[]{0xff9bc5ff,0xffd7dfe9}));
        line.addView(toggle,new LinearLayout.LayoutParams(-2,-2));box.addView(line,new LinearLayout.LayoutParams(-1,-2));toggle.setOnCheckedChangeListener((v,on)->{getSharedPreferences("terminal_audio",MODE_PRIVATE).edit().putBoolean("enabled",on).apply();if(!on)stopSpeech();speechStatus="";updateVoiceStatus();});title.setOnClickListener(v->toggle.setChecked(!toggle.isChecked()));
    }
    private void showRepeatedScan(){
        if(!foreground||!runtime.ready()||runtime.hasReview()||runtime.waitingForDecision())return;
        clearContinuousFeedback();
        if(voicePlayer.busy())stopSpeech();
        JSONObject item=runtime.feedbackMessage("repeat");
        String prompt=item==null?"人员重复扫描":item.optString("text","人员重复扫描");
        resultView.setTextColor(0xff8c3a0b);
        nextVisitorPending=true;
        if(liveBanner!=null)liveBanner.setVisibility(android.view.View.GONE);
        resultView.setText(prompt);
        diagnosticView.setText("未重复计次。请换人，或点「同一人重扫」重新核验");
        if(localVoice()&&runtime.voiceAllowed())
            speakResult("repeat",item==null?"人员重复扫描":item.optString("speech"),false);
    }
    private void voiceSample(LinearLayout group,TerminalVoice prompt){
        LinearLayout row=new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0,dp(12),0,dp(12));
        row.setMinimumHeight(dp(64));
        LinearLayout copy=new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        copy.setPadding(0,0,dp(12),0);
        copy.addView(text(prompt.title,16,INK));
        TextView words=text("",14,MUTED);
        words.setPadding(0,dp(4),0,0);
        copy.addView(words);
        row.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
        TextView hint=text("试听",16,BLUE);
        row.addView(hint);
        describeAction(row,"试听"+prompt.title);
        row.setBackgroundResource(android.R.drawable.list_selector_background);
        row.setOnClickListener(v->playVoice(sampleClip(prompt),true));
        voiceRows.add(()->{
            TerminalVoice.Clip clip=sampleClip(prompt);
            boolean enabled=clip!=null&&localVoice()&&runtime.voiceAllowed();
            row.setEnabled(enabled);
            String line=clip==null?"后台已将此项静音":clip.words;
            if(!line.contentEquals(words.getText())){
                words.setText(line);
                row.setContentDescription(prompt.title+"，"+line+"，试听");
            }
            String button=enabled?"试听":"已静音";
            if(!button.contentEquals(hint.getText())){
                hint.setTextColor(enabled?BLUE:MUTED);
                hint.setText(button);
            }
        });
        group.addView(row,new LinearLayout.LayoutParams(-1,-2));
    }

    private TerminalVoice.Clip sampleClip(TerminalVoice prompt){
        JSONObject item=runtime.feedbackMessage(prompt.key);
        return item==null?prompt.primary:prompt.select(item.optString("speech"));
    }

    private void showVoiceSettings(){
        LinearLayout root=page("语音播报设置");
        pageBack=this::showMaintenance;
        status.setText("");
        speechStatus="";
        LinearLayout box=card(root);
        label(box,"内置普通话女声");
        addVoiceToggle(box);
        voiceStatusView=text("",14,MUTED);
        voiceStatusView.setPadding(0,dp(10),0,dp(8));
        box.addView(voiceStatusView);
        Button listen=action(box,"试听语音",()->playVoice(TerminalVoice.TEST,true),true);
        voiceRows.add(()->listen.setEnabled(localVoice()&&runtime.voiceAllowed()));
        box.addView(text("用手机音量键调节声音。已连接蓝牙时，声音可能从蓝牙设备播放。",14,MUTED));
        LinearLayout group=null;
        for(TerminalVoice prompt:TerminalVoice.values()){
            if(prompt==TerminalVoice.PASS||prompt==TerminalVoice.NOT_OPEN||prompt==TerminalVoice.NETWORK){
                group=card(root);
                label(group,prompt==TerminalVoice.PASS?"现场核验":prompt==TerminalVoice.NOT_OPEN?"年票与入园":"网络与设备");
            }else divider(group);
            voiceSample(group,prompt);
        }
        root.addView(text("各项使用内置录音。后台可单独静音，未收录的新说法按核验类型播报。",14,MUTED));
        updateVoiceStatus();
    }
    private void updateResultReceipt(){
        if(resultReceipt==null||displayedOutcome==null)return;
        JSONObject current=runtime.outcome();
        String event=displayedOutcome.optString("eventId");
        if(!event.isEmpty()&&event.equals(current.optString("eventId"))
                &&(current.optBoolean("confirmed")||!displayedOutcome.optBoolean("confirmed")))
            displayedOutcome=current;
        boolean confirmed=displayedOutcome.optBoolean("confirmed");
        String text=event.isEmpty()?"未生成记录":confirmed?"平台已确认":
            displayedOutcome.optBoolean("persisted")?"平台已保存，确认中":"等待平台确认";
        resultReceipt.setText(text);
        resultReceipt.setTextColor(confirmed?SUCCESS:ALERT);
        if(retryReceipt!=null)retryReceipt.setVisibility(!event.isEmpty()&&!confirmed?android.view.View.VISIBLE:android.view.View.GONE);
    }
    @Override public boolean result(String value,String voice,boolean open,String type){
        if(destroyed||!foreground||!scanPage)return false;
        if(!runtime.verifyModes().allows(scanMode)||runtime.preparingScan()||scanOwnerChanged())return false;
        if("guidance".equals(type)){
            if(scanMode==VerifyMode.CONTINUOUS){
                clearContinuousFeedback();stopSpeech();resultView.setTextColor(0xff162741);updateRescanButton();
                diagnosticView.setText("请正对镜头，保持面部无遮挡");
            }
            resultView.setText(value);return true;
        }
        JSONObject record=runtime.outcome();
        if(scanMode==VerifyMode.CONTINUOUS&&scanState==ScanState.RUNNING&&liveBanner!=null
                &&!"review".equals(type)&&!"network".equals(type)&&!"sdk".equals(type)
                &&!"APP_POLICY_BLOCKED".equals(record.optString("reason"))){
            renderContinuousResult(value,voice,open,type);
        }else renderResult(value,voice,open,type,record);
        return true;
    }
    private void renderResult(String value,String voice,boolean open,String type,JSONObject record){
        LinearLayout root=page("核验结果",false);
        speakResult(type,voice,open);
        displayedOutcome=record;
        boolean review="review".equals(type),reviewedPass="reviewedPass".equals(type);
        int tone=open?SUCCESS:reviewedPass?BLUE:ALERT;
        int tint=open?0xffe7f6ef:reviewedPass?0xffebf2ff:0xfffff2e8;
        LinearLayout outcome=card(root);
        TerminalIconView badge=new TerminalIconView(this,open?"check":reviewedPass?"record":review?"clock":"alert",tone);
        badge.setBackground(background(tint,0));
        LinearLayout.LayoutParams badgeSize=new LinearLayout.LayoutParams(dp(44),dp(44));
        badgeSize.gravity=Gravity.CENTER_HORIZONTAL;
        outcome.addView(badge,badgeSize);
        String heading=review?"核验结果待确认":reviewedPass?"平台已记录通过":
            "noMatch".equals(type)?"人员不存在":TerminalResultType.title(type);
        TextView title=text(heading,26,tone);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        title.setTypeface(null,android.graphics.Typeface.BOLD);
        title.setPadding(0,dp(12),0,0);
        outcome.addView(title,new LinearLayout.LayoutParams(-1,-2));
        String detail=TerminalDecisionText.resultDetail(type,value);
        if(!detail.isEmpty()){
            TextView description=text(detail,16,INK);
            description.setGravity(Gravity.CENTER_HORIZONTAL);
            description.setPadding(0,dp(8),0,0);
            outcome.addView(description,new LinearLayout.LayoutParams(-1,-2));
        }
        String guidance=TerminalDecisionText.resultGuidance(type,record.optBoolean("matchedFace"));
        if(!guidance.isEmpty()){
            TextView next=text(guidance,16,INK);
            next.setPadding(dp(12),dp(9),dp(12),dp(9));
            next.setBackground(background(PAGE,0));
            LinearLayout.LayoutParams space=new LinearLayout.LayoutParams(-1,-2);
            space.topMargin=dp(12);
            outcome.addView(next,space);
        }

        LinearLayout facts=card(root);
        TextView recordHeading=label(facts,"本次核验记录");
        if(open){
            // Keep the event and receipt controls, but never restore an old
            // green pass to the screen after a lock, app switch or interruption.
            retirePassBanner=()->{
                outcome.setVisibility(android.view.View.GONE);
                recordHeading.setText("上一笔核验记录 · 请勿重复放行");
            };
        }
        SimpleDateFormat fmt=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.CHINA);
        fmt.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        String occurred=record.optString("occurredAt");
        if(!occurred.isEmpty()){
            try{
                SimpleDateFormat utc=new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",Locale.US);
                utc.setTimeZone(TimeZone.getTimeZone("UTC"));
                row(facts,"核验时间",fmt.format(utc.parse(occurred)));
            }catch(java.text.ParseException ignored){row(facts,"核验时间","暂不可用");}
        }
        row(facts,"所属景区",runtime.uiProfile().optString("scenicName","待同步"));
        resultReceipt=row(facts,"记录状态","");
        if(!review&&!record.optString("eventId").isEmpty()){
            final String id=record.optString("eventId");
            retryReceipt=action(facts,"重新确认本次记录",()->{
                if(!resultPage||displayedOutcome==null||!id.equals(displayedOutcome.optString("eventId"))||displayedOutcome.optBoolean("confirmed"))return;
                if(runtime.loginExpired()){showReauthentication();return;}
                runtime.retryPendingAcknowledgement(id);
                resultReceipt.setText("正在确认，请勿重复刷脸");
                Button button=retryReceipt;button.setEnabled(false);
                button.postDelayed(()->{if(button==retryReceipt&&resultPage)button.setEnabled(true);},3000);
            },false);
        }
        updateResultReceipt();
        addSupport(root);

        if(review)pageActionPair("查看本次结果","返回首页",this::showRecoveryReview,this::showAccount,true);
        else {
            continueVerification=pageActionPair("继续核验","返回首页",()->{
                if(!resultPage)return;
                if(pendingStart!=null){cancelPendingStart();return;}
                if(!runtime.requiredUpdateVersion().isEmpty()){showAppUpdate();return;}
                if(runtime.loginExpired()){showReauthentication();return;}
                if(runtime.ready()&&!runtime.hasReview())showScan();
                else if(!runtime.hasReview())waitForStart(null);
            },this::showAccount,true)[0];
            updateContinueVerification();
        }
    }
    private void updateContinueVerification(){
        if(continueVerification==null)return;
        String label="继续核验";
        boolean enabled=true;
        if(!runtime.requiredUpdateVersion().isEmpty())label="下载更新";
        else if(runtime.loginExpired())label="重新验证账号";
        else if(runtime.hasReview()||(!runtime.ready()&&displayedOutcome!=null&&
                !displayedOutcome.optString("eventId").isEmpty()&&!displayedOutcome.optBoolean("confirmed"))){
            label="本次记录确认中";
            enabled=false;
        }else if(pendingStart!=null)label="取消启动";
        else if(scanMode==VerifyMode.SINGLE&&runtime.verifyModes()==VerifyMode.CONTINUOUS)label="开始连续核验";
        continueVerification.setText(label);
        continueVerification.setEnabled(enabled);
    }
    @Override public void onBackPressed(){
        if(diagnosticsPage){
            if(!runtime.hasSession())showLogin();
            else if(diagnosticsReturn!=null)diagnosticsReturn.run();
            else showAccount();
            return;
        }
        if(pageBack!=null){
            if(runtime.hasSession()||!pageOpenedWithSession)pageBack.run();else showLogin();
            return;
        }
        if(activationPage){if(runtime.hasSession())showAccount();else showLogin();return;}
        if(scanPage||resultPage||syncPage||maintenancePage){showAccount();return;}
        if(accountPage){moveTaskToBack(true);return;}
        if(runtime.hasSession()){showMaintenance();return;}
        super.onBackPressed();
    }
    @Override protected void onRestart(){super.onRestart();currentLens.reset();}
    @Override protected void onResume() {
        super.onResume();
        foreground=true;
        runtime.foreground();
        returnAfterRelease();
        resumeOperations();
        if(relockOperations){
            relockOperations=false;
            if(runtime.hasSession())showMaintenance();
        }
        TerminalSyncService.ensureStarted(this,runtime,true);
        if(appUpdater!=null)appUpdater.resume();
        applyAppConfig();
        if(resumeRecordQuery!=null){Runnable resume=resumeRecordQuery;resumeRecordQuery=null;resume.run();}
        if(runtime.hasSession())license.refreshConfirmedAuthorization();
        resumeRestoredAccount();changed(license.state());updateVoiceStatus();
        if(refreshHomeStatistics!=null){main.removeCallbacks(refreshHomeStatistics);refreshHomeStatistics.run();}
        resumeSetup();
        if(refreshPermissions!=null)refreshPermissions.run();
        if(pendingConnectionCheck==null)startConnectionCheck();
        if(refreshDiagnostics!=null){main.removeCallbacks(refreshDiagnostics);refreshDiagnostics.run();}
        if(accountPage&&camera!=null&&cameraAllowed()&&runtime.recognitionNetworkBlock().isEmpty()){
            if(previewGuide!=null)previewGuide.setText("相机预览");
            camera.preview();
        }
        updateStaffNotice();promptRequiredUpdate();promptExpiredAccount();showPausedDenial();
    }
    @Override protected void onPause() {
        cancelConnectionCheck();
        cancelPendingStart();
        accessEpoch++;
        if(operationsPrompt!=null)operationsPrompt.dismiss();
        if(!operationsSession.isEmpty()&&!baiduSettingsOpen&&backupRequestPage<0){
            operationsSession="";
            relockOperations=true;
        }
        dismissModeDialog();
        foreground=false;
        if(appUpdater!=null)appUpdater.pause();
        if(retirePassBanner!=null){retirePassBanner.run();retirePassBanner=null;}
        cancelUpdateCheck();stopSpeech();if(refreshHomeStatistics!=null)main.removeCallbacks(refreshHomeStatistics);if(refreshDiagnostics!=null)main.removeCallbacks(refreshDiagnostics);
        if(camera!=null)camera.stop();runtime.pauseCamera();if(scanPage){setScanState(ScanState.PAUSED);if(resultView!=null)resultView.setText(runtime.hasReview()?"正在处理上一笔核验结果":"已暂停核验，返回后点击开始核验");}else if(startButton!=null)startButton.setText("开始核验");super.onPause();
    }
    @Override protected void onDestroy() {
        cancelConnectionCheck();
        if(replacementDialog!=null)replacementDialog.dismiss();
        cancelPendingStart();
        dismissSessionDialog();
        destroyed=true;if(reauthDialog!=null)reauthDialog.dismiss();if(appUpdater!=null)appUpdater.close();if(scanStartupTimeout!=null)main.removeCallbacks(scanStartupTimeout);resetBrandImages();if(brandImages!=null)brandImages.close();stopSpeech();if(refreshDiagnostics!=null)main.removeCallbacks(refreshDiagnostics);if(refreshHomeStatistics!=null)main.removeCallbacks(refreshHomeStatistics);adminWorker.shutdownNow();pageVersion++;if(license!=null)license.detach(this);runtime.detach(this);if(camera!=null)camera.stop();super.onDestroy();
    }
}
