package com.lingluren.yikatong.terminal;

/**
 * Only packaged clips are playable. A decision chooses its own category, never
 * a file name or a different outcome from administrator-supplied text.
 */
enum TerminalVoice {
    PASS("pass", "核验通过", "正常通行", "passLong", "核验成功，请通行"),
    NEXT("nextVisitor", "下一位", "请下一位正对镜头"),
    REPEAT("repeat", "重复扫描", "人员重复扫描"),
    INTERVAL("interval", "核验间隔", "人员重复扫描", "intervalLong", "核验间隔较短，请稍后重试"),
    MISSING("noMatch", "未匹配", "人员不存在", "noMatchDefault", "异常：未匹配到人员"),
    LIVE("liveness", "活体检测", "活体检测未通过，请本人核验"),
    NOT_OPEN("notOpened", "未开通", "年票未开通"),
    INACTIVE("notEffective", "待生效", "年票未生效"),
    EXPIRED("expired", "已过期", "年票已过期"),
    DAILY("dailyLimit", "今日重复入园", "您今天已入园，请勿重复入园", "quota", "入园异常，联系年票客服"),
    QUOTA("quota", "次数限制", "入园异常，联系年票客服", "quotaDefault", "已达到入园次数限制"),
    POINT("singlePoint", "单点入园", "单点入园限制，您已在其他入口入园", "pointDefault", "单点入园限制，请使用原核验入口"),
    RESTRICTED("restricted", "入园权限", "当前年票不具备入园权限"),
    DENIED("denied", "未放行", "暂不可通行，请联系工作人员"),
    NETWORK("network", "网络异常", "网络异常，暂不可通行"),
    SDK("sdk", "设备状态", "设备尚未就绪，请联系工作人员");

    static final Clip TEST = new Clip("preview", "这是语音试听");
    final String key, title;
    final Clip primary, alternate;

    static final class Clip {
        final String file, words;
        private Clip(String name, String words) {
            this.file = "voice/" + name + ".mp3";
            this.words = words;
        }
    }

    TerminalVoice(String key, String title, String words) {
        this(key, title, words, null, null);
    }

    TerminalVoice(String key, String title, String words, String other, String otherWords) {
        this.key = key;
        this.title = title;
        primary = new Clip("interval".equals(key) ? "repeat" : key, words);
        alternate = other == null ? null : new Clip(other, otherWords);
    }

    Clip select(String words) {
        if (words == null || words.trim().isEmpty()) return null;
        // Do not assert the visitor used a different entrance for an unfamiliar rule.
        if (this == POINT && !primary.words.equals(words.trim())) return alternate;
        if (alternate != null && alternate.words.equals(words.trim())) return alternate;
        return primary;
    }

    static Clip decision(String key, String words, boolean open) {
        for (TerminalVoice voice : values()) {
            if (!voice.key.equals(key)) continue;
            if ((voice == PASS) != open) return null;
            return voice.select(words);
        }
        // Duplicate receipts, review and camera guidance have no announcement.
        return null;
    }
}
