package com.lingluren.yikatong.terminal;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.SecureRandom;

/** Only present in builds explicitly produced for the operator's USB test handset. */
public final class PhotoTrialService extends Service implements PhotoTrialWire.Events {
    static final String SOCKET="ykt_local_face_trial_v1";
    static final String CHANNEL="face_trial_usb";
    private static final int NOTICE=20717;
    static volatile PhotoTrialService instance;
    static volatile String message="请用数据线连接试用电脑，然后开启预检。";
    static volatile String recent="";
    static volatile int code;
    static volatile boolean online;
    private volatile boolean active;
    private volatile LocalServerSocket server;
    private volatile LocalSocket connection;
    private Thread thread;
    private static PhotoTrialEngine checker;
    private static final Object engineLock=new Object();
    private int completed;
    private PowerManager.WakeLock lease;

    public IBinder onBind(Intent intent){return null;}

    @Override public int onStartCommand(Intent intent,int flags,int id) {
        if(active)return START_NOT_STICKY;
        instance=this;
        active=true;
        recent=""; online=false; code=0;
        message="正在核对本机授权和照片设置…";
        NotificationManager manager=(NotificationManager)getSystemService(Context.NOTIFICATION_SERVICE);
        if(Build.VERSION.SDK_INT>=26)manager.createNotificationChannel(
                new NotificationChannel(CHANNEL,"USB 录脸预检",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,1,new Intent(this,PhotoTrialActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder note=Build.VERSION.SDK_INT>=26?
                new Notification.Builder(this,CHANNEL):new Notification.Builder(this);
        startForeground(NOTICE,note.setContentTitle("录脸预检正在运行")
                .setContentText("仅通过 USB 接收试用照片，点此查看或停止")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build());
        PowerManager power=(PowerManager)getSystemService(POWER_SERVICE);
        lease=power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"ykt:photo-trial");
        lease.setReferenceCounted(false);
        thread=new Thread(this::listen,"PhotoTrialUSB");
        thread.start();
        return START_NOT_STICKY;
    }
    private void listen(){
        try {
            synchronized(engineLock) {
                if(checker==null)checker=new PhotoTrialEngine(getApplicationContext());
            }
            if(!active)return;
            try(LocalServerSocket socket=new LocalServerSocket(SOCKET)){
                server=socket;
                if(!active)return;
                code=new SecureRandom().nextInt(90000000)+10000000;
                while(active) {
                    message="算法已就绪，等待电脑连接 USB 通道…";
                    try(LocalSocket client=socket.accept()){
                        connection=client;
                        if(!active)break;
                        // adbd on the authorized test handset runs as Android shell. Refuse all apps.
                        if(client.getPeerCredentials().getUid()!=2000)continue;
                        client.setSoTimeout(16000);
                        PhotoTrialWire.serve(new DataInputStream(client.getInputStream()),
                                new DataOutputStream(client.getOutputStream()),code,
                                bytes->{synchronized(engineLock){return checker.check(bytes);}},this);
                    }catch(IOException lost) {
                        if(!active)break;
                        if(connection==null)throw lost;
                    }finally{
                        connection=null;
                        if(instance==this)online=false;
                        if(lease.isHeld())lease.release();
                    }
                }
            }
        }catch(Exception|LinkageError failure){
            if(active){
                message=failure instanceof IllegalStateException && failure.getMessage()!=null &&
                        failure.getMessage().startsWith("未") ? failure.getMessage() : "无法启动预检，请检查授权和连接后重试。";
            }
        }finally{
            if(active)stopSelf();
        }
    }
    @Override public void connected(){
        if(!active)return;
        lease.acquire(15*60*1000L);
        message="已连接，等待网页提交照片";
        online=true;
    }
    @Override public void checked(int result,int ms){
        if(!active)return;
        String[] hints={"照片通过","未检测到人脸","画面中有多人","角度过大","照片模糊","光线不足",
                "面部遮挡或质量不足","图片无法读取","算法暂不可用"};
        recent="本次已检 "+(++completed)+" 张　·　最近一张"+hints[result]+"，"+ms+" 毫秒";
        if(result==PhotoTrialWire.ENGINE){
            synchronized(engineLock){checker=null;}
            message="算法暂不可用，请重新开启预检。";
            stopSelf();
        }
    }
    @Override public void onDestroy(){
        active=false;
        if(instance==this) {
            instance=null;
            if(code!=0 && !message.startsWith("算法暂不可用"))message="预检已停止，再次开启会生成新试用码。";
            online=false;
            code=0;
        }
        LocalSocket client=connection;
        LocalServerSocket socket=server;
        // Closing an fd on a different thread alone can leave accept(2) blocked
        // with a reference to the abstract address, preventing the next bind.
        if(socket!=null){
            try{Os.shutdown(socket.getFileDescriptor(),OsConstants.SHUT_RDWR);}catch(ErrnoException|RuntimeException ignored){}
            try{socket.close();}catch(IOException ignored){}
        }
        if(client!=null){
            try{client.shutdownInput();}catch(IOException ignored){}
            try{client.shutdownOutput();}catch(IOException ignored){}
            try{client.close();}catch(IOException ignored){}
        }
        if(thread!=null)thread.interrupt();
        if(lease!=null && lease.isHeld())lease.release();
        stopForeground(true);
        super.onDestroy();
    }
}
