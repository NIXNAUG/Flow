package io.github.nixnaug.flow;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** 开机、或 App 更新之后，恢复到关机前的开启状态。 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        Prefs prefs = new Prefs(context);
        if (!prefs.wanted()) return;
        try {
            ProxyService.send(context, ProxyService.RESTORE);
        } catch (RuntimeException e) {
            Log.w("Flow", "boot", e);
        }
    }
}
