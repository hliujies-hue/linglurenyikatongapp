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
    static final class Connection extends HttpsURLConnection {
        Connection(URL url){super(url);}
        public int getResponseCode(){
            requests.merge(url.getPath(),1,Integer::sum);
            return CLEANUP.equals(url.getPath())?503:429;
        }
        public String getHeaderField(String name){return "Retry-After".equals(name)?"60":null;}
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
        expectStatus(()->client.request(EVENTS,null),429);
        expectStatus(()->client.statistics("2026-12-01","2026-12-01"),429);
        expectStatus(()->client.statistics("2026-12-02","2026-12-02"),429);
        if(requests.size()!=3||requests.values().stream().anyMatch(count->count!=1)){
            throw new AssertionError("source rate budget or transport attempts changed: "+requests);
        }
        System.out.println("PASS: event 429 preserves cleanup and rate budget survives changes to a query string");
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
