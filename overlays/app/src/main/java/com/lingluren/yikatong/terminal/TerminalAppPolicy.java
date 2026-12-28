package com.lingluren.yikatong.terminal;

/** Same numeric version semantics as the platform. No lexicographic comparison. */
public final class TerminalAppPolicy {
    private TerminalAppPolicy(){}
    // The platform may select existing destinations, never classes, intents or URLs.
    // The session exit and mandatory permission paths are independent of this list.
    private static final String[] MENU={"sync","entries","voice","permissions","diagnostics","operations","updates"};
    public static java.util.List<String> maintenanceMenu(String[] configured) {
        java.util.List<String> defaults=java.util.Arrays.asList(MENU.clone());
        if(configured==null||configured.length>MENU.length)return defaults;
        java.util.List<String> valid=new java.util.ArrayList<>();
        for(String key:configured){
            if(!defaults.contains(key)||valid.contains(key))return defaults;
            valid.add(key);
        }
        return valid;
    }
    public enum VerifyMode {
        SINGLE, CONTINUOUS, CHOOSE, UNAVAILABLE;

        public static VerifyMode available(boolean single,boolean continuous){
            if(single)return continuous?CHOOSE:SINGLE;
            return continuous?CONTINUOUS:UNAVAILABLE;
        }
        public boolean allows(VerifyMode selected){
            return (selected==SINGLE||selected==CONTINUOUS)&&(this==CHOOSE||this==selected);
        }
        public VerifyMode forStart(boolean continuingSingle){
            return continuingSingle&&allows(SINGLE)?SINGLE:this;
        }
    }
    static int[] version(String value){
        if(value==null||value.length()>64||!value.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9._-]+)?"))throw new IllegalArgumentException("版本号格式错误");
        String[] parts=value.split("-",2)[0].split("\\.");int[] out=new int[3];
        for(int i=0;i<3;i++){out[i]=Integer.parseInt(parts[i]);if(out[i]>9999||!String.valueOf(out[i]).equals(parts[i]))throw new IllegalArgumentException("版本号格式错误");}return out;
    }
    public static boolean older(String current,String target){int[] a=version(current),b=version(target);for(int i=0;i<3;i++)if(a[i]!=b[i])return a[i]<b[i];return false;}
    public static String requiredVersion(String current,String forced){
        if(forced==null||forced.isEmpty())return "";
        try{return older(current,forced)?forced:"";}catch(IllegalArgumentException e){return "";}
    }
    public static String requiredVersion(String current,String minimum,String forced){
        String byMinimum=requiredVersion(current,minimum),byForce=requiredVersion(current,forced);
        if(byMinimum.isEmpty())return byForce;
        return byForce.isEmpty()||older(byForce,byMinimum)?byMinimum:byForce;
    }
    public static String block(boolean disabled,String reason,String minimum,String forced,String current){
        if(disabled)return block(true,reason,minimum,current);
        String required=requiredVersion(current,forced);
        if(!required.isEmpty())return "此设备需要更新至 "+required+" 或更高版本后继续核验";
        if(forced!=null&&!forced.isEmpty())try{version(forced);}catch(IllegalArgumentException e){return "平台强制更新配置异常，请联系管理员";}
        return block(false,reason,minimum,current);
    }
    public static String block(boolean disabled,String reason,String minimum,String current){
        if(disabled)return "APP已被平台暂停核验："+reason;
        if(minimum!=null&&!minimum.isEmpty())try{if(older(current,minimum))return "当前APP版本 "+current+" 低于最低允许版本 "+minimum+"，请更新后核验";}catch(Exception e){return "平台最低版本配置异常，请联系管理员";}return "";
    }
}
