package com.lingluren.yikatong.terminal;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import org.json.JSONObject;

/** JVM fixture only. All I/O stays on loopback. Both production clients use ordinary certificate checks. */
public final class TerminalApkIsolationTest {
    static final int STREAMS = 70;
    static final String APK = "/api/terminal/apks/" + "a".repeat(32) + "-" + "b".repeat(64) + ".apk";
    static final byte[] BODY = new byte[65536];
    final CountDownLatch receiving = new CountDownLatch(STREAMS), release = new CountDownLatch(1);
    final Set<Integer> apkSockets = ConcurrentHashMap.newKeySet(), apiSockets = ConcurrentHashMap.newKeySet();
    final AtomicInteger calls = new AtomicInteger(), continuations = new AtomicInteger();
    final Queue<String> errors = new ConcurrentLinkedQueue<>();
    String origin;
    volatile boolean held = true;

    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    void serve(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        String token = ex.getRequestHeaders().getFirst("Authorization");
        String rate = ex.getRequestHeaders().getFirst("X-YKT-Terminal-Rate");
        int port = ex.getRemoteAddress().getPort();
        try (ex) {
            if (path.endsWith(".apk")) {
                boolean internal = path.equals(APK) && !ex.getRequestHeaders().getFirst("Host").startsWith("localhost");
                if (token != null || !Objects.equals(rate, internal ? "download-only" : null)) errors.add("APK credentials");
                if (!"identity".equals(ex.getRequestHeaders().getFirst("Accept-Encoding"))) errors.add("APK encoding");
                String range = ex.getRequestHeaders().getFirst("Range");
                if (path.equals("/jump.apk")) {
                    ex.getResponseHeaders().add("Location", origin.replace("127.0.0.1","localhost") + APK);
                    ex.sendResponseHeaders(302, -1);
                    return;
                }
                if (path.equals("/rate.apk")) {
                    ex.getResponseHeaders().add("Retry-After", "2");
                    ex.sendResponseHeaders(429, -1);
                    return;
                }
                if (range != null && path.equals("/reset.apk")) {
                    ex.sendResponseHeaders(416, -1);
                    return;
                }
                int offset = (range == null || path.equals("/full.apk")) ? 0 :
                    Integer.parseInt(range.substring(6,range.length()-1));
                if (offset > 0) {
                    continuations.incrementAndGet();
                    ex.getResponseHeaders().add("Content-Range","bytes "+offset+"-"+(BODY.length-1)+"/"+BODY.length);
                }
                if (held) apkSockets.add(port);
                ex.sendResponseHeaders(offset == 0 ? 200 : 206, BODY.length-offset);
                OutputStream out = ex.getResponseBody();
                if (held) {
                    out.write(BODY, 0, BODY.length/2);
                    out.flush();
                    try {
                        if (!release.await(25, TimeUnit.SECONDS)) errors.add("download release timeout");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    offset = BODY.length/2;
                }
                out.write(BODY, offset, BODY.length-offset);
            } else {
                if (!Objects.equals(token, path.contains("/recovery/") ? null : "Bearer fixture-token") || rate != null)
                    errors.add("API credentials");
                apiSockets.add(port);
                calls.incrementAndGet();
                ex.getRequestBody().readAllBytes();
                byte[] json = "{\"code\":0,\"data\":{\"ok\":true}}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, json.length);
                ex.getResponseBody().write(json);
            }
        }
    }

    void download(TerminalApkTransfer transfer, Path file, String path, boolean resume,
                  TerminalApkTransfer.Backoff backoff, TerminalApkTransfer.Progress progress) throws Exception {
        transfer.download(new URL(origin + path), file.toFile(), resume,
            url -> TerminalEndpointPolicy.isPlatformAPK(origin,url) ? "download-only" : "",
            () -> {}, backoff, progress);
        require(Arrays.equals(Files.readAllBytes(file),BODY), "corrupted file");
    }

    void test(Path root, ExecutorService pool) throws Exception {
        new Random(77).nextBytes(BODY);
        TerminalApkTransfer.Backoff immediate = seconds -> { throw new AssertionError("unexpected 429"); };
        List<Future<?>> transfers = new ArrayList<>();
        List<TerminalApkTransfer> workers = new ArrayList<>();
        for (int i=0;i<STREAMS;i++){
            TerminalApkTransfer worker = new TerminalApkTransfer();
            workers.add(worker);
            Path target = root.resolve(i + ".part");
            transfers.add(pool.submit(() -> {
                boolean[] started = {false};
                download(worker, target, APK, true, immediate, (done, all) -> {
                    if (!started[0]) {started[0] = true;receiving.countDown();}
                });
                return null;
            }));
        }
        require(receiving.await(15,TimeUnit.SECONDS), "missing APK streams " + receiving.getCount());
        require(apkSockets.size()==STREAMS,"not all sockets opened");
        workers.get(0).cancel();
        try { transfers.get(0).get(3, TimeUnit.SECONDS); throw new AssertionError("cancel failed"); }
        catch (ExecutionException cancelled) { require(cancelled.getCause() instanceof IOException,"wrong cancellation"); }
        Path partial=root.resolve("0.part");
        require(Files.size(partial)>0 && Files.size(partial)<BODY.length,"lost resumable bytes");
        List<Future<Long>> requests = new ArrayList<>();
        PlatformClient api = new PlatformClient(origin);
        api.token("fixture-token");
        for(int i=0;i<STREAMS;i++){
            for(String route : new String[]{"heartbeat","verify","recovery/events/ack"}){
                requests.add(pool.submit(() -> {
                    long started=System.nanoTime();
                    require(api.request("/api/terminal/"+route,new JSONObject()).optBoolean("ok"),route);
                    return (System.nanoTime()-started)/1_000_000;
                }));
            }
        }
        List<Long> times = new ArrayList<>();
        for (Future<Long> apiRequest : requests) times.add(apiRequest.get(10, TimeUnit.SECONDS));
        require(calls.get()==3*STREAMS && Collections.disjoint(apkSockets, apiSockets),"API blocked or sockets shared");
        held=false;
        release.countDown();
        for(Future<?> transfer : transfers.subList(1,STREAMS)) transfer.get(5,TimeUnit.SECONDS);
        TerminalApkTransfer.Progress quiet = (done,total) -> {};
        download(new TerminalApkTransfer(),partial,APK,true,immediate,quiet);
        require(continuations.get()==1,"did not resume cancelled download");
        for(String path : new String[]{"/reset.apk","/full.apk","/jump.apk"}){
            Files.write(partial,new byte[100]);
            download(new TerminalApkTransfer(),partial,path,!path.equals("/jump.apk"),immediate,quiet);
        }
        int[] retries={0};
        try {
            download(new TerminalApkTransfer(),partial,"/rate.apk",false,seconds->{
                require(seconds==2,"bad retry header");
                retries[0]++;
            },quiet);
            throw new AssertionError("unbounded retry");
        } catch(IOException expected){require(retries[0]==2,"retry count");}
        require(continuations.get()==1 && errors.isEmpty(),"unexpected range or credentials "+errors);
        for(String mode : new String[]{"SINGLE","CONTINUOUS"}){
            JSONObject event=new JSONObject().put("failure","PLATFORM_TIMEOUT").put("sequence",1);
            String payload=event.toString();
            JSONObject request=TerminalProtocol.liveRequest(event,mode);
            require(request.getString("verifyMode").equals(mode)&&payload.equals(event.toString()),"journal payload changed");
        }
        Collections.sort(times);
        System.out.printf("PASS loopback TLS: %d APK sockets, one cancellation/resume, %d APIs, p95=%d ms max=%d ms, isolated headers, 206/416/200/redirect/429, original journal preserved%n",
            STREAMS,calls.get(),times.get((int)Math.ceil(times.size()*0.95)-1),times.get(times.size()-1));
    }

    public static void main(String[] args) throws Exception {
        TerminalApkIsolationTest test = new TerminalApkIsolationTest();
        Path root = Path.of(args[0]);
        char[] password = "fixture-only".toCharArray();
        KeyStore store = KeyStore.getInstance(root.resolve("fixture.p12").toFile(), password);
        KeyManagerFactory keys=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store,password);
        SSLContext ssl=SSLContext.getInstance("TLS");
        ssl.init(keys.getKeyManagers(),null,null);
        HttpsServer server=HttpsServer.create(new InetSocketAddress("127.0.0.1",0),128);
        server.setHttpsConfigurator(new HttpsConfigurator(ssl));
        server.createContext("/",test::serve);
        ExecutorService pool=Executors.newFixedThreadPool(STREAMS+12);
        ExecutorService responses=Executors.newFixedThreadPool(STREAMS+16);
        server.setExecutor(responses);
        server.start();
        test.origin="https://127.0.0.1:"+server.getAddress().getPort();
        try {test.test(root,pool);}
        finally {test.release.countDown();server.stop(0);responses.shutdownNow();pool.shutdownNow();}
    }
}
