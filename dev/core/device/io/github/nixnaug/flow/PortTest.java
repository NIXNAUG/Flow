package io.github.nixnaug.flow;

import android.os.Looper;
import io.github.nixnaug.flow.adb.AdbShell;
import java.io.File;
import java.io.PrintStream;
import java.util.List;

/** 在手机上开着「无线调试」时运行：听广播、扫端口，两种办法找到的应该是同一个端口。 */
public final class PortTest {
    public static void main(final String[] args) throws Exception {
        final PrintStream out = new PrintStream(new File(args[0]), "UTF-8");
        Looper.prepareMainLooper();
        final HotspotShell shell = new HotspotShell();
        new Thread() {
            @Override public void run() {
                try {
                    long t = System.nanoTime();
                    List<Integer> open = Finder.scan();
                    out.println("scan: " + open.size() + " open ports, " + (System.nanoTime() - t) / 1000000 + " ms");
                    for (int port : open) if (AdbShell.answers(port)) out.println("wireless debugging by scan: " + port);
                    t = System.nanoTime();
                    out.println("wireless debugging by broadcast: " + Finder.once(shell.context(), Finder.CONNECT, 8000)
                            + ", " + (System.nanoTime() - t) / 1000000 + " ms");
                } catch (Throwable e) {
                    e.printStackTrace(out);
                }
                System.exit(0);
            }
        }.start();
        Looper.loop();
    }
}