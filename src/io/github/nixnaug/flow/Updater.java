package io.github.nixnaug.flow;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

/** 查 GitHub 上有没有新版本。只问不装：用户点了更新才下载，装之前核对签名，最后由系统再确认一次。 */
final class Updater {
    static final String REPO = "NIXNAUG/Flow";
    private static final String TAG = "Flow";
    private static final long EVERY = 12 * 3600000L;

    /** 比现在新的版本号，空串是没有。 */
    static volatile String latest = "";
    static volatile String notes = "";
    /** 下载进度 0～100，-1 是没在下载。 */
    static volatile int progress = -1;
    private static volatile String link = "";
    private static volatile String digest = "";
    /** 这一次更新的口令，系统安装器回话时原样带回来，对不上的不理。 */
    static volatile String token = "";

    private Updater() {}

    /** 打开 App 时调用：隔一段时间才真的查，查不到就算了，不打扰。 */
    static void auto(final Context c) {
        final Prefs prefs = new Prefs(c);
        if (!prefs.autoUpdate() || System.currentTimeMillis() - prefs.updateChecked() < EVERY) return;
        new Thread("update-check") {
            @Override public void run() {
                try {
                    check(c);
                } catch (Exception e) {
                    Log.i(TAG, "update check: " + e.getMessage());
                }
            }
        }.start();
    }

    /** 返回有没有新版本。在后台线程上调用。 */
    static boolean check(Context c) throws Exception {
        JSONObject release = new JSONObject(new String(fetchBytes("https://api.github.com/repos/" + REPO + "/releases/latest"), "UTF-8"));
        new Prefs(c).put("updateChecked", System.currentTimeMillis());
        String version = release.optString("tag_name").replaceAll("^[vV]", "");
        JSONArray assets = release.optJSONArray("assets");
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (!a.optString("name").endsWith(".apk") || !newer(version, version(c))) continue;
            link = a.getString("browser_download_url");
            digest = a.optString("digest").replace("sha256:", "");
            notes = release.optString("body").trim();
            latest = version;
            return true;
        }
        latest = "";
        return false;
    }

    /** 26.10 比 26.9 新，不能按文字比。 */
    static boolean newer(String a, String b) {
        String[] x = a.split("[^0-9]+"), y = b.split("[^0-9]+");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && !x[i].isEmpty() ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length && !y[i].isEmpty() ? Integer.parseInt(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    private static String version(Context c) throws PackageManager.NameNotFoundException {
        return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
    }

    /** 下载、核对，然后交给系统安装。在后台线程上调用。 */
    static void install(Context c) throws Exception {
        if (link.isEmpty() || progress >= 0) return;
        File file = new File(c.getCacheDir(), "update.apk");
        progress = 0;
        try {
            fetchFile(link, file);
            verify(c, file);
            PackageInstaller installer = c.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(c.getPackageName());
            PackageInstaller.Session session = installer.openSession(installer.createSession(params));
            try {
                OutputStream to = session.openWrite("app", 0, file.length());
                InputStream in = new FileInputStream(file);
                try {
                    byte[] buf = new byte[65536];
                    for (int n; (n = in.read(buf)) > 0; ) to.write(buf, 0, n);
                    session.fsync(to);
                } finally {
                    in.close();
                    to.close();
                }
                byte[] random = new byte[16];
                new SecureRandom().nextBytes(random);
                token = hex(random);
                // 接收的组件不对外开放，别的应用发不进来。
                Intent back = new Intent(c, InstallReceiver.class).putExtra(InstallReceiver.TOKEN, token);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                session.commit(PendingIntent.getBroadcast(c, 7, back, flags).getIntentSender());
            } finally {
                session.close();
            }
        } finally {
            progress = -1;
            file.delete();
        }
    }

    /** 必须是同一个应用、同一把签名。系统装的时候也会查，这里先查能给出看得懂的提示。 */
    private static void verify(Context c, File file) throws Exception {
        if (!digest.isEmpty()) {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            InputStream in = new FileInputStream(file);
            try {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) sha.update(buf, 0, n);
            } finally {
                in.close();
            }
            if (!hex(sha.digest()).equalsIgnoreCase(digest)) throw new IOException(Lang.t("安装包没下载完整，请再试一次", "Incomplete download. Please try again"));
        }
        PackageInfo fresh = c.getPackageManager().getPackageArchiveInfo(file.getPath(), PackageManager.GET_SIGNATURES);
        PackageInfo mine = c.getPackageManager().getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
        if (fresh == null || !c.getPackageName().equals(fresh.packageName) || !same(fresh.signatures, mine.signatures)) {
            throw new IOException(Lang.t("安装包的签名不对，没有安装", "APK signature mismatch. Installation cancelled"));
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder hex = new StringBuilder();
        for (byte b : bytes) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    private static boolean same(Signature[] a, Signature[] b) {
        return a != null && b != null && a.length > 0 && Arrays.equals(a, b);
    }

    /** 代理开着就先走代理，不行再直连。每次尝试都用新流，避免失败重试拼坏数据。 */
    private static byte[] fetchBytes(String address) throws IOException {
        if (ProxyService.running) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                get(address, new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", ChainConfig.PORT)), out, 0);
                return out.toByteArray();
            } catch (IOException ignored) {
                // 代理不通时再直连试一次。
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        get(address, Proxy.NO_PROXY, out, 0);
        return out.toByteArray();
    }

    private static void fetchFile(String address, File file) throws IOException {
        if (ProxyService.running) {
            try {
                downloadTo(address, new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", ChainConfig.PORT)), file);
                return;
            } catch (IOException e) {
                if (progress > 0) throw new IOException(Lang.t("下载中断了，请再试一次", "Download interrupted. Please try again"), e);
                file.delete();
            }
        }
        downloadTo(address, Proxy.NO_PROXY, file);
    }

    private static void downloadTo(String address, Proxy proxy, File file) throws IOException {
        OutputStream out = new FileOutputStream(file);
        try {
            get(address, proxy, out, 1);
        } finally {
            out.close();
        }
    }

    private static void get(String address, Proxy proxy, OutputStream out, int track) throws IOException {
        URL url = new URL(address);
        for (int hop = 0; hop < 6; hop++) {
            if (!"https".equals(url.getProtocol())) throw new IOException(Lang.t("下载地址不安全", "Insecure download URL"));
            HttpURLConnection http = (HttpURLConnection) url.openConnection(proxy);
            try {
                http.setConnectTimeout(12000);
                http.setReadTimeout(30000);
                http.setInstanceFollowRedirects(false);
                http.setRequestProperty("User-Agent", "flow-app");
                int code = http.getResponseCode();
                if (code >= 300 && code < 400 && http.getHeaderField("Location") != null) {
                    url = new URL(url, http.getHeaderField("Location"));
                    continue;
                }
                if (code == 404) throw new IOException(Lang.t("还没有发布过版本", "No releases published yet"));
                if (code != 200) throw new IOException(Lang.t("服务器返回 ", "Server returned ") + code);
                long total = http.getContentLengthLong(), done = 0;
                InputStream in = http.getInputStream();
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) {
                    out.write(buf, 0, n);
                    done += n;
                    if (track == 1 && total > 0) progress = (int) (done * 100 / total);
                    if (done > 200L << 20) throw new IOException(Lang.t("内容过大", "File too large"));
                }
                if (total > 0 && done != total) throw new IOException(Lang.t("下载中断了，请再试一次", "Download interrupted. Please try again"));
                return;
            } finally {
                http.disconnect();
            }
        }
        throw new IOException(Lang.t("重定向次数过多", "Too many redirects"));
    }
}