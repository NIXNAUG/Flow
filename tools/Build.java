import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import java.util.zip.*;

/**
 * 打包工具，Windows / Mac / Linux 通用。在项目目录里运行：
 *
 *   java tools/Build.java                     正式包 → build/Flow.apk，不带自己的静态 IP
 *   java tools/Build.java --debug --install   调试包，装到手机并打开
 *   java tools/Build.java --private           自用包，带着 private.properties 里的静态 IP，不要发给别人
 *
 * 需要 JDK 17 以上、Android SDK（build-tools 和 platforms;android-34 或更高），以及原版 base.apk。
 * 可选参数：--base <base.apk> --sdk <SDK 目录> --platform <android.jar> --key <密钥库> --out <输出.apk> --aidl
 */
public class Build {
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    static final Path B = Paths.get("build");
    /** FlClash 0.9.5 官方 arm64 安装包。核心从里面取，对不上就不打包。 */
    static final String BASE_SHA256 = "a5b6d3a59f307c1689b96b757086c59ecd8f3addd99cbc707999db7fba08bd06";
    static Path sdk, tools;

    public static void main(String[] args) throws Exception {
        Map<String, String> opt = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            boolean flag = i + 1 >= args.length || args[i + 1].startsWith("--");
            opt.put(args[i], flag ? "" : args[++i]);
        }
        if (!Files.exists(Paths.get("AndroidManifest.xml"))) fail("请在项目目录里运行：java tools/Build.java");
        boolean debug = opt.containsKey("--debug"), mine = opt.containsKey("--private");
        if (mine && opt.containsKey("--public")) fail("--private 和 --public 只能选一个");
        sdk = findSdk(opt.get("--sdk"));
        tools = newest(sdk.resolve("build-tools"), "sdkmanager \"build-tools;34.0.0\"");
        Path platform = opt.containsKey("--platform") ? Paths.get(opt.get("--platform")) : platform();
        Path base = first("原版 base.apk，用 --base 指定位置", opt.get("--base"), "base.apk", "../base.apk");
        Path key = first("签名密钥，用 --key 指定位置", opt.get("--key"), "flow.jks", "../flow.jks");
        Path out = Paths.get(opt.getOrDefault("--out", "build/Flow.apk")).toAbsolutePath();
        System.out.println("SDK " + tools + "\n平台 " + platform);
        String sha = sha256(base);
        if (!sha.equals(BASE_SHA256)) fail(base + " 不是 FlClash 0.9.5 官方的 arm64 安装包\n  应该是 " + BASE_SHA256 + "\n  实际是 " + sha);

        delete(B);
        for (String d : new String[] {"gen", "stub", "cls", "dex"}) Files.createDirectories(B.resolve(d));

        checkValues();
        // 资源和清单
        run(tool("aapt2"), "compile", "--dir", "res", "-o", "build/res.zip");
        List<String> link = list(tool("aapt2"), "link", "-I", platform.toString(), "--manifest", "AndroidManifest.xml",
                "--java", "build/gen", "-o", "build/res.apk", "build/res.zip");
        if (debug) link.add("--debug-mode");
        run(link);
        if (opt.containsKey("--aidl")) aidl();
        defaults(mine);

        // Java
        javac(platform, null, B.resolve("stub"), sources("stubs"));
        List<Path> java = sources("src");
        java.addAll(sources("gen"));
        java.addAll(sources("build/gen"));
        javac(platform, B.resolve("stub"), B.resolve("cls"), java);
        dex(platform);

