package com.lingluren.yikatong.terminal;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Independent operator screen. External intents never start a check or enable the listener. */
public final class PhotoTrialActivity extends Activity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private TextView status, digits, prompt, last;
    private Button action;
    private boolean updating;
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(String value, int size, int margin, String color){
        TextView v=new TextView(this);
        v.setText(value);
        v.setTextColor(Color.parseColor(color));
        v.setTextSize(size);
        v.setLineSpacing(dp(3),1f);
        v.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.topMargin=dp(margin);root.addView(v,lp);
        return v;
    }
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(Color.rgb(17,53,47));
        getWindow().setNavigationBarColor(Color.rgb(247,249,246));
        if(Build.VERSION.SDK_INT>=26)getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);scroll.setBackgroundColor(Color.rgb(247,249,246));
        root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);root.setGravity(Gravity.CENTER);
        root.setPadding(dp(24),dp(30),dp(24),dp(32));scroll.addView(root);
        text("录脸预检",28,0,"#123e33").setTypeface(Typeface.DEFAULT_BOLD);
        status=text("",17,14,"#36564d");status.setMinLines(2);
        prompt=text("网页试用码",15,34,"#49605b");
        digits=text("",36,4,"#114f40");
        digits.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
        last=text("",15,16,"#36564d");last.setMinLines(2);
        action=new Button(this);
        action.setAllCaps(false);action.setTextSize(18);action.setTextColor(Color.WHITE);
        action.setPadding(dp(18),dp(14),dp(18),dp(14));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.topMargin=dp(24);root.addView(action,lp);
        text("在试用网页中拍照后输入上方数字。此机只检查照片质量，不办理年票或登记入园。",15,20,"#4c6059");
        text("预检期间保持 USB 连接。使用结束后点停止预检。",14,8,"#51675f");
        setContentView(scroll);
        action.setOnClickListener(v->{
            if(updating)return;
            updating=true;action.setEnabled(false);
            Intent service=new Intent(this,PhotoTrialService.class);
            try {
                if(PhotoTrialService.instance!=null)stopService(service);
                else if(Build.VERSION.SDK_INT>=26)startForegroundService(service);
                else startService(service);
            }catch(RuntimeException e){PhotoTrialService.message="请保持前台，重新开启预检。";}
            main.postDelayed(()->{updating=false;action.setEnabled(true);},700);
        });
    }
    private final Runnable show=new Runnable(){
        @Override public void run(){
            boolean on=PhotoTrialService.instance!=null;
            String title=on?"停止预检":"开启预检";
            if(!title.contentEquals(action.getText())) {
                GradientDrawable shape=new GradientDrawable();
                shape.setCornerRadius(dp(14));
                shape.setColor(Color.parseColor(on?"#3e5752":"#09634d"));
                action.setBackground(shape);action.setText(title);
            }
            int pin=PhotoTrialService.code;
            boolean ready=PhotoTrialService.online && pin!=0;
            String value=String.valueOf(pin);
            status.setText(PhotoTrialService.message);
            prompt.setText(ready?"网页试用码":"等待生成试用码");
            digits.setText(ready?value.substring(0,4)+" "+value.substring(4):"---- ----");
            last.setText(PhotoTrialService.recent);
            main.postDelayed(this,500);
        }
    };
    @Override protected void onResume(){super.onResume();show.run();}
    @Override protected void onPause(){main.removeCallbacks(show);super.onPause();}
}
