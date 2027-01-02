"""Verify genuine PlatformClient rate limits with an isolated HTTPS double."""
from pathlib import Path
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
source = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
test = r"""
package com.lingluren.yikatong.terminal;

import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.security.cert.Certificate;
import java.util.HashMap;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;

public final class PlatformClientRateLimitTest {
    static final String EVENTS="/api/terminal/recovery/events";
    static final String CLEANUP="/api/terminal/recovery/sync";
    static final Map<String,Integer> requests=new HashMap<>();
    static URL requestedURL;
    static final class Connection extends HttpsURLConnection {
        Connection(URL url){super(url);}
        public java.io.OutputStream getOutputStream(){return new java.io.ByteArrayOutputStream();}
        public int getResponseCode(){
            if(getInstanceFollowRedirects())throw new AssertionError("Automatic HTTPS redirect enabled");
            requestedURL=url;
            requests.merge(url.getPath(),1,Integer::sum);
            if(url.getPath().endsWith("/verify")){
                if(getConnectTimeout()!=3000||getReadTimeout()!=5000)throw new AssertionError("live timeout");
                return 503;
            }
            return CLEANUP.equals(url.getPath())?503:429;
        }
        public String getHeaderField(String name){
            if("X-YKT-Verify-State".equals(name)&&url.getHost().equals("queued.test"))return "not-started";
            return "Retry-After".equals(name)?(url.getPath().endsWith("/verify")?"1":"60"):null;
        }
        public String getCipherSuite(){return "";}
        public Certificate[] getLocalCertificates(){return null;}
        public Certificate[] getServerCertificates(){return null;}
        public void connect(){}
        public void disconnect(){}
        public boolean usingProxy(){return false;}
    }
    interface Call {void run()throws Exception;}
    static void expectStatus(Call request,int expected)throws Exception{
        try{
            request.run();
            throw new AssertionError("expected HTTP "+expected);
        }catch(PlatformClient.ApiException result){
            if(result.status!=expected)throw new AssertionError("expected "+expected+" got "+result.status,result);
        }
    }
    public static void main(String[] args)throws Exception{
        URL.setURLStreamHandlerFactory(protocol->"https".equals(protocol)?new URLStreamHandler(){
            protected URLConnection openConnection(URL url){return new Connection(url);}
        }:null);
        PlatformClient client=new PlatformClient("https://example.test");
        expectStatus(()->client.request(EVENTS,null),429);
        expectStatus(()->client.request(CLEANUP,null),503);
        expectStatus(()->client.request(CLEANUP,null),503);
        expectStatus(()->client.request(EVENTS,null),429);
        expectStatus(()->client.statistics("2026-12-01","2026-12-01",1,""),429);
        expectStatus(()->client.statistics("2026-12-02","2026-12-02",2,""),429);
        if(requests.size()!=3||requests.values().stream().anyMatch(count->count!=1)){
            throw new AssertionError("source rate budget or transport attempts changed: "+requests);
        }
        expectStatus(()->client.recentRecords("2026-12-12"),429);
        if(!"/api/terminal/records".equals(requestedURL.getPath())
            ||!"from=2026-12-12&to=2026-12-12&result=&receipt=&search=&scenicId=0&page=1&recent=3".equals(requestedURL.getQuery()))
            throw new AssertionError("home page must use the optional three-row records query");
        PlatformClient full=new PlatformClient("https://example.test");
        expectStatus(()->full.records("2026-12-01","2026-12-12","DENIED","PENDING","",9,2),429);
        if(!"from=2026-12-01&to=2026-12-12&result=DENIED&receipt=PENDING&search=&scenicId=9&page=2".equals(requestedURL.getQuery()))
            throw new AssertionError("home shortcut changed full record filtering or pagination");
        String key=String.join("",java.util.Collections.nCopies(64,"c"));
        PlatformClient paging=new PlatformClient("https://example.test");
        expectStatus(()->paging.records("2026-12-01","2026-12-12","DENIED","PENDING","a+b",9,2,key),429);
        if(!("from=2026-12-01&to=2026-12-12&result=DENIED&receipt=PENDING&search=a%2Bb&scenicId=9&page=2&summaryKey="+key).equals(requestedURL.getQuery()))
            throw new AssertionError("validator changed the submitted filters");
        PlatformClient invalidKey=new PlatformClient("https://example.test");
        expectStatus(()->invalidKey.records("2026-12-01","2026-12-12","","","",0,1,"&page=99"),429);
        if(requestedURL.getQuery().contains("summaryKey")||!requestedURL.getQuery().endsWith("page=1"))
            throw new AssertionError("malformed validator must request a full response");
        PlatformClient migrated=new PlatformClient("https://yktapi.qiliai.com");
        expectStatus(()->migrated.request("/api/terminal/recovery/drain",null),429);
        if(!"api.hdykt0310.cn".equals(requestedURL.getHost())||!"/api/terminal/recovery/drain".equals(requestedURL.getPath()))
            throw new AssertionError("Recovery submitted to stale or unexpected endpoint: "+requestedURL);
        expectStatus(()->client.request("/api/terminal/login",null),429);
        if(!"example.test".equals(requestedURL.getHost()))throw new AssertionError("Unrelated origin changed");
        for(String host:new String[]{"queued.test","gateway.test"}){
            PlatformClient live=new PlatformClient("https://"+host);
            for(int call=0;call<2;call++){
                try{live.request("/api/terminal/verify",new org.json.JSONObject());throw new AssertionError("unexpected success");}
                catch(PlatformClient.ApiException error){
                    if(error.status!=503||error.retryAfterMillis<=0||(call==1)!=(error.code==PlatformClient.ApiException.LOCAL_BUSY)
                        ||error.verificationNotStarted!=(call==0&&host.equals("queued.test")))throw new AssertionError("wrong refusal signal");
                }
            }
        }
        if(requests.get("/api/terminal/verify")!=2)throw new AssertionError("cooldown ignored");
        System.out.println("PASS: actual transport routes official recovery to new host without redirects and preserves per-route rate limits");
    }
}
"""
json_stub = """
package org.json;
public final class JSONObject {
    public JSONObject(){}
    public JSONObject(String value){}
    public int optInt(String key){return 0;}
    public int optInt(String key,int fallback){return fallback;}
    public String optString(String key,String fallback){return fallback;}
    public Object get(String key){return null;}
    public JSONObject put(String key,Object value){return this;}
}
"""

with tempfile.TemporaryDirectory(prefix="ykt-client-rate-") as work:
    directory = Path(work)
    test_file = directory / "PlatformClientRateLimitTest.java"
    test_file.write_text(test, encoding="utf-8")
    json_file = directory / "JSONObject.java"
    json_file.write_text(json_stub, encoding="utf-8")
    protocol = directory / "TerminalProtocol.java"
    protocol.write_text(
        'package com.lingluren.yikatong.terminal; final class TerminalProtocol { static final String VERSION="fixture"; }',
        encoding="utf-8",
    )
    files = [test_file, json_file, protocol] + [
        source / name for name in ("PlatformClient.java", "TerminalEndpointPolicy.java", "TerminalDrainCoordinator.java")
    ]
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", directory, *files], check=True)
    subprocess.run(["java", "-cp", directory, "com.lingluren.yikatong.terminal.PlatformClientRateLimitTest"], check=True, timeout=20)