        // 打包：核心 libclash.so 从原版里取，它的 Java 接口已放在 libs/core-iface.dex
        Path raw = B.resolve("raw.apk");
        try (ZipFile res = new ZipFile("build/res.apk"); ZipFile old = new ZipFile(base.toFile());
             ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(raw))) {
            for (ZipEntry e : Collections.list(res.entries())) {
                put(zip, e.getName(), res.getInputStream(e).readAllBytes(), e.getMethod() == ZipEntry.STORED);
            }
            put(zip, "classes.dex", Files.readAllBytes(B.resolve("dex/classes.dex")), false);
            put(zip, "classes2.dex", Files.readAllBytes(Paths.get("libs/core-iface.dex")), false);
            ZipEntry core = old.getEntry("lib/arm64-v8a/libclash.so");
            if (core == null) fail(base + " 里没有 lib/arm64-v8a/libclash.so");
            put(zip, core.getName(), old.getInputStream(core).readAllBytes(), false);
            put(zip, "assets/index.html", Files.readAllBytes(Paths.get("assets/index.html")), false);
            put(zip, "assets/jsqr.js", Files.readAllBytes(Paths.get("assets/jsqr.js")), false);
            put(zip, "assets/flags.js", Files.readAllBytes(Paths.get("assets/flags.js")), false);
            put(zip, "assets/THIRD_PARTY.txt", Files.readAllBytes(Paths.get("assets/THIRD_PARTY.txt")), false);
        }
        run(tool("zipalign"), "-f", "-p", "4", raw.toString(), "build/aligned.apk");
        String pass = System.getenv("KEY_PASS") != null ? System.getenv("KEY_PASS") : own().getProperty("keypass", "");
        if (pass.isEmpty()) fail("没有签名密钥的密码：设置环境变量 KEY_PASS，或写进 private.properties 的 keypass");
        List<String> sign = jar("apksigner.jar", null);
        sign.addAll(list("sign", "--ks", key.toString(), "--ks-pass", "pass:" + pass, "--out", out.toString(), "build/aligned.apk"));
        run(sign);
        System.out.println("完成 " + out + "  " + Files.size(out) / 1048576 + " MB" + (debug ? "（调试包）" : ""));

        if (opt.containsKey("--install")) {
            String adb = adb();
            run(adb, "install", "-r", out.toString());
            run(adb, "shell", "am", "start", "-n", "io.github.nixnaug.flow/.MainActivity");
        }
        if (mine) {
            System.out.println("\n========================================================\n"
                    + "  这是自用包，里面有你的静态 IP 账号和密码，不要发给别人\n"
                    + "========================================================");
        }
    }

    static String sha256(Path file) throws Exception {
        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[1 << 20];
            for (int n; (n = in.read(buf)) > 0; ) sha.update(buf, 0, n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : sha.digest()) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    /** 只在 values-night 等目录里定义、values 里没有的资源，换个模式一打开就闪退（26.2 之前出过）。 */
    static void checkValues() throws IOException {
        Set<String> common = names(Paths.get("res/values"));
        try (Stream<Path> dirs = Files.list(Paths.get("res"))) {
            for (Path dir : dirs.filter(d -> d.getFileName().toString().startsWith("values-")).collect(Collectors.toList())) {
                Set<String> only = names(dir);
                only.removeAll(common);
                if (!only.isEmpty()) fail(dir + " 里的 " + only + " 在 res/values 里没有默认值");
            }
        }
    }

    static Set<String> names(Path dir) throws IOException {
        Set<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".xml")).collect(Collectors.toList())) {
                var m = java.util.regex.Pattern.compile("<(color|string|style|dimen|bool|integer) name=\"([^\"]+)\"")
                        .matcher(new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
                while (m.find()) found.add(m.group(1) + "/" + m.group(2));
            }
        }
        return found;
    }

    /** 只在自己电脑上的内容，不进仓库。 */
    static Properties own() throws IOException {
        Properties own = new Properties();
        Path here = Paths.get("").toAbsolutePath();
        for (Path at : new Path[] {here.resolve("private.properties"), here.resolveSibling("private.properties")}) {
            if (!own.isEmpty() || !Files.isRegularFile(at)) continue;
            try (Reader in = Files.newBufferedReader(at, StandardCharsets.UTF_8)) {
                own.load(in);
            }
        }
        return own;
    }

    /**
     * 自用包（--private）可以预先写好静态 IP：在项目目录或上一级放 private.properties（server、port、user、pass）。
     * 默认是空的。
     */
    static void defaults(boolean mine) throws IOException {
        Properties own = mine ? own() : new Properties();
        if (mine && own.getProperty("server", "").isEmpty()) fail("private.properties 里没有静态 IP（server），打不了自用包");
        StringBuilder java = new StringBuilder("package io.github.nixnaug.flow;\n\nfinal class Defaults {\n");
        for (String key : new String[] {"server", "user", "pass"}) {
            java.append("    static final String ").append(key.toUpperCase()).append(" = \"")
                    .append(own.getProperty(key, "").replace("\\", "\\\\").replace("\"", "\\\"")).append("\";\n");
        }
        java.append("    static final int PORT = ").append(Integer.parseInt(own.getProperty("port", "0").trim())).append(";\n}\n");
        Path to = Paths.get("build/gen/io/github/nixnaug/flow/Defaults.java");
        Files.createDirectories(to.getParent());
        Files.write(to, java.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println(mine ? "自用包：带着 private.properties 里的静态 IP" : "公开包：不带静态 IP");
    }

    /** 改了 .aidl 才需要重新生成，结果放在 gen/ 里。 */
    static void aidl() throws Exception {
        String preprocessed = "-pframework.aidl";
        run(tool("aidl"), preprocessed, "-Iaidl", "-ogen", Paths.get("aidl/io/github/nixnaug/flow/IHotspotShell.aidl").toString());
    }

    static void javac(Path platform, Path cp, Path to, List<Path> files) throws Exception {
        // -parameters：JDK 21 以后不写参数名的话，build-tools 34 的 d8 会报空指针。
        List<String> a = list("-nowarn", "-parameters", "-source", "8", "-target", "8", "-encoding", "UTF-8",
                "-Xlint:-options", "-bootclasspath", platform.toString(), "-d", to.toString());
        if (cp != null) a.addAll(list("-cp", cp.toString()));
        for (Path p : files) a.add(p.toString());
        var compiler = java.util.spi.ToolProvider.findFirst("javac").orElse(null);
        if (compiler == null) fail("需要完整的 JDK（现在用的是 JRE）");
        if (compiler.run(System.out, System.err, a.toArray(new String[0])) != 0) fail("编译失败");
    }

    static void dex(Path platform) throws Exception {
        Path classes = B.resolve("classes.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(classes)); Stream<Path> all = Files.walk(B.resolve("cls"))) {
            for (Path p : all.filter(Files::isRegularFile).sorted().collect(Collectors.toList())) {
                put(zip, B.resolve("cls").relativize(p).toString().replace('\\', '/'), Files.readAllBytes(p), false);
            }
        }
        if (Files.exists(tools.resolve("lib/d8.jar"))) {
            List<String> d8 = jar("d8.jar", "com.android.tools.r8.D8");
            d8.addAll(list("--release", "--min-api", "26", "--lib", platform.toString(), "--classpath", "build/stub",
                    "--output", "build/dex", classes.toString()));
            run(d8);
        } else {
            run(tool("dx"), "--dex", "--min-sdk-version=26", "--output=build/dex/classes.dex", classes.toString());
        }
    }

    // ---------- 找东西 ----------

    static Path findSdk(String given) {
        String home = System.getProperty("user.home"), local = System.getenv("LOCALAPPDATA");
        String[] places = {given, System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT"),
                local == null ? null : local + "\\Android\\Sdk", home + "/Library/Android/sdk", home + "/Android/Sdk",
                "/usr/lib/android-sdk"};
        for (String p : places) if (p != null && Files.isDirectory(Paths.get(p, "build-tools"))) return Paths.get(p);
        fail("找不到 Android SDK。装好后设置 ANDROID_HOME，或用 --sdk 指定目录");
        return null;
    }

    static Path newest(Path dir, String hint) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isDirectory).max(Comparator.comparing(Build::order))
                    .orElseThrow(() -> new IOException(dir + " 是空的，先运行 " + hint));
        }
    }

    /** 34.0.0 比 9.0.0 新，不能按文字比。 */
    static long order(Path p) {
        long n = 0;
        String[] v = p.getFileName().toString().split("[^0-9]+");
        for (int i = 0; i < 3; i++) n = n * 1000 + (i < v.length && !v[i].isEmpty() ? Long.parseLong(v[i]) : 0);
        return n;
    }

    static Path platform() throws IOException {
        // 34 以上都行，取装了的里面最低的，少踩新版本的坑。
        try (Stream<Path> s = Files.list(sdk.resolve("platforms"))) {
            return s.filter(d -> d.getFileName().toString().startsWith("android-") && Files.exists(d.resolve("android.jar"))
                            && order(Paths.get(d.getFileName().toString().substring(8))) >= 34000000L)
                    .min(Comparator.comparing(d -> order(Paths.get(d.getFileName().toString().substring(8)))))
                    .orElseThrow(() -> new IOException("缺少 platforms/android-34 或更高，先运行 sdkmanager \"platforms;android-34\""))
                    .resolve("android.jar");
        }
    }

    static Path first(String what, String... places) {
        for (String p : places) if (p != null && Files.isRegularFile(Paths.get(p))) return Paths.get(p);
        fail("找不到" + what);
        return null;
    }

    static String tool(String name) {
        for (String ext : WINDOWS ? new String[] {".exe", ".bat"} : new String[] {""}) {
            Path p = tools.resolve(name + ext);
            if (Files.exists(p)) return p.toString();
        }
        return name;
    }

    static List<String> jar(String file, String main) {
        Path p = tools.resolve("lib/" + file);
        if (!Files.exists(p)) p = tools.resolve(file);
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        return main == null ? list(java, "-jar", p.toString()) : list(java, "-cp", p.toString(), main);
    }

    static String adb() {
        Path p = sdk.resolve("platform-tools/adb" + (WINDOWS ? ".exe" : ""));
        return Files.exists(p) ? p.toString() : "adb";
    }

    // ---------- 小工具 ----------

    static List<Path> sources(String dir) throws IOException {
        try (Stream<Path> s = Files.walk(Paths.get(dir))) {
            return s.filter(p -> p.toString().endsWith(".java")).sorted().collect(Collectors.toList());
        }
    }

    static void put(ZipOutputStream zip, String name, byte[] data, boolean stored) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(315532800000L + 86400000L);
        if (stored) {
            CRC32 crc = new CRC32();
            crc.update(data);
            e.setMethod(ZipEntry.STORED);
            e.setSize(data.length);
            e.setCompressedSize(data.length);
            e.setCrc(crc.getValue());
        }
        zip.putNextEntry(e);
        zip.write(data);
        zip.closeEntry();
    }

    static List<String> list(String... s) {
        return new ArrayList<>(Arrays.asList(s));
    }

    static void run(String... command) throws Exception {
        run(list(command));
    }

    static void run(List<String> command) throws Exception {
        int code = new ProcessBuilder(command).inheritIO().start().waitFor();
        if (code != 0) fail("失败（" + code + "）：" + Paths.get(command.get(0)).getFileName() + " " + (command.size() > 1 ? command.get(1) : ""));
    }

    static void delete(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) Files.delete(p);
        }
    }

    static void fail(String why) {
        System.err.println("✗ " + why);
        System.exit(1);
    }
}
