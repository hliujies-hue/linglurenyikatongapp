package com.lingluren.yikatong.terminal;

/** Process-wide single-flight rules; never substitutes a device ID or SDK result. */
public final class TerminalActivationGate {
    public static final int MAX_FINGERPRINT_ATTEMPTS=8;
    public static final int RETRY=0,READY=1,FAILED=2,STALE=3;
    // These deadlines fence callbacks. Elapsed time or a previous success alone
    // must never authorize a face check.
    static final int LOCAL_TIMEOUT=-2004, ONLINE_TIMEOUT=-2005, LOOKUP_TIMEOUT=-2006;
    static final long LOCAL_MS=12_000, ONLINE_MS=35_000, LOOKUP_MS=25_000;
    private long generation, deadline;
    private int timeoutError;
    static long retryDelay(int failures) {
        return failures<=0 ? 3_000 : failures==1 ? 8_000 : failures==2 ? 20_000 : 60_000;
    }
    static boolean transportFailure(int code) { return code==1009 || code==1010 || code==1011; }
    static boolean transientFailure(int code) {
        return code==LOCAL_TIMEOUT || code==ONLINE_TIMEOUT || code==LOOKUP_TIMEOUT
            || code==1007 || transportFailure(code);
    }
    synchronized boolean active(long request) {
        return generation==request && state().busy();
    }
    synchronized long arm(long request,int stage,long now) {
        if(!active(request))return 0;
        timeoutError=stage;
        long wait=stage==ONLINE_TIMEOUT ? ONLINE_MS : stage==LOOKUP_TIMEOUT ? LOOKUP_MS : LOCAL_MS;
        deadline=now+wait;
        return wait;
    }
    synchronized boolean expire(long now) {
        return deadline!=0 && now>=deadline && finish(generation,timeoutError);
    }
    private String phase="IDLE";
    private int attempts,error;
    public static final class State {
        public final long generation;public final String phase;public final int attempts,error;
        private State(long g,String p,int a,int e){generation=g;phase=p;attempts=a;error=e;}
        public boolean busy(){return phase.equals("PREPARING")||phase.equals("VERIFYING")||phase.equals("SLOW");}
        public boolean authorized(){return phase.equals("AUTHORIZED");}
    }
    public synchronized State state(){return new State(generation,phase,attempts,error);}
    public synchronized long start(){if(state().busy()||state().authorized())return 0;generation++;deadline=0;phase="PREPARING";attempts=0;error=0;return generation;}
    // Only a deliberate replacement can reopen a successful activation.
    synchronized long startReplacement(){
        if(state().busy())return 0;
        generation++;deadline=0;phase="VERIFYING";attempts=0;error=0;return generation;
    }
    public synchronized int fingerprint(long request,boolean available){
        if(request!=generation||!phase.equals("PREPARING"))return STALE;
        attempts++;if(available){phase="VERIFYING";return READY;}
        if(attempts>=MAX_FINGERPRINT_ATTEMPTS){phase="FAILED";error=1007;return FAILED;}return RETRY;
    }
    public synchronized boolean checkStoredLicense(long request){
        if(request!=generation||!phase.equals("PREPARING"))return false;
        phase="VERIFYING";return true;
    }
    public synchronized boolean retryAfterStoredCheck(long request){
        if(request!=generation||(!phase.equals("VERIFYING")&&!phase.equals("SLOW")))return false;
        phase="PREPARING";return true;
    }
    public synchronized boolean finish(long request,int code){
        if(request!=generation||!state().busy())return false;
        // Success is only accepted after the real SDK verification was started.
        if(code==0&&!phase.equals("VERIFYING")&&!phase.equals("SLOW"))return false;
        error=code;phase=code==0?"AUTHORIZED":"FAILED";return true;
    }
    public synchronized boolean finishVerifiedNative(long request){
        if(request!=generation||!state().busy())return false;
        error=0;phase="AUTHORIZED";return true;
    }
    public synchronized boolean slow(long request){if(request!=generation||!phase.equals("VERIFYING"))return false;phase="SLOW";return true;}
    public static String normalizeCode(String raw){
        String value=raw==null?"":raw.trim().toUpperCase(java.util.Locale.ROOT).replaceAll("[\\s\\u00a0\\u3000]","").replace('－','-').replace('—','-');
        if(value.matches("[A-Z0-9]{16}"))return value.substring(0,4)+"-"+value.substring(4,8)+"-"+value.substring(8,12)+"-"+value.substring(12);
        if(!value.matches("[A-Z0-9]{4}(-[A-Z0-9]{4}){3}"))throw new IllegalArgumentException("授权码应为4组、每组4位字母或数字，请核对输入");return value;
    }
    /** Display-only diagnostic identity derived from the SDK's device identifier. */
    public static String hardwareFingerprintSummary(String sdkDeviceId) {
        if (sdkDeviceId == null || sdkDeviceId.trim().isEmpty()) return "";
        String canonical = sdkDeviceId.trim().toLowerCase(java.util.Locale.ROOT);
        try {
            java.security.MessageDigest sha256 = java.security.MessageDigest.getInstance("SHA-256");
            sha256.update("ykt.hardware-diagnostics.v1".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            sha256.update((byte) 0);
            byte[] digest = sha256.digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            char[] hex = "0123456789abcdef".toCharArray();
            char[] summary = new char[32];
            for (int i = 0; i < 16; i++) {
                summary[2 * i] = hex[(digest[i] & 0xff) >>> 4];
                summary[2 * i + 1] = hex[digest[i] & 0x0f];
            }
            return new String(summary);
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            return "";
        }
    }

    public static String phaseText(String phase){
        switch(phase){case "PREPARING":return "获取设备指纹";case "VERIFYING":return "校验算法授权";case "SLOW":return "授权回调等待中";case "FAILED":return "激活失败";case "AUTHORIZED":return "已授权";default:return "尚未开始";}
    }
    public static String describe(int code){
        switch(code){
            case LOCAL_TIMEOUT:return "本机授权校验超时，正在自动复查。请勿卸载或清除数据。";
            case ONLINE_TIMEOUT:return "授权服务暂未返回结果，正在自动复查。请保持联网，无需再次激活。";
            case LOOKUP_TIMEOUT:return "暂时无法连接授权服务，联网后自动复查。";
            case 1005:return "本机没有可读取的算法授权文件（1005）。若为首次启用，请在算法授权页输入授权码；已授权设备可先核对原授权。";
            case 1007:return "算法组件未取得本机设备指纹（1007），尚未校验授权码。请保持联网后重试；仍失败请导出激活诊断。无需清除数据。";
            case 1006:return "授权组件初始化上下文异常（1006），请重启应用后重试";
            case 1009:case 1011:return "算法授权服务连接失败（"+code+"），平台在线不代表算法授权服务可达，请检查网络，连接恢复后会自动复查";
            case 1010:return "算法授权服务返回数据异常（1010），请稍后重试";
            case 290004:case 290009:return "此授权码已绑定其他设备（"+code+"），请为本机使用未绑定授权码或联系授权服务方核查设备绑定";
            case 290002:return "算法授权码无效（290002），请核对授权产品及序列号";
            case 290003:return "算法授权服务拒绝此设备指纹（290003），请导出诊断交由授权服务方核查";
            case 290008:return "授权激活次数已达上限（290008），请联系授权服务方";
            case 11:return "算法组件授权已到期（11），请联系授权服务方续期";
            case 290006:return "算法授权更新时间异常（290006），请检查系统日期时间并联系授权服务方";
            case 7:return "本机指纹与已有授权文件不匹配（7），请联系授权服务方核查；不要复制其他设备授权文件";
            case 8:return "授权文件应用包名不匹配（8），请核对授权配置和正式安装包";
            case 9:case 14:return "授权时间校验失败（"+code+"），请检查系统日期、时间及时区";
            case 12:return "本机授权文件读取失败（12），请检查剩余空间并联系技术人员；不要清除应用数据";
            case 13:return "算法授权数据校验失败（13），请检查网络并联系授权服务方";
            case -2001:return "授权组件无法加载，请核对设备CPU架构与算法组件完整性（-2001）";
            case -2003:return "算法授权已校验，但本机授权码保存失败（-2003），请检查剩余存储空间后重试；不要卸载或清除数据";
            case -2002:return "授权组件初始化异常，请重启应用并导出诊断（-2002）";
            default:return "算法组件激活失败（"+code+"），请导出激活诊断交由技术人员核查";
        }
    }
}
