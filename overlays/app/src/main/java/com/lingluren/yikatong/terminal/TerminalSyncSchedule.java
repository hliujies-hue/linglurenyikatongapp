package com.lingluren.yikatong.terminal;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
/** Network cadence only; authorization and admission remain server controlled. */
public final class TerminalSyncSchedule {
    // A worker may wait for the actor; the actor must never wait for network
    // work here. Every local operation rechecks the original session lease.
    static final class Expired extends Exception {}
    static final class Access {
        private final ExecutorService actor;
        private final Callable<Boolean> current;
        private final Callable<Boolean> yield;
        Access(ExecutorService actor,Callable<Boolean> current,Callable<Boolean> yield){
            this.actor=actor;this.current=current;this.yield=yield;
        }
        boolean shouldYield() throws Exception{return yield.call();}
    }
    static <T> T local(Access access,Callable<T> operation) throws Exception {
        if(access==null)return operation.call();
        try{
            return access.actor.submit(()->{
                if(!access.current.call())throw new Expired();
                return operation.call();
            }).get();
        }catch(ExecutionException e){
            Throwable cause=e.getCause();
            if(cause instanceof Exception)throw (Exception)cause;
            if(cause instanceof Error)throw (Error)cause;
            throw new IllegalStateException(cause);
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw e;}
    }
    static final long PAUSED_EMPTY_PROBE_MILLIS=15000L;
    public static int batchLimit(String mode){
        switch(mode){
            case "LOW_BANDWIDTH": case "PAUSE_NEW": return 4;
            case "FAST": return 24;
            default: return 16;
        }
    }
    public static int batchBudgetMillis(String mode){
        switch(mode){
            case "LOW_BANDWIDTH": case "PAUSE_NEW": return 1000;
            case "FAST": return 2400;
            default: return 1500;
        }
    }
    public static long delay(boolean work,int failures,int jitter){
        return delay(work,failures,jitter,"STANDARD");
    }
    public static long delay(boolean work,int failures,int jitter,String mode){
        long spread=Math.max(0,Math.min(4999,jitter));
        boolean slow="LOW_BANDWIDTH".equals(mode)||"PAUSE_NEW".equals(mode);
        if(failures>0)return Math.min(60000L,(slow?10000L:5000L)*(1L<<Math.min(4,failures-1)))+spread;
        if(!work)return 15000L+spread;
        return (slow?2000L:250L)+spread/20;
    }
    public static boolean heartbeatDue(long previous,long now,boolean people,boolean roster,boolean ready){
        return previous<=0||now-previous>=5000||(roster&&!people&&!ready);
    }
    public static String stage(boolean ready,boolean roster,boolean engine,long people,long receipts,long events){
        if(ready&&(people>0||receipts>0||!roster))return "已同步人员可联网核验，其他人员仍在后台同步";
        if(ready)return "信息与人员同步已完成，可以开始核验";
        if(!roster)return "平台正在生成人员清单，APP将自动检查；持续无进展请联系管理员检查人员同步任务";
        if(!engine)return "正在初始化算法与加载本地特征，请稍候";
        if(people>0)return "正在同步人员，待处理："+people+"；请保持网络连接";
        if(receipts>0)return "正在确认人员同步回执，剩余："+receipts;
        if(events>0)return "正在补传并确认入园记录，剩余："+events;
        return "正在等待平台确认核验条件，暂不可开始核验";
    }
    public static String uninstallNotice(long pending,boolean session){
        if(pending>0)return "本机会话仍有"+pending+"条入园记录未完成平台回执确认。请保持联网并完成同步后退出账号；现在卸载或清除数据会删除本机记录。现有备份只支持原会话恢复，不能保证卸载后恢复。";
        if(session)return "本机会话待确认记录为0条，但账号尚未退出。请返回设备维护，点击“同步后退出账号”，确认退出完成后再卸载。卸载会删除人员特征与本机设置；重装后需重新登录和同步。";
        return "当前未登录账号。卸载会删除本机人员特征、历史缓存及设置；本检查不代表后台所有历史记录均已核对。重装后需重新激活验证、登录和同步。";
    }
    private TerminalSyncSchedule(){}
}
