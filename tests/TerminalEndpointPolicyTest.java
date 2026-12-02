import com.lingluren.yikatong.terminal.TerminalEndpointPolicy;

public final class TerminalEndpointPolicyTest {
    private static void rejected(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Untrusted credential destination accepted");
    }
    public static void main(String[] args) throws Exception {
        TerminalEndpointPolicy.requireOrigin("https://yktapi.qiliai.com");
        String current=TerminalEndpointPolicy.PRODUCTION_ORIGIN;
        for(String legacy:new String[]{"https://yktapi.qiliai.com"," HTTPS://YKTAPI.QILIAI.COM:443/ ",current+":443"})
            if(!current.equals(TerminalEndpointPolicy.requestOrigin(legacy)))throw new AssertionError("Official cutover was not applied");
        for(String custom:new String[]{"https://yktapi.qiliai.com:8443","https://yktapi.qiliai.com.example.test","https://api.example.test"})
            if(!custom.equals(TerminalEndpointPolicy.requestOrigin(custom)))throw new AssertionError("Custom platform was changed");
        rejected(()->TerminalEndpointPolicy.requestOrigin("https://yktapi.qiliai.com@api.example.test"));
        TerminalEndpointPolicy.requireOrigin("https://api.new-platform.test:8443");
        if(!"https://api.new-platform.test:8443".equals(TerminalEndpointPolicy.normalizeOrigin(" HTTPS://API.NEW-PLATFORM.TEST:8443/ ")))throw new AssertionError("Origin normalization failed");
        for(String origin:new String[]{"http://yktapi.qiliai.com","https://user@yktapi.qiliai.com","https://api.example.test/path","https://api.example.test?token=secret","https://api.example.test:0"})
            rejected(()->TerminalEndpointPolicy.requireOrigin(origin));
        for(String path:new String[]{"/api/terminal/login","/api/terminal/bind","/api/terminal/heartbeat","/api/auth/logout"}) TerminalEndpointPolicy.requirePath(path);
        for(String path:new String[]{"//evil.test/api/login","/api/../admin","/api/%2e%2e/login","/api/login?token=secret","/api/login#fragment","/api/\\evil"})
            rejected(()->TerminalEndpointPolicy.requirePath(path));
        rejected(()->TerminalEndpointPolicy.requirePath(null));
        String origin="https://api.example.test";
        String apkPath="/api/terminal/apks/"+"0123456789abcdef0123456789abcdef-"+"0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef.apk";
        if(!TerminalEndpointPolicy.isPlatformAPK(origin,new java.net.URL(origin+apkPath)))throw new AssertionError("same-origin APK was rejected");
        for(String url:new String[]{"https://others.example.test"+apkPath,origin+":8443"+apkPath,origin+apkPath+"?extra=1",origin+"/site"+apkPath}){
            if(TerminalEndpointPolicy.isPlatformAPK(origin,new java.net.URL(url)))throw new AssertionError("proof could follow a different download target");
        }
        System.out.println("PASS: HTTPS API origin, credential destination, path traversal and query rejection");
    }
}
