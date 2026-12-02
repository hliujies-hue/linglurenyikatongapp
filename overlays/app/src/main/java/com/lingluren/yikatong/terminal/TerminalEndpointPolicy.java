package com.lingluren.yikatong.terminal;

import java.net.URI;

/** User-configured HTTPS origin; credentials never follow redirects to another host. */
public final class TerminalEndpointPolicy {
    public static final String PRODUCTION_ORIGIN = "https://api.hdykt0310.cn";
    static final String LEGACY_PRODUCTION_ORIGIN = "https://yktapi.qiliai.com";

    private TerminalEndpointPolicy() {}

    /** The two official addresses identify the same migrated service. Never follow HTTP redirects. */
    public static String requestOrigin(String origin) {
        String normalized = normalizeOrigin(origin);
        if (LEGACY_PRODUCTION_ORIGIN.equals(normalized) || (LEGACY_PRODUCTION_ORIGIN + ":443").equals(normalized)
                || (PRODUCTION_ORIGIN + ":443").equals(normalized)) {
            return PRODUCTION_ORIGIN;
        }
        return normalized;
    }

    static boolean samePlatform(String first, String second) {
        try {
            return requestOrigin(first).equals(requestOrigin(second));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static String normalizeOrigin(String origin) {
        if(origin==null) throw new IllegalArgumentException("请输入平台 HTTPS 地址");
        try {
            URI uri=new URI(origin.trim());
            String path=uri.getRawPath();
            if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null ||
                uri.getRawUserInfo()!=null || uri.getRawQuery()!=null || uri.getRawFragment()!=null ||
                (path!=null && !path.isEmpty() && !"/".equals(path)) || uri.getPort()==0 || uri.getPort()>65535)
                throw new IllegalArgumentException("请填写 HTTPS 域名及可选端口，不要填写账号、路径或查询参数");
            return new URI("https",null,uri.getHost().toLowerCase(java.util.Locale.ROOT),uri.getPort(),null,null,null).toASCIIString();
        } catch(java.net.URISyntaxException error) {
            throw new IllegalArgumentException("平台地址格式不正确");
        }
    }
    public static void requireOrigin(String origin) { normalizeOrigin(origin); }
    public static void requirePath(String path) {
        if (path==null || !path.matches("/api/[A-Za-z0-9/_-]+")) throw new IllegalArgumentException("接口地址无效");
    }

    public static boolean isPlatformAPK(String origin,java.net.URL url){
        try{
            java.net.URI base=new java.net.URI(origin),target=url.toURI();
            int basePort=base.getPort()==-1?443:base.getPort();
            int targetPort=target.getPort()==-1?443:target.getPort();
            return "https".equals(base.getScheme())&&"https".equals(target.getScheme())&&base.getHost()!=null&&base.getHost().equalsIgnoreCase(target.getHost())&&
                basePort==targetPort&&target.getRawUserInfo()==null&&target.getRawQuery()==null&&target.getRawFragment()==null&&
                target.getRawPath()!=null&&target.getRawPath().matches("/api/terminal/apks/[a-f0-9]{32}-[a-f0-9]{64}[.]apk");
        }catch(java.net.URISyntaxException invalid){return false;}
    }
}
