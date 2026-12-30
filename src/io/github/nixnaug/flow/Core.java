package io.github.nixnaug.flow;

import android.content.Context;
import android.os.Build;
import com.follow.clash.core.mobile.Mobile;
import com.follow.clash.core.mobile.ResultHandler;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/** 对原版代理核心（libclash.so）的同步调用。不能在主线程用。 */
final class Core {
    /** 旧版用来分流国内网站的数据，现在不需要了。 */
    private static final String[] OLD = {"GEOIP.metadb", "GEOSITE.dat"};
    private static boolean ready;

    private Core() {}

    static File home(Context c) {
        return new File(c.getFilesDir(), "core");
    }

    /** 初始化核心，重复调用无副作用。 */
    static synchronized void init(Context c) throws Exception {
        if (ready) return;
        File home = home(c);
        if (!home.isDirectory() && !home.mkdirs()) throw new IOException(Lang.t("无法创建目录 ", "Cannot create directory ") + home);
        for (String name : OLD) new File(home, name).delete();
        call("core.init", new JSONObject().put("home-dir", home.getPath()).put("version", Build.VERSION.SDK_INT), 30);
        ready = true;
    }

    /** 调用核心方法，返回 result；核心报错时抛出它给的原因。 */
    static Object call(String method, JSONObject arguments, int timeoutSeconds) throws Exception {
        JSONObject request = new JSONObject()
                .put("id", "1")
                .put("method", method)
                .put("arguments", arguments == null ? JSONObject.NULL : arguments);
        final CountDownLatch done = new CountDownLatch(1);
        final byte[][] answer = new byte[1][];
        Mobile.invokeMethod(request.toString(), new ResultHandler() {
            @Override public void onResult(byte[] data) {
                answer[0] = data;
                done.countDown();
            }
        });
        if (!done.await(timeoutSeconds, TimeUnit.SECONDS)) throw new IOException(Lang.t("核心没有响应：", "Core did not respond: ") + method);
        JSONObject response = parse(answer[0]);
        JSONObject error = response.optJSONObject("error");
        if (error != null) throw new IOException(error.optString("message", Lang.t("核心错误", "Core error")));
        return response.isNull("result") ? null : response.get("result");
    }

    /** 过大的结果由核心写进文件，只回一个路径。 */
    private static JSONObject parse(byte[] data) throws IOException, JSONException {
        JSONObject response = new JSONObject(new String(data == null ? new byte[0] : data, "UTF-8"));
        String path = response.optString("file", "");
        if (path.isEmpty()) return response;
        File file = new File(path);
        try {
            return new JSONObject(new String(read(file), "UTF-8"));
        } finally {
            file.delete();
        }
    }

    static byte[] read(File file) throws IOException {
        InputStream in = new FileInputStream(file);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    static void write(File file, byte[] data) throws IOException {
        File part = new File(file.getPath() + ".part");
        FileOutputStream out = new FileOutputStream(part);
        try {
            out.write(data);
        } finally {
            out.close();
        }
        if (!part.renameTo(file)) throw new IOException(Lang.t("无法写入 ", "Cannot write ") + file);
    }
}
