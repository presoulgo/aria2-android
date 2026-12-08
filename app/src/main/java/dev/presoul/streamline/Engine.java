package dev.presoul.streamline;

import android.content.Context;
import android.util.Base64;
import org.json.*;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.TimeUnit;

final class Engine {
    final File state, downloads;
    private final Context context;
    private final File session, log;
    private String secret;
    private int port;
    private Process process;
    Engine(Context c) {
        context = c;
        state = new File(c.getFilesDir(), "aria2");
        File external = c.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS);
        downloads = external != null ? external : new File(c.getFilesDir(), "downloads");
        session = new File(state, "session.txt");
        log = new File(state, "startup.log");
    }
    /** Shared Download/轻流 folder, visible to file managers and kept after uninstall. */
    @SuppressWarnings("deprecation")
    static File publicDir() {
        return new File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "轻流");
    }
    /** Folder for new downloads: the shared folder when writable (Android 11+, or 8–10 with storage permission), else app storage. */
    File target() {
        if (android.os.Build.VERSION.SDK_INT >= 30 || context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            File dir = publicDir(), probe = new File(dir, "qingliu-probe.tmp");
            try {
                if ((dir.isDirectory() || dir.mkdirs()) && (probe.exists() || probe.createNewFile()) && probe.delete()) return dir;
            } catch (IOException | SecurityException ignored) {}
        }
        return downloads;
    }
    /** The download root containing [file], or null when the file lies outside every root. */
    File rootOf(File file) {
        try {
            String path = file.getCanonicalPath();
            for (File r : new File[]{downloads, publicDir()}) {
                File root = r.getCanonicalFile();
                if (path.startsWith(root.getPath() + File.separator)) return root;
            }
        } catch (IOException ignored) {}
        return null;
    }
    /** Engine settings shared by the UI and the service: low-speed mode, its limit and file choice for BitTorrent. */
    static android.content.SharedPreferences prefs(Context c) { return c.getSharedPreferences("engine", 0); }
    /** aria2 value for max-overall-download-limit: the low-speed limit when that mode is on, else 0 (unlimited). */
    static String limit(Context c) {
        android.content.SharedPreferences p = prefs(c);
        return p.getBoolean("turtle", false) ? p.getInt("turtleKiB", 1024) + "K" : "0";
    }
    /** Shows saved history without starting aria2 when nothing is left to resume. */
    boolean hasSession() { return session.length() > 0; }
    void start() throws Exception {
        if (process != null && process.isAlive()) return;
        if ((!state.mkdirs() && !state.isDirectory()) || (!downloads.mkdirs() && !downloads.isDirectory()))
            throw new IOException("无法创建下载目录");
        if (!session.exists() && !session.createNewFile()) throw new IOException("无法创建任务文件");
        File binary = new File(context.getApplicationInfo().nativeLibraryDir, "libaria2c.so");
        if (!binary.canExecute()) throw new IOException("没有可执行的 ARM64 aria2 引擎");
        File ca = new File(state, "android-ca.pem");
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((java.security.KeyStore) null);
        try (Writer out = new BufferedWriter(new FileWriter(ca))) {
            int count = 0;
            for (TrustManager item : factory.getTrustManagers()) if (item instanceof X509TrustManager) {
                for (X509Certificate cert : ((X509TrustManager)item).getAcceptedIssuers()) {
                    out.write("-----BEGIN CERTIFICATE-----\n");
                    out.write(Base64.encodeToString(cert.getEncoded(), Base64.DEFAULT));
                    out.write("-----END CERTIFICATE-----\n");
                    count++;
                }
            }
            if (count == 0) throw new IOException("没有找到系统 CA 证书");
        }
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        }
        secret = UUID.randomUUID().toString() + UUID.randomUUID().toString();
        ProcessBuilder b = new ProcessBuilder(binary.getAbsolutePath(), "--no-conf=true",
            "--enable-rpc=true", "--rpc-listen-all=false", "--rpc-allow-origin-all=false",
            "--rpc-listen-port=" + port, "--rpc-secret=" + secret, "--stop-with-process=" + android.os.Process.myPid(),
            "--dir=" + downloads.getAbsolutePath(), "--input-file=" + session.getAbsolutePath(),
            "--save-session=" + session.getAbsolutePath(), "--save-session-interval=15", "--force-save=false",
            "--continue=true", "--max-concurrent-downloads=3", "--split=8",
            "--max-connection-per-server=8", "--min-split-size=4M", "--disk-cache=16M",
            "--max-overall-download-limit=" + limit(context),
            "--file-allocation=none", "--seed-time=0", "--follow-torrent=false",
            "--dht-file-path=" + new File(state, "dht.dat"), "--dht-file-path6=" + new File(state,"dht6.dat"),
            "--bt-save-metadata=true", "--ca-certificate=" + ca.getAbsolutePath(), "--check-certificate=true",
            "--console-log-level=error", "--summary-interval=0", "--enable-color=false");
        b.directory(state);
        b.environment().put("HOME", state.getAbsolutePath());
        b.redirectErrorStream(true).redirectOutput(log);
        process = b.start();
        for (int i=0; i<35 && process.isAlive(); i++) {
            try { rpc("aria2.getVersion"); return; }
            catch (Exception ignored) { Thread.sleep(120); }
        }
        stop();
        // Engine output may include private URLs; do not surface it in the UI.
        throw new IOException("aria2 启动失败，请重新打开应用后重试");
    }
    boolean alive() { return process != null && process.isAlive(); }
    Object rpc(String method, Object... args) throws Exception {
        JSONArray params = new JSONArray().put("token:" + secret);
        for (Object arg : args) params.put(arg);
        JSONObject payload = new JSONObject().put("jsonrpc","2.0").put("id","q").put("method",method).put("params",params);
        HttpURLConnection c = (HttpURLConnection)new URL("http://127.0.0.1:" + port + "/jsonrpc").openConnection(Proxy.NO_PROXY);
        try {
            c.setRequestMethod("POST"); c.setDoOutput(true); c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(700); c.setReadTimeout(4000);
            c.setRequestProperty("Content-Type","application/json");
            byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
            try (InputStream in = c.getInputStream()) {
                JSONObject response = new JSONObject(new String(read(in, 16 * 1024 * 1024), StandardCharsets.UTF_8));
                JSONObject error = response.optJSONObject("error");
                if (error != null) throw new IOException(error.optString("message","aria2 RPC 请求失败"));
                return response.get("result");
            }
        } finally { c.disconnect(); }
    }
    void stop() {
        if (alive()) {
            // SIGTERM asks aria2 to flush its session before the app releases it.
            process.destroy();
            try { if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); process.destroyForcibly(); }
        }
        process = null;
    }
    static byte[] read(InputStream in, int limit) throws IOException {
        if (in == null) throw new IOException("无法读取文件");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        for (int n; (n=in.read(chunk)) != -1;) {
            if (n > limit - out.size()) throw new IOException("数据超出大小限制");
            out.write(chunk,0,n);
        }
        return out.toByteArray();
    }
}
