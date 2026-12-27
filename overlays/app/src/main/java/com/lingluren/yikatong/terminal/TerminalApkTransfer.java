package com.lingluren.yikatong.terminal;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** One foreground APK transfer. No platform API socket, cookie jar, token or dispatcher is shared. */
final class TerminalApkTransfer {
    private static final long LIMIT = 512L * 1024 * 1024;
    private static final long RESERVE = 32L * 1024 * 1024;

    interface RateProof { String forURL(URL url); }
    interface Guard { void check() throws IOException; }
    interface Backoff { void waitSeconds(long seconds) throws Exception; }
    interface Progress { void report(long downloaded,long length); }

    // Create on the download worker. PlatformClient continues using HttpsURLConnection.
    // Use the normal OS trust store, hostname checks and proxy selection. Follow no
    // redirects implicitly: the scoped rate proof must be evaluated at every hop.
    private final OkHttpClient client = new OkHttpClient.Builder()
        .connectionPool(new ConnectionPool(0, 1, TimeUnit.SECONDS))
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build();
    private volatile Call active;
    private volatile boolean cancelled;

    void cancel() {
        cancelled = true;
        Call current = active;
        if (current != null) current.cancel();
    }

    private void check(Guard guard) throws IOException {
        if (cancelled) throw new IOException("下载已取消");
        guard.check();
    }

    void download(URL target, File file, boolean resume, RateProof proof, Guard guard,
                  Backoff backoff, Progress progress) throws Exception {
        long offset = resume && file.isFile() ? file.length() : 0;
        int redirects = 0, rateRetries = 0;
        while (true) {
            check(guard);
            if (!"https".equalsIgnoreCase(target.getProtocol()) || target.getHost().isEmpty()
                    || target.getUserInfo() != null || target.getRef() != null) {
                throw new IOException("更新地址必须是有效的 HTTPS 安装包地址");
            }
            Request.Builder request = new Request.Builder().url(target)
                .header("Accept-Encoding", "identity");
            // Evaluate against the actual, canonical URL used on the wire.
            String rate = proof.forURL(request.build().url().url());
            if (!rate.isEmpty()) request.header("X-YKT-Terminal-Rate", rate);
            if (offset > 0) request.header("Range", "bytes=" + offset + "-");
            Call call = client.newCall(request.build());
            active = call;
            long retry;
            try {
                check(guard);
                try (Response response = call.execute()) {
                    int status = response.code();
                    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                        String location = response.header("Location");
                        if (location == null || redirects++ >= 4) throw new IOException("下载地址重定向异常");
                        target = new URL(response.request().url().url(), location);
                        continue;
                    }
                    if (status == 429) {
                        retry = PlatformClient.retryAfterSeconds(response.header("Retry-After"));
                        if (rateRetries++ >= 2 || retry > 120) {
                            throw new IOException("平台正在限流，请等待 " + retry + " 秒后继续下载");
                        }
                    } else {
                        if (status == 416 && offset > 0) {
                            reset(file, guard);
                            offset = 0;
                            continue;
                        }
                        if (status != 200 && status != 206) throw new IOException("安装包下载失败，HTTP " + status);
                        TerminalDownloadRange range;
                        try {
                            range = TerminalDownloadRange.parse(status, offset,
                                response.header("Content-Range"), response.header("Content-Length"));
                        } catch (IOException mismatch) {
                            if (offset <= 0) throw mismatch;
                            reset(file, guard);
                            offset = 0;
                            continue;
                        }
                        write(response.body(), range, file, guard, progress);
                        return;
                    }
                }
            } finally {
                active = null;
            }
            backoff.waitSeconds(retry);
        }
    }

    private void reset(File file, Guard guard) throws IOException {
        check(guard);
        if (!file.delete()) throw new IOException("无法重置更新缓存");
    }

    private void write(ResponseBody body, TerminalDownloadRange range, File file,
                       Guard guard, Progress progress) throws IOException {
        if (body == null) throw new IOException("安装包下载不完整，请重试");
        long length = range.total, total = range.offset;
        if (length > LIMIT) throw new IOException("安装包超过 512MB");
        check(guard);
        // A full 200 replaces a previously interrupted range, even if the server ignored Range.
        long reclaimable = total == 0 ? file.length() : 0;
        long remaining = length > 0 ? length - total : LIMIT - total;
        if (file.getParentFile().getUsableSpace() + reclaimable < remaining + RESERVE) {
            throw new IOException("存储空间不足，请释放空间后重试");
        }
        // A busy site can need more than 30 minutes even with a healthy stream.
        // The socket read timeout covers stalls. The user can pause at any time.
        try (InputStream in = body.byteStream(); FileOutputStream out = new FileOutputStream(file, total > 0)) {
            long last = 0;
            byte[] buffer = new byte[65536];
            int count;
            while ((count = in.read(buffer)) != -1) {
                check(guard);
                total += count;
                if (total > LIMIT) throw new IOException("安装包超过 512MB");
                if (length >= 0 && total > length) throw new IOException("安装包长度与服务器声明不匹配");
                out.write(buffer, 0, count);
                long now = System.nanoTime();
                if (last == 0 || now - last >= TimeUnit.MILLISECONDS.toNanos(250)) {
                    last = now;
                    progress.report(total, length);
                }
            }
        }
        check(guard);
        if (total == 0 || (length >= 0 && total != length)) throw new IOException("安装包下载不完整，请重试");
        progress.report(total, length);
    }
}
