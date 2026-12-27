package com.lingluren.yikatong.terminal;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ProgressBar;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicit, foreground self-update. Never opens a web page or clears application data. */
final class TerminalAppUpdater {
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private final Activity activity;
    private volatile boolean closed, cancelled;
    private volatile TerminalApkTransfer transfer;
    private AlertDialog progress, notice;
    private ProgressBar progressBar;
    private TextView progressText;
    // Only the UI thread owns dialogs and installation intents. A transfer may
    // finish with the screen off, while its Activity still exists.
    private ReadyAPK ready, awaitingPermission;
    private Runnable pendingResult;
    private boolean foreground=true;
    private int inspection;
    private volatile String owner;
    interface ConfigSource {JSONObject current();}
    interface SessionSource {String current();}
    private final ConfigSource source;
    private final SessionSource sessions;
    private final TerminalApkTransfer.RateProof rateProof;
    private static final class ReadyAPK {
        final File file;
        final String key;
        ReadyAPK(File file,String key){this.file=file;this.key=key;}
    }
    TerminalAppUpdater(Activity activity,ConfigSource source,TerminalApkTransfer.RateProof rateProof,SessionSource sessions){
        this.activity=activity;this.source=source;this.rateProof=rateProof;
        this.sessions=sessions;owner=sessions.current();
    }
    static String releaseKey(JSONObject config){
        return config.optString("latestVersion").trim()+"\n"+
            config.optString("updateSha256").trim().toLowerCase(Locale.ROOT)+"\n"+config.optString("updateUrl").trim();
    }
    interface CacheCallback {void done(boolean available);}
    void inspectDownloaded(JSONObject config,CacheCallback callback){
        if(closed||!foreground||activity.isFinishing())return;
        sessionChanged();
        owner=sessions.current();
        final int request=++inspection;
        final String hash=config.optString("updateSha256").trim().toLowerCase(Locale.ROOT),version=config.optString("latestVersion").trim();
        String key=releaseKey(config);
        new Thread(()->{
            ReadyAPK available=null;
            try{
                if(!RUNNING.get()&&hash.matches("[a-f0-9]{64}")){
                    File cached=new File(new File(activity.getCacheDir(),"app-updates"),"update-"+hash+".apk");
                    if(cached.isFile()&&hash.equals(sha256(cached))){
                        validate(cached,version);
                        if(key.equals(releaseKey(source.current())))available=new ReadyAPK(cached,key);
                    }
                }
            }catch(Exception ignored){}
            final ReadyAPK result=available;
            ui(()->{
                if(request!=inspection||!canPresent())return;
                if(result!=null)ready=result;
                callback.done(result!=null);
            });
        },"terminal-apk-cache-check").start();
    }
    void installReady(){install(ready);}
    void start(JSONObject config) {
        if(!canPresent())return;
        final String url=config.optString("updateUrl").trim();
        final String hash=config.optString("updateSha256").trim().toLowerCase(Locale.ROOT);
        final String version=config.optString("latestVersion").trim();
        JSONObject current=source.current();
        final String key=releaseKey(config);
        if(!key.equals(releaseKey(current))){message("发布版本已变化","请重新打开更新页面后下载。");return;}
        boolean resume=!current.optBoolean("apkResumeDisabled");
        if (!hash.matches("[a-f0-9]{64}") || version.isEmpty()) { message("更新信息不完整", "请管理员上传并发布 APK，平台需要提供版本号和 SHA256。"); return; }
        if (!RUNNING.compareAndSet(false,true)) { message("正在下载", "已有更新下载任务，请等待完成。"); return; }
        cancelled=false;ready=null;awaitingPermission=null;pendingResult=null;
        inspection++;
        LinearLayout box=new LinearLayout(activity);box.setOrientation(LinearLayout.VERTICAL);int pad=(int)(24*activity.getResources().getDisplayMetrics().density);box.setPadding(pad,pad/2,pad,pad);
        progressText=new TextView(activity);progressText.setTextSize(15);progressText.setTextColor(0xff536580);progressText.setText(resume?"正在连接，已有进度将继续下载":"正在连接，将从头下载安装包");box.addView(progressText);
        progressBar=new ProgressBar(new android.view.ContextThemeWrapper(activity,android.R.style.Theme_Material_Light),null,android.R.attr.progressBarStyleHorizontal);progressBar.setMax(100);progressBar.setIndeterminate(true);progressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xff247bfa));box.addView(progressBar,new LinearLayout.LayoutParams(-1,pad));
        progress=dialog().setTitle("更新至 "+version).setView(box).setCancelable(false).setNegativeButton("暂停下载",(d,w)->cancel()).create();progress.show();
        final AlertDialog active=progress;
        new Thread(()->download(url,hash,version,key,resume,active),"terminal-apk-update").start();
    }
    private void download(String raw,String hash,String version,String key,boolean resume,AlertDialog active) {
        File file=null;
        try {
            checkDownload(key);
            File dir=new File(activity.getCacheDir(),"app-updates");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建更新缓存目录");
            file=new File(dir,"update-"+hash+".apk");
            File[] old=dir.listFiles();if(old!=null)for(File f:old)if(f.isFile()&&!f.equals(file))f.delete();
            if(!file.isFile()||!hash.equals(sha256(file))){
                TerminalApkTransfer task=new TerminalApkTransfer();
                transfer=task;
                task.download(new URL(raw),file,resume,rateProof,()->checkDownload(key),
                    seconds->waitForDownloadQuota(key,seconds),this::reportProgress);
                checkDownload(key);
                if(!hash.equals(sha256(file))){file.delete();throw new IOException("安装包校验失败，请重新下载");}
            }
            validate(file,version);
            checkDownload(key);
            ReadyAPK result=new ReadyAPK(file,key);
            finishDownload(active,key,()->offerInstall(version,result));
        } catch(Exception e) {
            boolean replaced=!key.equals(releaseKey(source.current()));
            if(replaced&&file!=null)file.delete();
            boolean retained=!replaced&&resume&&file!=null&&file.isFile()&&file.length()>0;
            String reason=e.getMessage()==null?"网络或安装包读取失败":e.getMessage();
            finishDownload(active,key,()->message("更新未完成",reason+
                (retained?"\n已保留下载进度，重新点击更新即可继续。":"\n请重新打开更新页面。")));
        }finally {transfer=null;RUNNING.set(false);}
    }
    private void waitForDownloadQuota(String key,long seconds) throws Exception {
        long until=android.os.SystemClock.elapsedRealtime()+seconds*1000L;
        while(android.os.SystemClock.elapsedRealtime()<until){
            checkDownload(key);
            long remaining=until-android.os.SystemClock.elapsedRealtime();
            long displayed=Math.max(1,(remaining+999)/1000);
            ui(()->{if(canPresent()&&progress!=null)progressText.setText("服务器请求较多，"+displayed+" 秒后继续下载");});
            Thread.sleep(Math.max(1,Math.min(1000,remaining)));
        }
    }
    private void checkDownload(String key) throws IOException {
        if(cancelled||!sameSession())throw new IOException("下载已取消");
        if(!key.equals(releaseKey(source.current())))throw new IOException("平台已更换安装包，已停止旧版本下载");
    }
    private void reportProgress(long done,long length) {
        ui(()->{
            if(!canPresent()||progress==null)return;
            progressBar.setIndeterminate(length<=0);
            if(length>0)progressBar.setProgress((int)Math.min(100,done*100/length));
            progressText.setText(String.format(Locale.CHINA,length>0?"已下载 %.1f / %.1f MB":"已下载 %.1f MB",done/1048576.0,length/1048576.0));
        });
    }
    private AlertDialog.Builder dialog(){int theme=activity.getResources().getIdentifier("YktDialogTheme","style",activity.getPackageName());return new TerminalDialogBuilder(new android.view.ContextThemeWrapper(activity,theme==0?android.R.style.Theme_Material_Light_Dialog_Alert:theme));}
    private void finishDownload(AlertDialog active,String key,Runnable result){
        ui(()->{
            if(progress!=active)return;
            active.dismiss();
            progress=null;
            if(cancelled||!sameSession())return;
            pendingResult=()->{
                if(!key.equals(releaseKey(source.current())))message("发布版本已变化","请重新查看当前版本。");
                else result.run();
            };
            presentResult();
        });
    }
    private void presentResult(){
        if(pendingResult==null||!canPresent())return;
        Runnable result=pendingResult;
        pendingResult=null;
        result.run();
    }
    private void offerInstall(String version,ReadyAPK next){
        ready=next;
        notice=dialog().setTitle("更新已准备好").setMessage("版本 "+version+"，点击安装即可完成更新。").setNegativeButton("稍后",null).setPositiveButton("安装更新",(d,w)->install(next)).show();
    }
    private static String sha256(File file) throws Exception {MessageDigest digest=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(file)){byte[] bytes=new byte[65536];int n;while((n=in.read(bytes))!=-1)digest.update(bytes,0,n);}StringBuilder value=new StringBuilder();for(byte b:digest.digest())value.append(String.format(Locale.ROOT,"%02x",b&255));return value.toString();}
    @SuppressWarnings("deprecation")
    private void validate(File file,String version) throws Exception {
        PackageManager pm=activity.getPackageManager();
        PackageInfo next=pm.getPackageArchiveInfo(file.getAbsolutePath(),PackageManager.GET_SIGNATURES);
        PackageInfo current=pm.getPackageInfo(activity.getPackageName(),PackageManager.GET_SIGNATURES);
        if(next==null||!current.packageName.equals(next.packageName))throw new IOException("安装包不是当前应用，已拒绝安装");
        if(!version.equals(next.versionName))throw new IOException("安装包版本与平台发布版本不一致");
        long nextCode=Build.VERSION.SDK_INT>=28?next.getLongVersionCode():next.versionCode;
        long currentCode=Build.VERSION.SDK_INT>=28?current.getLongVersionCode():current.versionCode;
        if(nextCode<=currentCode)throw new IOException("安装包版本号未递增，当前已安装版本无需覆盖，请管理员发布更高版本");
        if(next.applicationInfo==null||(next.applicationInfo.flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0)throw new IOException("禁止安装调试版本");
        Set<Signature> a=signatures(current.signatures),b=signatures(next.signatures);
        if(a.isEmpty()||!a.equals(b))throw new IOException("安装包签名与当前应用不一致，已拒绝安装");
        if(Build.VERSION.SDK_INT>=24&&next.applicationInfo.minSdkVersion>Build.VERSION.SDK_INT){
            throw new IOException("安装包需要 Android API "+next.applicationInfo.minSdkVersion+"，请联系管理员发布兼容包");
        }
        boolean compatible=false;
        try(java.util.zip.ZipFile archive=new java.util.zip.ZipFile(file)){
            java.util.Enumeration<? extends java.util.zip.ZipEntry> entries=archive.entries();
            while(!compatible&&entries.hasMoreElements()){
                java.util.zip.ZipEntry entry=entries.nextElement();
                String[] path=entry.getName().split("/");
                if(path.length==3&&"lib".equals(path[0])&&path[2].endsWith(".so")&&entry.getSize()>0){
                    compatible=Arrays.asList(Build.SUPPORTED_ABIS).contains(path[1]);
                }
            }
        }
        if(!compatible)throw new IOException("安装包缺少此设备支持的原生算法库，请联系管理员发布兼容包");
    }
    private static Set<Signature> signatures(Signature[] values) {return values==null?Collections.emptySet():new HashSet<>(Arrays.asList(values));}
    private void install(ReadyAPK next) {
        if(!canPresent()||next!=ready)return;
        if(next==null||!next.file.isFile()){message("安装包已失效","请重新下载更新。");return;}
        if(!next.key.equals(releaseKey(source.current()))){message("发布版本已变化","请重新打开更新页面。");return;}
        try {
            if(Build.VERSION.SDK_INT>=26&&!activity.getPackageManager().canRequestPackageInstalls()) {
                notice=dialog().setTitle("允许安装应用更新").setMessage("请在系统页面允许本应用安装更新，返回后继续安装。").setNegativeButton("取消",null).setPositiveButton("去设置",(d,w)->{
                    if(!canPresent()||ready!=next||awaitingPermission!=null)return;
                    try{
                        awaitingPermission=next;
                        activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.getPackageName())));
                    }catch(RuntimeException e){
                        awaitingPermission=null;
                        message("无法打开安装权限设置","请在系统设置中允许本应用安装未知应用，再重试。");
                    }
                }).show();return;
            }
            Uri uri=FileProvider.getUriForFile(activity,activity.getPackageName()+".updates",next.file);
            Intent intent=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.setClipData(android.content.ClipData.newRawUri("应用更新",uri));
            activity.startActivity(intent);
            ready=null;
        }catch(RuntimeException e){message("无法启动安装程序","请检查系统安装权限，返回版本更新页重试。" );}
    }
    private boolean sameSession(){
        String session=owner;
        return session!=null&&session.equals(sessions.current());
    }
    private boolean canPresent(){
        return foreground&&!closed&&!activity.isFinishing()&&!activity.isDestroyed()&&sameSession();
    }
    void pause(){
        foreground=false;
        inspection++;
    }
    void resume(){
        if(closed)return;
        foreground=true;
        sessionChanged();
        if(!canPresent())return;
        ReadyAPK next=awaitingPermission;
        awaitingPermission=null;
        if(next!=null&&next==ready){
            if(Build.VERSION.SDK_INT<26||activity.getPackageManager().canRequestPackageInstalls())install(next);
            else message("尚未允许安装更新","可重新点击更新并允许本应用安装未知应用。");
        }else presentResult();
    }
    void sessionChanged(){
        if(owner!=null&&!sameSession())reset();
    }
    private void ui(Runnable action){activity.runOnUiThread(()->{if(!closed&&!activity.isFinishing())action.run();});}
    private void message(String title,String body){if(canPresent())notice=dialog().setTitle(title).setMessage(body).setPositiveButton("知道了",null).show();}
    private void cancel(){cancelled=true;TerminalApkTransfer current=transfer;if(current!=null)current.cancel();}
    private void reset(){
        cancel();
        owner=null;
        inspection++;
        ready=null;
        awaitingPermission=null;
        pendingResult=null;
        if(progress!=null){progress.dismiss();progress=null;}
        if(notice!=null){notice.dismiss();notice=null;}
    }
    void close(){closed=true;reset();}
}
