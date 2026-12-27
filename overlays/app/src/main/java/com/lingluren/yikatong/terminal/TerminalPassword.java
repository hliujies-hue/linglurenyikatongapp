package com.lingluren.yikatong.terminal;

import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** One pre-login request. Never bind, persist the password, or automatically retry. */
final class TerminalPassword {
    private TerminalPassword() {}

    static String validate(String user, String current, String next, String confirmation) {
        if (user.trim().isEmpty() || user.getBytes(StandardCharsets.UTF_8).length > 64) return "请填写有效的工作人员账号";
        if (current.isEmpty() || current.getBytes(StandardCharsets.UTF_8).length > 72) return "请填写有效的原密码";
        int length = next.codePointCount(0, next.length());
        if (length < 6 || length > 20 || next.trim().isEmpty()) return "新密码需为 6 至 20 个字符";
        if (next.getBytes(StandardCharsets.UTF_8).length > 72) return "新密码过长，请减少特殊字符";
        if (next.equals(current)) return "新密码不能与原密码相同";
        if (!next.equals(confirmation)) return "两次输入的新密码不一致";
        return null;
    }

    static String change(String origin, String user, String current, String next) {
        String invalid = validate(user, current, next, next);
        if (invalid != null) return invalid;
        try {
            JSONObject result = new PlatformClient(origin).request("/api/terminal/password",
                new JSONObject().put("username", user.trim()).put("currentPassword", current).put("newPassword", next));
            if (Boolean.TRUE.equals(result.opt("changed"))) return null;
        } catch (PlatformClient.ApiException e) {
            switch (e.status) {
                case 400: return "请检查账号和密码格式";
                case 401: return "工作人员账号或原密码不正确";
                case 403: return "请使用已启用的景区子账号";
                case 404: return "当前平台暂不支持修改密码，请联系管理员";
                case 429: return "尝试次数过多，请稍后再试";
            }
        } catch (Exception ignored) {
            // An interrupted response can arrive after the change committed.
        }
        return "未能确认修改结果，请检查网络并先用新密码登录";
    }
}
