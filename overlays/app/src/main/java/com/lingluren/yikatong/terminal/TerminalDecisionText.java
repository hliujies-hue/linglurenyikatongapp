package com.lingluren.yikatong.terminal;
/** Keep configurable feedback, but never confuse biometric failure with policy rejection. */
public final class TerminalDecisionText {
    public static String describe(boolean matched,String reason,String configured){
        String custom=configured==null?"":normalize(configured.trim());
        boolean usable=!custom.isEmpty()&&!"异常003".equals(custom)&&!"未识别到有效用户".equals(custom)&&!"无权限".equals(custom);
        if("LIVENESS_FAILED".equals(reason))return append("本次未通过活体检测。",usable&&!custom.equals("活体核验未通过")&&!custom.equals("活体未通过")?custom:"");
        if("NO_MATCH".equals(reason))return append(
            matched?"平台上的人员授权尚未确认。":"本机未匹配到这位游客。",
            usable&&!custom.equals("人员不存在")&&!custom.equals("异常未匹配到")?custom:"");
        if(usable)return custom;
        if(!matched)return configured;
        String detail;
        switch(reason){
            case "EXPIRED":detail="年票已过期";break;
            case "NOT_EFFECTIVE":case "NOT_YET_EFFECTIVE":detail="年票尚未生效";break;
            case "NO_ENTITLEMENT":detail="无有效年票权益";break;
            case "SCENIC_NOT_AUTHORIZED":detail="无当前景区权限";break;
            case "BLACKLISTED":case "USER_BLACKLIST":case "USER_DISABLED":detail="人员已被限制入园";break;
            case "DAILY_LIMIT":case "MONTHLY_LIMIT":case "YEARLY_LIMIT":case "TOTAL_LIMIT":case "PERSONNEL_TOTAL_LIMIT":detail="已达入园次数限制";break;
            case "ENTRY_INTERVAL":detail=configured;break;
            case "SINGLE_POINT_DAILY":case "SINGLE_POINT_OTHER_GATE":case "TERMINAL_SINGLE_POINT":detail="该游客今日已在本景区其他账号或设备下完成单点核验，本次不予放行";break;
            case "SINGLE_POINT_NORMAL_ONLY":case "TERMINAL_NORMAL_ONLY":detail="该游客今日已使用普通核验账号入园，本次不能使用单点账号核验";break;
            default:detail=configured;
        }
        return detail;
    }
    public static String resultDetail(String type,String display){
        if("review".equals(type))return "本次结果暂时无法确认。确认前请勿让同一位游客重复刷脸。";
        if("duplicate".equals(type))return "这笔记录已由平台处理。";
        if(display==null)return "";
        String detail=normalize(display.trim());
        if("pass".equals(type)&&("核验通过".equals(detail)||detail.isEmpty()))return "请放行当前游客。";
        return detail;
    }
    public static String resultGuidance(String type,boolean matched){
        switch(type){
            case "noMatch":return matched?"请查看同步进度，人员授权同步完成后再核验。":
                "请让游客正对镜头后重试。仍找不到时，请确认该游客已录入且人员同步完成。";
            case "liveness":return "请游客本人正对镜头，露出完整面部后重试。";
            case "network":return "请查看同步进度，平台连接恢复后再核验。";
            case "sdk":return "请返回首页，在设备维护中检查设备状态。";
            default:return "";
        }
    }
    public static String reviewNotice(String result,boolean unreadable){
        if(unreadable)return "本机有一笔核验记录无法读取，点击查看并联系管理员";
        if(result==null||result.isEmpty())return "上一笔结果还未确认，点击查看同步状态";
        if("PASS".equals(result))return "平台已记录上一笔通过，请点击确认现场放行情况";
        return "上一笔结果已返回，点击查看";
    }
    private static String append(String detail,String custom){
        return custom.isEmpty()||detail.contains(custom)?detail:detail+"\n"+custom;
    }
    public static String normalize(String text){
        if("今日已使用单点账号核验，不能更换账号或设备".equals(text))return "该游客今日已在本景区其他账号或设备下完成单点核验，本次不予放行";
        if("今日已使用普通账号核验，不能改用单点账号".equals(text))return "该游客今日已使用普通核验账号入园，本次不能使用单点账号核验";
        return text;
    }
    private TerminalDecisionText(){}
}
