package io.github.nixnaug.flow;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.NotificationManager;
import android.app.UiModeManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.ColorDrawable;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import com.follow.clash.core.mobile.Mobile;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * 界面是 assets/index.html，风格仿 FlClash。它每秒通过 Bridge 取一次状态。
 * 网页只加载包里的文件，不联网，也不允许跳转。
 */
public class MainActivity extends Activity {
    private static final String TAG = "Flow";
    private static final int ASK_VPN = 1;
    private static final int ASK_NOTE = 2;
    private static final int ASK_CAMERA = 4;
    private static final int ASK_PICTURE = 5;
    /** 安卓保留给应用内网页的域名，不会真的联网；用 https 地址相机才可用。 */
    private static final String PAGE = "https://appassets.androidplatform.net/";

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private Prefs prefs;
    private WebView web;
    private int barTop;
    private int barBottom;

    private PermissionRequest camera;
    private ValueCallback<Uri[]> chosen;
    /** 正在等的授权通过后，还要打开热点。 */
    private boolean withHotspot;
    /** 正在运行时打开虚拟网卡，等 VPN 授权。 */
    private boolean withTun;

    private volatile String via = "";
    private volatile long viaAt;
    private static final long IP_MILLIS = 300000;

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = new Prefs(this);
        prefs.adopt();
        Updater.auto(getApplicationContext());
        // 调试包可以在电脑的 chrome://inspect 里看这个页面。
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        web.setVerticalScrollBarEnabled(false);
        // 滑到头时系统会拉伸整个网页，底栏也会跟着动，所以关掉。
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setTextZoom(100);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return true;
            }

            @Override public void onPageFinished(WebView view, String url) {
                sendInsets();
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return local(request.getUrl());
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest request) {
                askCamera(request);
            }

            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                    FileChooserParams params) {
                if (chosen != null) chosen.onReceiveValue(null);
                chosen = callback;
                try {
                    startActivityForResult(params.createIntent(), ASK_PICTURE);
                } catch (RuntimeException e) {
                    chosen = null;
                    toast(Lang.t("打不开相册", "Cannot open file picker"));
                    return false;
                }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "app");
        FrameLayout root = new FrameLayout(this);
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                spread(view, insets);
                return insets;
            }
        });
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        look();
        Helper.wake(this);
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    // 没在运行时节点池还没读进来；运行中不动它，免得冲掉测速结果。
                    if (Pairing.pairs.isEmpty()) Pairing.load(Nodes.load(MainActivity.this));
                } catch (Throwable e) {
                    Log.w(TAG, "nodes", e);
                }
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (!isDestroyed()) web.loadUrl(PAGE + "index.html");
                    }
                });
            }
        });
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != 0) {
            requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, ASK_NOTE);
        }
    }

    /** 等着打开的系统安装确认页，由 InstallReceiver 放进来。 */
    static volatile Intent confirm;
    private static MainActivity front;

    /** 主线程调用。界面不在前面时先不弹，回到 App 再弹。 */
    static void askInstall() {
        Intent page = confirm;
        if (front == null || page == null) return;
        confirm = null;
        try {
            front.startActivity(page);
        } catch (RuntimeException e) {
            Log.w(TAG, "install", e);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        web.onResume();
        front = this;
        askInstall();
        // 回到 App 时，隔得久了就重测，列表和实际用的都是新的。
        if (ProxyService.running && !Pairing.busy && System.currentTimeMillis() - Pairing.tested > 120000) send(ProxyService.FRESHEN);
    }

    @Override protected void onPause() {
        if (front == this) front = null;
        web.onPause();
        super.onPause();
    }

    @Override protected void onDestroy() {
        io.shutdown();
        ((ViewGroup) web.getParent()).removeView(web);
        web.destroy();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        web.evaluateJavascript("typeof back==='function'&&back()", new ValueCallback<String>() {
            @Override public void onReceiveValue(String handled) {
                if (!"true".equals(handled)) moveTaskToBack(true);
            }
        });
    }

    private void toast(final String message) {
        ui.post(new Runnable() {
            @Override public void run() {
                if (!isDestroyed()) web.evaluateJavascript("toast(" + JSONObject.quote(message) + ")", null);
            }
        });
    }

    // ---------- 连接 ----------

    /** 主线程调用。hotspot：连上后接着打开手机热点。 */
    private void begin(boolean hotspot) {
        withHotspot = hotspot;
        Intent consent = prefs.tun() ? VpnService.prepare(this) : null;
        if (consent == null) launch();
        else startActivityForResult(consent, ASK_VPN);
    }

    private void launch() {
        prefs.put("wanted", true);
        ProxyService.send(this, withHotspot ? ProxyService.HOTSPOT_ON : ProxyService.START);
        askBackground();
    }

    /** 不在省电白名单里，锁屏久了会被系统关掉。只在第一次启动时问一次。 */
    @SuppressLint("BatteryLife")
    private void askBackground() {
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        if (prefs.askedBackground() || power.isIgnoringBatteryOptimizations(getPackageName())) return;
        prefs.put("askedBackground", true);
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException e) {
            Log.w(TAG, "battery", e);
        }
    }

    /** 虚拟网卡开关。打开要有 VPN 授权；运行中马上生效。 */
    private void turnTun(boolean on) {
        Intent consent = on && ProxyService.running ? VpnService.prepare(this) : null;
        if (consent != null) {
            withTun = true;
            startActivityForResult(consent, ASK_VPN);
            return;
        }
        prefs.put("tun", on);
        if (ProxyService.running) ProxyService.send(this, ProxyService.RELOAD);
    }

    // ---------- 深色和浅色 ----------

    private boolean night() {
        String theme = prefs.theme();
        if (!theme.isEmpty()) return theme.equals("dark");
        return (Resources.getSystem().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** 系统栏图标和底色跟着换，再告诉网页。 */
    private void look() {
        Configuration mode = new Configuration(getResources().getConfiguration());
        mode.uiMode = mode.uiMode & ~Configuration.UI_MODE_NIGHT_MASK
                | (night() ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        int page = createConfigurationContext(mode).getColor(R.color.page);
        getWindow().setBackgroundDrawable(new ColorDrawable(page));
        ((View) web.getParent()).setBackgroundColor(page);
        web.setBackgroundColor(page);
        fullScreen();
        web.evaluateJavascript("typeof look==='function'&&look(" + night() + ")", null);
    }

    @Override public void onConfigurationChanged(Configuration changed) {
        super.onConfigurationChanged(changed);
        look();
    }

    /** 安卓 12 以上把选择告诉系统，启动画面也跟着变。 */
    private void tellSystem() {
        if (Build.VERSION.SDK_INT < 31) return;
        String theme = prefs.theme();
        ((UiModeManager) getSystemService(UI_MODE_SERVICE)).setApplicationNightMode(theme.equals("dark")
                ? UiModeManager.MODE_NIGHT_YES : theme.equals("light") ? UiModeManager.MODE_NIGHT_NO : UiModeManager.MODE_NIGHT_AUTO);
    }

    // ---------- 铺满全屏 ----------

    /** 背景要一直铺到状态栏和导航条下面。 */
    @SuppressWarnings("deprecation")
    private void fullScreen() {
        Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false);
        View decor = window.getDecorView();
        int flags = decor.getSystemUiVisibility() | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        int dark = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        flags = night() ? flags & ~dark : flags | dark;
        decor.setSystemUiVisibility(flags);
    }

    /** 键盘弹出时把网页顶上去；其余时候把系统栏高度告诉网页，由它自己留白。 */
    @SuppressWarnings("deprecation")
    private void spread(View root, WindowInsets insets) {
        int top, bottom, keyboard;
        if (Build.VERSION.SDK_INT >= 30) {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            top = bars.top;
            bottom = bars.bottom;
            keyboard = insets.getInsets(WindowInsets.Type.ime()).bottom;
            root.setPadding(bars.left, 0, bars.right, keyboard);
        } else {
            top = insets.getSystemWindowInsetTop();
            bottom = insets.getStableInsetBottom();
            keyboard = insets.getSystemWindowInsetBottom() > bottom ? insets.getSystemWindowInsetBottom() : 0;
            root.setPadding(insets.getSystemWindowInsetLeft(), 0, insets.getSystemWindowInsetRight(), keyboard);
        }
        barTop = top;
        barBottom = keyboard > 0 ? 0 : bottom;
        sendInsets();
    }

    private void sendInsets() {
        float density = getResources().getDisplayMetrics().density;
        web.evaluateJavascript("typeof insets==='function'&&insets(" + Math.round(barTop / density) + ","
                + Math.round(barBottom / density) + ")", null);
    }

    /** 只提供包里的两个文件，其他地址一律 404，网页因此没有任何联网能力。 */
    private WebResourceResponse local(Uri url) {
        // 问号后面只是告诉网页先打开哪一页。
        String name = url.toString().equals(PAGE + "index.html") || url.toString().equals(PAGE + "index.html?settings") ? "index.html"
                : url.toString().equals(PAGE + "jsqr.js") ? "jsqr.js"
                : url.toString().equals(PAGE + "flags.js") ? "flags.js" : null;
        try {
            if (name != null) {
                return new WebResourceResponse(name.endsWith(".js") ? "text/javascript" : "text/html", "utf-8",
                        getAssets().open(name));
            }
        } catch (IOException e) {
            Log.w(TAG, "page", e);
        }
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found",
                Collections.<String, String>emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    private void askCamera(PermissionRequest request) {
        boolean video = Arrays.asList(request.getResources()).contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE);
        String origin = request.getOrigin() == null ? "" : request.getOrigin().toString();
        if (!video || (!PAGE.equals(origin) && !PAGE.equals(origin + "/"))) {
            request.deny();
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            request.grant(new String[] {PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            return;
        }
        if (camera != null) camera.deny();
        camera = request;
        requestPermissions(new String[] {Manifest.permission.CAMERA}, ASK_CAMERA);
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (request != ASK_CAMERA || camera == null) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            camera.grant(new String[] {PermissionRequest.RESOURCE_VIDEO_CAPTURE});
        } else {
            camera.deny();
        }
        camera = null;
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request == ASK_PICTURE) {
            if (chosen != null) chosen.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            chosen = null;
            return;
        }
        if (request != ASK_VPN) return;
        // 没有 VPN 授权，手机流量就拦不住，做不到全部走代理，所以不连接。
        if (withTun) {
            withTun = false;
            if (result == RESULT_OK) turnTun(true);
            return;
        }
        if (result == RESULT_OK) launch();
        else toast(Lang.t("没有连接：要允许 VPN，手机的流量才能全部走代理", "Not connected: VPN permission is required to route device traffic"));
    }

    private void send(final String action) {
        ui.post(new Runnable() {
            @Override public void run() {
                ProxyService.send(MainActivity.this, action);
            }
        });
    }

    /** 界面上的热点开关。 */
    private void turnHotspot(boolean on) {
        boolean running = ProxyService.running;
        if (prefs.hotspotMode().equals("manual")) {
            if (on) {
                byHand();
            } else {
                toast(Lang.t("在系统设置里关掉热点", "Turn off the hotspot in system settings"));
                openHotspotSettings();
            }
            return;
        }
        if (!on) {
            if (running && Share.prepared) {
                send(ProxyService.HOTSPOT_OFF);
            } else {
                toast(Lang.t("在系统设置里关掉热点", "Turn off the hotspot in system settings"));
                openHotspotSettings();
            }
            return;
        }
        int state = Share.state(this);
        if (state == Share.READY || state == Share.STOPPED) {
            if (running || ProxyService.starting) send(ProxyService.HOTSPOT_ON);
            else begin(true);
        } else if (state == Share.UNSUPPORTED) {
            toast(Lang.t("安卓版本太低，只能到系统设置里手动打开热点", "Android version too old for auto hotspot. Enable it manually in system settings"));
            openHotspotSettings();
        } else {
            // 没有助手时开热点，设备会直接用手机流量，所以先把它弄好。
            fixHelper();
        }
    }

    /** 改热点名称和密码的系统页面，各家手机入口不一样，依次试。 */
    private void openHotspotSettings() {
        String[] pages = {"com.android.settings.WIFI_TETHER_SETTINGS", "android.settings.TETHER_SETTINGS",
                Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS};
        for (String page : pages) {
            try {
                startActivity(new Intent(page));
                return;
            } catch (RuntimeException e) {
                Log.w(TAG, page, e);
            }
        }
    }

    /** 卡片上的按钮：没设置过就开始设置，设置过就再启动一次。 */
    private void fixHelper() {
        int state = Share.state(this);
        if (state == Share.SETUP) setUp();
        else if (state == Share.STOPPED) Helper.start(this);
    }

    /** 新手机的一次性设置。缺什么就先带用户去哪里，弄好了再点一次。 */
    private void setUp() {
        if (!background()) {
            // 不允许后台运行的话，一切到设置页手机就把 App 暂停，配对会一直卡着。
            guide(Lang.t("选「允许」，不然切到设置页时手机会把 App 暂停",
                    "Tap Allow so the system does not pause Flow while pairing"),
                    new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } else if (!Helper.wifi(this)) {
            guide(Lang.t("连上任意一个 Wi-Fi 就行，不能上网的、别的手机开的热点都可以",
                    "Connect to any Wi-Fi network (even offline or another phone's hotspot)"),
                    new Intent(Settings.ACTION_WIFI_SETTINGS));
        } else if (!notesAllowed()) {
            guide(Lang.t("先允许通知，配对码要在通知里填",
                    "Allow notifications so you can enter the pairing code in the notification"),
                    new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
        } else if (!developer()) {
            guide(Lang.t("连点「软件版本号」7 次，看到「已处于开发者模式」就返回这里",
                    "Tap Build number 7 times until Developer mode is enabled, then return here"),
                    new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS));
        } else {
            SetupService.begin(this);
            Bundle row = new Bundle();
            row.putString(":settings:fragment_args_key", "toggle_adb_wireless");
            guide(Lang.t("打开「无线调试」，再点它的字进去，选「使用配对码配对设备」",
                    "Enable Wireless debugging, tap its text to open it, then choose Pair device with pairing code"),
                    new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                            .putExtra(":settings:show_fragment_args", row));
        }
    }

    private boolean background() {
        return ((PowerManager) getSystemService(POWER_SERVICE)).isIgnoringBatteryOptimizations(getPackageName());
    }

    private boolean notesAllowed() {
        return ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).areNotificationsEnabled();
    }

    private boolean developer() {
        return Settings.Global.getInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0;
    }

    /** 设置要走的几步，做完的打勾；按钮总是带去下一步。返回按钮上的字。 */
    private String steps(JSONArray list) throws JSONException {
        boolean awake = background(), wifi = Helper.wifi(this), notes = notesAllowed(), developer = developer();
        boolean wireless = Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", 0) == 1;
        list.put(new JSONObject().put("t", Lang.t("允许后台运行", "Allow background activity")).put("ok", awake))
                .put(new JSONObject().put("t", Lang.t("连上任意 Wi-Fi", "Connect to any Wi-Fi")).put("ok", wifi))
                .put(new JSONObject().put("t", Lang.t("允许通知", "Allow notifications")).put("ok", notes))
                .put(new JSONObject().put("t", Lang.t("打开开发者选项", "Enable Developer options")).put("ok", developer))
                .put(new JSONObject().put("t", Lang.t("打开「无线调试」", "Enable Wireless debugging")).put("ok", wireless))
                .put(new JSONObject().put("t", Lang.t("点它的字进去，取 6 位配对码，填进通知", "Tap its text, get the 6-digit code, enter it in notification")).put("ok", false));
        return !awake ? Lang.t("允许后台运行", "Allow background")
                : !wifi ? Lang.t("去连 Wi-Fi", "Connect Wi-Fi")
                : !notes ? Lang.t("去允许通知", "Allow notifications")
                : !developer ? Lang.t("去打开开发者选项", "Open Developer options")
                : SetupService.active ? Lang.t("回到「无线调试」", "Open Wireless debugging")
                : Lang.t("去配对", "Start pairing");
    }

    /** 不想设置的人：自己开系统热点，连上来的设备手动填代理。 */
    private void byHand() {
        if (!ProxyService.running && !ProxyService.starting) begin(false);
        Toast.makeText(this, Lang.t("打开热点后返回这里，会显示设备要填的代理地址",
                "Turn on your hotspot and return here to see the proxy address for client devices"), Toast.LENGTH_LONG).show();
        openHotspotSettings();
    }

    /** 提示要盖在系统设置上面，所以用系统的 Toast。 */
    private void guide(String message, Intent page) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        try {
            startActivity(page);
        } catch (RuntimeException e) {
            Log.w(TAG, "guide", e);
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    // ---------- 给网页用的接口，都在 WebView 的后台线程上被调用 ----------

    private final class Bridge {
        @JavascriptInterface public String state() throws JSONException {
            boolean on = ProxyService.running;
            boolean pairing = !on && ProxyService.starting;
            List<Pairing.Pair> pairs = Pairing.pairs;
            int good = 0;
            boolean tested = false;
            for (Pairing.Pair p : pairs) {
                if (p.delay > 0) good++;
                if (p.delay != Pairing.UNTESTED) tested = true;
            }
            String fixed = prefs.node();
            if (on) refreshVia();
            String now = !on ? "" : fixed.isEmpty() ? via : fixed;
            Pairing.Pair current = now.isEmpty() ? null : Pairing.find(now);
            boolean isBroken = on && ProxyService.broken;
            String exposed = on ? ProxyService.exposed : "", problem = ProxyService.problem, notice = ProxyService.notice;
            if (!notice.isEmpty()) {
                ProxyService.notice = "";
                toast(notice);
            }
            long[] speed = traffic(on ? Mobile.getTraffic(false) : null);
            long[] total = traffic(on ? Mobile.getTotalTraffic(false) : null);
            if (on && !isBroken && !ProxyService.exitBusy) {
                if (ProxyService.exitIp.isEmpty()) lookUp(false);
                // 只有界面开着时才会走到这里，后台不会去查。
                else if (prefs.ipAuto() && SystemClock.elapsedRealtime() - ProxyService.exitAt > IP_MILLIS) lookUp(true);
            }
            // 静态 IP 读不出来时也要能显示界面，不能当成没填。
            boolean filled = true;
            try {
                filled = prefs.exit() != null;
            } catch (IllegalStateException e) {
                if (problem.isEmpty()) problem = e.getMessage();
            }
            JSONObject s = new JSONObject()
                    .put("phase", on ? "running" : pairing ? "pairing" : "stopped")
                    .put("problem", problem.isEmpty() ? exposed : problem).put("exposed", !exposed.isEmpty())
                    .put("broken", isBroken)
                    .put("busy", Pairing.busy).put("quiet", Pairing.quiet).put("done", Pairing.done.get())
                    .put("nodes", pairs.size()).put("good", good).put("tested", tested)
                    .put("version", Pairing.version.get())
                    .put("via", now).put("fixed", fixed)
                    .put("delay", current == null ? 0 : current.delay)
                    .put("ip", ProxyService.exitIp).put("ipBusy", ProxyService.exitBusy)
                    .put("geo", ProxyService.exitGeo).put("ipAuto", prefs.ipAuto())
                    .put("secs", on ? (SystemClock.elapsedRealtime() - ProxyService.since) / 1000 : 0)
                    .put("up", speed[0]).put("down", speed[1])
                    .put("upTotal", total[0]).put("downTotal", total[1])
                    .put("chained", filled).put("server", exitLabel())
                    .put("exitType", exitType())
                    .put("phoneOn", ProxyService.phoneOn).put("tun", prefs.tun()).put("port", ChainConfig.PORT)
                    .put("theme", prefs.theme()).put("langSet", prefs.lang())
                    .put("ver", version()).put("newVer", Updater.latest).put("newNotes", Updater.notes)
                    .put("newLater", prefs.updateLater()).put("loading", Updater.progress).put("autoUpdate", prefs.autoUpdate())
                    .put("lang", Lang.zh() ? "zh" : "en");
            JSONObject profile = Profiles.current(MainActivity.this);
            if (profile != null) {
                s.put("profile", profile.optString("name")).put("profileId", profile.optString("id"))
                        .put("used", profile.optLong("used")).put("total", profile.optLong("total"));
            }
            putHotspot(s, on);
            return s.toString();
        }

        @JavascriptInterface public String pairs() throws JSONException {
            JSONArray list = new JSONArray();
            for (Pairing.Pair p : Pairing.pairs) {
                list.put(new JSONObject().put("n", p.name).put("t", p.type).put("d", p.delay));
            }
            return list.toString();
        }

        @JavascriptInterface public String form() throws JSONException {
            return new JSONObject().put("style", prefs.style()).put("exit", exitForm()).put("night", night())
                    .put("lang", Lang.zh() ? "zh" : "en").toString();
        }

        @JavascriptInterface public void toggle() {
            if (ProxyService.running || ProxyService.starting) {
                if (Share.routed) {
                    toast(Share.linked
                            ? Lang.t("热点会一起关掉，免得设备改走手机流量", "Hotspot will also turn off to prevent traffic leaks")
                            : Lang.t("热点助手停了，热点要到系统设置里自己关", "Hotspot helper stopped. Turn off the hotspot in system settings"));
                }
                Pairing.cancelled = true;
                Pairing.hurry();
                send(ProxyService.STOP);
                return;
            }
            ui.post(new Runnable() {
                @Override public void run() {
                    begin(false);
                }
            });
        }

        /** 按钮的震动手感：0 是卡住时轻轻一下，1 是挣脱时重重一下。跟随系统的触感设置。 */
        @JavascriptInterface public void buzz(final int strength) {
            ui.post(new Runnable() {
                @Override public void run() {
                    web.performHapticFeedback(strength == 0 ? HapticFeedbackConstants.CLOCK_TICK
                            : HapticFeedbackConstants.LONG_PRESS);
                }
            });
        }

        @JavascriptInterface public void pick(String name) {
            Pairing.Pair pair = Pairing.find(name);
            if (pair != null && pair.delay == Pairing.FAILED) {
                toast(Lang.t("这个组合不通，不能用", "This route is unreachable"));
                return;
            }
            prefs.put("node", pair == null ? "" : name);
            if (ProxyService.running) send(ProxyService.SELECT);
        }

        @JavascriptInterface public void testOne(String name) {
            if (Pairing.busy || Pairing.find(name) == null) return;
            ProxyService.only = name;
            send(ProxyService.TEST_ONE);
        }

        @JavascriptInterface public void style(String json) {
            prefs.put("style", json);
        }

        @JavascriptInterface public void test() {
            if (!Pairing.busy) send(ProxyService.TEST);
        }

        @JavascriptInterface public void checkIp() {
            lookUp(false);
        }

        @JavascriptInterface public void ipAuto(boolean on) {
            prefs.put("ipAuto", on);
        }

        private void lookUp(final boolean quiet) {
            if (ProxyService.exitBusy || !ProxyService.running || io.isShutdown()) return;
            ProxyService.exitBusy = true;
            io.execute(new Runnable() {
                @Override public void run() {
                    ProxyService.findExit(quiet);
                }
            });
        }

        // ---------- 静态 IP ----------

        /** 常见的几种直接填。密码留空表示沿用原来的。 */
        @JavascriptInterface public void saveExit(String json) throws JSONException {
            JSONObject form = new JSONObject(json), before = shownExit();
            String user = form.optString("user").trim(), pass = form.optString("pass");
            if (pass.isEmpty() && before != null) pass = before.optString("password");
            JSONObject exit = new JSONObject().put("type", form.getString("type"))
                    .put("server", form.getString("server").trim()).put("port", form.getInt("port"));
            if (!user.isEmpty()) exit.put("username", user).put("password", pass);
            if (form.optBoolean("tls")) exit.put("tls", true).put("skip-cert-verify", form.optBoolean("skip"));
            exitChanged(exit);
        }

        /** 其他类型用节点链接。 */
        @JavascriptInterface public void saveExitLink(final String link) {
            background(new Task() {
                @Override public void run() throws Exception {
                    JSONObject exit = Nodes.one(getApplicationContext(), link);
                    exit.remove("name");
                    exit.remove("dialer-proxy");
                    exitChanged(exit);
                }
            });
        }

        @JavascriptInterface public void clearExit() {
            exitChanged(null);
        }

        private void exitChanged(JSONObject exit) {
            prefs.put("exit", exit == null ? "" : exit.toString());
            if (Pairing.pairs.isEmpty()) {
                toast(exit == null
                        ? Lang.t("已清空，之后直接走代理", "Cleared. Traffic will exit directly via proxy nodes")
                        : Lang.t("已保存，再添加一份代理配置就能用了", "Saved. Add a proxy profile to get started"));
                return;
            }
            toast(exit == null
                    ? Lang.t("已清空，现在直接走代理，正在测延时", "Cleared. Testing proxy node latency…")
                    : Lang.t("已保存，正在测延时", "Saved. Testing latency…"));
            refreshPairs();
        }

        /** 手动填的单个节点，json 是核心的节点格式。 */
        @JavascriptInterface public void addNode(final String json) {
            background(new Task() {
                @Override public void run() throws Exception {
                    JSONObject node = Nodes.one(getApplicationContext(), json);
                    prefs.put("profile", Profiles.addNode(getApplicationContext(), node));
                    toast(Lang.t("已加到「手动添加」，正在测延时", "Added to Manual profile. Testing latency…"));
                    switched();
                }
            });
        }

        /** 只能删手动添加的；订阅里的节点下次更新又会回来。 */
        @JavascriptInterface public void removeNode(final String name) {
            if (Pairing.pairs.size() <= 1 && (ProxyService.running || ProxyService.starting)) {
                toast(Lang.t("正在用这个节点，先停止再删除", "This node is in use. Stop first before deleting"));
                return;
            }
            background(new Task() {
                @Override public void run() throws Exception {
                    Profiles.removeNode(getApplicationContext(), name);
                    toast(Lang.t("已删除", "Deleted"));
                    switched();
                }
            });
        }

        /** 剪贴板里的文字。只在用户点「粘贴」时读。 */
        @JavascriptInterface public String paste() {
            java.util.concurrent.FutureTask<String> task = new java.util.concurrent.FutureTask<String>(
                    new java.util.concurrent.Callable<String>() {
                        @Override public String call() {
                            ClipData clip = ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).getPrimaryClip();
                            if (clip == null || clip.getItemCount() == 0) return "";
                            CharSequence text = clip.getItemAt(0).coerceToText(MainActivity.this);
                            return text == null ? "" : text.toString();
                        }
                    });
            ui.post(task);
            try {
                return task.get(2, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception e) {
                Log.w(TAG, "paste", e);
                return "";
            }
        }
        // ---------- 配置列表 ----------

        @JavascriptInterface public String profiles() throws JSONException {
            JSONArray all = Profiles.list(MainActivity.this);
            JSONObject current = Profiles.current(MainActivity.this);
            String id = current == null ? "" : current.optString("id");
            for (int i = 0; i < all.length(); i++) {
                JSONObject p = all.getJSONObject(i);
                p.put("on", p.optString("id").equals(id)).put("busy", Profiles.updating.contains(p.optString("id")));
            }
            return all.toString();
        }

        @JavascriptInterface public void addProfile(final String source, final String name) {
            toast(Lang.t("正在添加…", "Adding…"));
            background(new Task() {
                @Override public void run() throws Exception {
                    String id = Profiles.add(getApplicationContext(), source, name);
                    prefs.put("profile", id);
                    toast(Lang.t("已添加，正在测延时", "Added. Testing latency…"));
                    switched();
                }
            });
        }

        /** 空串表示全部更新。 */
        @JavascriptInterface public void syncProfile(final String id) {
            background(new Task() {
                @Override public void run() throws Exception {
                    JSONArray all = Profiles.list(MainActivity.this);
                    String using = Profiles.current(MainActivity.this) == null ? ""
                            : Profiles.current(MainActivity.this).optString("id");
                    int done = 0;
                    boolean mine = false;
                    StringBuilder failed = new StringBuilder();
                    for (int i = 0; i < all.length(); i++) {
                        JSONObject p = all.getJSONObject(i);
                        String one = p.optString("id");
                        if (p.optString("url").isEmpty() || !id.isEmpty() && !id.equals(one)) continue;
                        try {
                            Profiles.sync(getApplicationContext(), one);
                            done++;
                            if (one.equals(using)) mine = true;
                        } catch (Exception e) {
                            Log.w(TAG, "sync", e);
                            failed.append(failed.length() > 0 ? "\n" : "").append(p.optString("name"))
                                    .append(Lang.t("：", ": ")).append(e.getMessage());
                        }
                    }
                    if (failed.length() > 0) toast(failed.toString());
                    else toast(done == 0 ? Lang.t("本地配置不用更新", "Local profiles do not need updating") : Lang.t("已更新", "Updated"));
                    if (mine) switched();
                }
            });
        }

        @JavascriptInterface public void useProfile(final String id) {
            JSONObject current = Profiles.current(MainActivity.this);
            if (current != null && current.optString("id").equals(id)) return;
            prefs.put("profile", id);
            background(new Task() {
                @Override public void run() throws Exception {
                    switched();
                }
            });
        }

        @JavascriptInterface public void editProfile(String id, String name, String url) throws JSONException {
            JSONObject before = Profiles.find(MainActivity.this, id);
            if (before == null) return;
            boolean moved = Profiles.link(url.trim()) && !url.trim().equals(before.optString("url"));
            Profiles.rename(MainActivity.this, id, name, url);
            if (moved) syncProfile(id);
            else toast(Lang.t("已保存", "Saved"));
        }

        @JavascriptInterface public void deleteProfile(final String id) throws JSONException {
            JSONObject current = Profiles.current(MainActivity.this);
            boolean using = current != null && current.optString("id").equals(id);
            if (using && (ProxyService.running || ProxyService.starting)) {
                toast(Lang.t("正在用这份配置。先停止，或者换到另一份，再删除", "Profile is in use. Stop or switch to another profile before deleting"));
                return;
            }
            Profiles.remove(MainActivity.this, id);
            toast(Lang.t("已删除", "Deleted"));
            if (!using) return;
            background(new Task() {
                @Override public void run() throws Exception {
                    switched();
                }
            });
        }

        @JavascriptInterface public void copyLink(String id) {
            JSONObject p = Profiles.find(MainActivity.this, id);
            if (p != null) clip(p.optString("url"), Lang.t("已复制链接", "Link copied"));
        }

        @JavascriptInterface public void fix() {
            ui.post(new Runnable() {
                @Override public void run() {
                    fixHelper();
                }
            });
        }

        @JavascriptInterface public void hotspot(final boolean on) {
            ui.post(new Runnable() {
                @Override public void run() {
                    turnHotspot(on);
                }
            });
        }

        // ---------- 设置 ----------

        @JavascriptInterface public void theme(String value) {
            prefs.put("theme", value);
            ui.post(new Runnable() {
                @Override public void run() {
                    tellSystem();
                    look();
                }
            });
        }

        /** 网页上的字大多是写死的，换语言就整页重新打开，仍停在设置页。 */
        @JavascriptInterface public void lang(String value) {
            prefs.put("lang", value);
            Lang.choice = value;
            ui.post(new Runnable() {
                @Override public void run() {
                    web.loadUrl(PAGE + "index.html?settings");
                    if (ProxyService.running) ProxyService.send(MainActivity.this, ProxyService.NOTE);
                }
            });
        }

        @JavascriptInterface public void tun(final boolean on) {
            ui.post(new Runnable() {
                @Override public void run() {
                    turnTun(on);
                }
            });
        }

        // ---------- 更新 ----------

        @JavascriptInterface public void checkUpdate() {
            toast(Lang.t("正在查新版本…", "Checking for updates…"));
            background(new Task() {
                @Override public void run() throws Exception {
                    prefs.put("updateLater", "");
                    if (!Updater.check(getApplicationContext())) toast(Lang.t("已经是最新版本", "Already up to date"));
                }
            });
        }

        @JavascriptInterface public void update() {
            background(new Task() {
                @Override public void run() throws Exception {
                    Updater.install(getApplicationContext());
                }
            });
        }

        @JavascriptInterface public void laterUpdate(String version) {
            prefs.put("updateLater", version);
        }

        @JavascriptInterface public void autoUpdate(boolean on) {
            prefs.put("autoUpdate", on);
        }

        /** 安装包里带的第三方组件和它们的许可。 */
        @JavascriptInterface public String licenses() {
            try {
                java.io.InputStream in = getAssets().open("THIRD_PARTY.txt");
                try {
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                    return out.toString("UTF-8");
                } finally {
                    in.close();
                }
            } catch (IOException e) {
                Log.w(TAG, "licenses", e);
                return "";
            }
        }

        /** auto、manual，或者空串：先不用热点。 */
        @JavascriptInterface public void hotspotMode(String mode) {
            if (ProxyService.running && Hotspot.wifi(ProxyService.hotspots)) {
                toast(Lang.t("先关掉热点，再换方式", "Turn off the hotspot before switching mode"));
                return;
            }
            prefs.put("hotspotMode", mode);
            if (ProxyService.running) send(ProxyService.RELOAD);
        }

        @JavascriptInterface public void hotspotSettings() {
            ui.post(new Runnable() {
                @Override public void run() {
                    openHotspotSettings();
                }
            });
        }

        @JavascriptInterface public void copy() {
            final List<Hotspot> list = ProxyService.hotspots;
            if (list.isEmpty()) return;
            final String host = ProxyService.nameOn ? LocalName.NAME : list.get(0).host();
            final String value = host + ":" + ChainConfig.PORT;
            clip(value, Lang.t("已复制 ", "Copied ") + value);
        }
    }

    /** 静态 IP 或节点变了，旧的配对结果作废：运行中先换配置，再重新配对。 */
    private void refreshPairs() {
        Pairing.forget();
        if (ProxyService.running) send(ProxyService.RELOAD);
        send(ProxyService.TEST);
    }

    private interface Task {
        void run() throws Exception;
    }

    private void background(final Task task) {
        if (io.isShutdown()) return;
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    task.run();
                } catch (Throwable e) {
                    Log.w(TAG, "profile", e);
                    toast(e.getMessage() == null ? e.toString() : e.getMessage());
                }
            }
        });
    }

    /** 换了配置，或者正在用的那份更新了：换上它的节点，再重新测延时。 */
    private void switched() throws Exception {
        Core.init(this);
        JSONArray nodes = Nodes.load(this);
        boolean kept = prefs.node().isEmpty();
        for (int i = 0; i < nodes.length() && !kept; i++) kept = nodes.getJSONObject(i).optString("name").equals(prefs.node());
        if (!kept) prefs.put("node", "");
        if (!ProxyService.running) Pairing.load(nodes);
        if (nodes.length() > 0) refreshPairs();
    }

    private void clip(final String value, final String said) {
        ui.post(new Runnable() {
            @Override public void run() {
                ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("proxy", value));
                toast(said);
            }
        });
    }

    private void refreshVia() {
        long now = SystemClock.elapsedRealtime();
        if (now - viaAt < 1500 || io.isShutdown()) return;
        viaAt = now;
        io.execute(new Runnable() {
            @Override public void run() {
                String fastest = ProxyService.fastest();
                via = fastest == null ? "" : fastest;
            }
        });
    }

    /** hotline 是一直显示的一行；hot 是要紧的提醒；more 是收起来的说明，点开才看得到。 */
    private void putHotspot(JSONObject s, boolean on) throws JSONException {
        // 没连接时服务不看热点，自己看一眼：开着的热点此时没有任何保护。
        List<Hotspot> hot = on || ProxyService.starting ? ProxyService.hotspots
                : Hotspot.find((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE));
        String mode = prefs.hotspotMode(), line, tool = "", more = "", warn = "";
        JSONArray steps = new JSONArray();
        boolean open = !hot.isEmpty(), ready = on && Share.prepared, manual = false;
        int wish = Share.wish, state = ready ? Share.READY : Share.state(this);
        if (!on && !open) Share.problem = "";
        // 打开热点的过程只用这几句，都短，不会突然变成两行。
        String waiting = Lang.t("等待热点启动", "Starting hotspot"), checking = Lang.t("检查 IP", "Checking IP"),
                idle = Lang.t("点开关打开", "Tap to turn on"), loose = Lang.t("热点开着，没走代理", "On, not proxied");
        if (wish == Share.CLOSING) {
            line = Lang.t("正在关闭", "Turning off");
        } else if (mode.isEmpty()) {
            line = open ? loose : Lang.t("让别的设备也走代理", "Share with other devices");
        } else if (mode.equals("manual")) {
            manual = on && open;
            line = manual ? Lang.t("设备填代理后生效", "Set proxy on devices")
                    : on ? Lang.t("再打开系统热点", "Turn on system hotspot")
                    : open ? loose
                    : Lang.t("手动填代理", "Manual HTTP proxy");
            if (manual) {
                warn = Lang.t("没填代理的设备会直接用手机的网络", "Devices without proxy settings will use the phone's direct network");
                more = byHandHelp(hot);
            }
        } else if (wish == Share.OPENING && (state == Share.READY || state == Share.STOPPED)) {
            line = open ? checking : waiting;
        } else if (ready) {
            // 热点流量确认进了代理，而且查到了出口 IP，才算通过。
            line = !open ? idle : !Share.routed || ProxyService.exitIp.isEmpty() ? checking
                    : ProxyService.exitFailed ? Lang.t("已走代理，IP 没查到", "Routed, IP unknown")
                    : Lang.t("通过 · ", "Connected · ") + ProxyService.exitIp;
            if (!Share.linked) warn = Lang.t("热点助手停了，要关热点得到系统设置里关", "Hotspot helper stopped. Turn off hotspot in system settings");
        } else {
            switch (state) {
                case Share.UNSUPPORTED:
                    line = Lang.t("只能用手动方式", "Manual mode only");
                    more = Lang.t("自动方式要安卓 13 以上。点右边的设置图标，换成手动。",
                            "Auto mode requires Android 13+. Tap the settings icon on the right to switch to Manual.");
                    break;
                case Share.SETUP:
                    line = SetupService.active ? Lang.t("正在设置，看通知", "See notification") : Lang.t("先设置一次", "One-time setup");
                    tool = steps(steps);
                    more = Lang.t("为什么要这样：安卓不让普通应用管热点，只能借「无线调试」启动一个热点助手，而无线调试要连着 Wi-Fi 才能打开。"
                            + "手机自己走代理不需要这些。\n设置好以后「USB 调试」会保持打开，热点助手靠它运行。\n嫌麻烦可以点右边的设置图标，换成手动。",
                            "Why this is needed: Android does not allow regular apps to route hotspot traffic, so Flow starts a local helper via Wireless debugging (which requires Wi-Fi to enable). "
                            + "Phone-only proxy does not need this.\nUSB debugging stays on so the helper keeps running.\nYou can switch to Manual mode via the settings icon.");
                    break;
                default:
                    // 助手在后台自己启动，用户没点开关就不用说。
                    line = open ? on && Helper.starting ? checking : loose : idle;
                    if (!Helper.starting && !Helper.problem.isEmpty() && Share.problem.isEmpty()) {
                        warn = Helper.problem;
                        tool = Lang.t("再启动一次", "Try again");
                    }
            }
        }
        // 还在打开的过程里，不弹别的字；真没打开时 wish 会先清掉。
        if (wish == Share.OPENING) warn = "";
        else if (!Share.problem.isEmpty()) warn = Share.problem;
        else if (on && open && !ready && mode.equals("auto") && wish == Share.NONE) {
            warn = Lang.t("连着热点的设备现在没走代理，点一下开关", "Hotspot devices are not routed via proxy yet. Tap the switch");
        }
        s.put("hotline", line).put("hot", warn).put("more", more).put("tool", tool).put("steps", steps)
                .put("manual", manual).put("mode", mode)
                .put("addr", manual ? (ProxyService.nameOn ? LocalName.NAME : hot.get(0).host()) + ":" + ChainConfig.PORT : "")
                .put("wish", wish).put("hotOn", on && Hotspot.wifi(hot));
    }

    private static String byHandHelp(List<Hotspot> hot) {
        if (!Lang.zh()) {
            StringBuilder s = new StringBuilder("On each device: open Wi-Fi settings for this hotspot and set Proxy to Manual\nHost: ");
            if (ProxyService.nameOn) s.append(LocalName.NAME).append(" (or ");
            for (int i = 0; i < hot.size(); i++) s.append(i == 0 ? "" : " / ").append(hot.get(i).host());
            if (ProxyService.nameOn) s.append(")");
            return s.append("\nPort: ").append(ChainConfig.PORT).append("\nComputers can use the same settings under system network proxy.").toString();
        }
        StringBuilder s = new StringBuilder("在每台设备上：打开 Wi-Fi 设置，点这个热点，把「代理」改成「手动」\n主机名：");
        if (ProxyService.nameOn) s.append(LocalName.NAME).append("，不行就填 ");
        for (int i = 0; i < hot.size(); i++) s.append(i == 0 ? "" : " 或 ").append(hot.get(i).host());
        return s.append("\n端口：").append(ChainConfig.PORT).append("\n电脑也可以在系统的网络代理里填同样的内容。").toString();
    }

    /** 界面上显示用，读不出来就先空着。 */
    private JSONObject shownExit() {
        try {
            return prefs.exit();
        } catch (IllegalStateException e) {
            return null;
        }
    }

    private String exitLabel() {
        JSONObject exit = shownExit();
        return exit == null ? "" : exit.optString("server") + ":" + exit.optInt("port");
    }

    private String exitType() {
        JSONObject exit = shownExit();
        if (exit == null) return "";
        String type = exit.optString("type");
        if (exit.optBoolean("tls")) {
            if ("http".equals(type)) return "https";
            if ("socks5".equals(type)) return "socks5s";
        }
        return type;
    }

    /** 给填写界面用的，不带密码。 */
    private JSONObject exitForm() throws JSONException {
        JSONObject exit = shownExit();
        if (exit == null) return new JSONObject().put("type", "");
        return new JSONObject().put("type", exit.optString("type")).put("tls", exit.optBoolean("tls"))
                .put("skip", exit.optBoolean("skip-cert-verify")).put("server", exit.optString("server"))
                .put("port", String.valueOf(exit.optInt("port"))).put("user", exit.optString("username"))
                .put("hasPass", !exit.optString("password").isEmpty());
    }

    private static long[] traffic(String json) {
        try {
            if (json != null) {
                JSONObject t = new JSONObject(json);
                return new long[] {t.optLong("up"), t.optLong("down")};
            }
        } catch (JSONException e) {
            Log.w(TAG, "traffic", e);
        }
        return new long[2];
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }
}
