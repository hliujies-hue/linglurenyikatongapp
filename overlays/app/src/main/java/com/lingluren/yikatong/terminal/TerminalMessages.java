package com.lingluren.yikatong.terminal;
final class TerminalMessages {
    static String recoveryGuidance(String message){
        if(message.contains("原设备会话不存在")||message.contains("设备会话已更换")||message.contains("设备指纹或会话代次不一致"))
            return message+"。请在设备诊断核对待确认记录，并联系管理员核对原会话；保留应用数据";
        if(message.contains("原账号未完成同步退出")||message.contains("旧设备仍有未补传记录")||message.contains("原账号会话"))
            return message+"。如手机还保有原账号，从维护页同步并确认记录后退出";
        if(message.contains("设备档案已被平台删除")||message.contains("设备已停用或删除")||message.contains("设备已删除")||message.contains("本机已被平台停用"))
            return message+"。请复制设备诊断的本机标识摘要，由管理员在设备管理核对设备状态";
        if(message.contains("当前账号属于其他景区"))
            return message+"。请使用本机原景区的启用子账号";
        return message;
    }

    static String friendly(String value){
        if(value==null||value.isEmpty())return "操作未完成，请重试";
        String lower=value.toLowerCase(java.util.Locale.ROOT);
        if(lower.contains("unable to resolve host")||lower.contains("unknownhost")||lower.contains("no address associated"))return "平台域名无法解析，请检查网络或平台地址";
        if(lower.contains("timeout")||lower.contains("timed out"))return "平台响应超时，请稍后重试";
        if(lower.contains("failed to connect")||lower.contains("connection refused")||lower.contains("network is unreachable"))return "暂时无法连接平台，请检查网络";
        if(lower.contains("ssl")||lower.contains("certificate"))return "安全连接验证失败，请检查设备时间或联系管理员";
        return value;
    }
}
