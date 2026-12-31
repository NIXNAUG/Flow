package io.github.nixnaug.flow;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** 系统安装器的回话：要用户确认，或者没装成。不对外开放，口令对得上才处理。 */
public class InstallReceiver extends BroadcastReceiver {
    static final String TOKEN = "token";

    @Override public void onReceive(Context context, Intent intent) {
        String token = Updater.token;
        if (token.isEmpty() || !token.equals(intent.getStringExtra(TOKEN))) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            // 界面还开着就由它打开；已经关掉时，系统可能不让从后台弹出来，留着等回到 App 再弹。
            MainActivity.confirm = confirm;
            MainActivity.askInstall();
            return;
        }
        Updater.token = "";
        MainActivity.confirm = null;
        if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
            ProxyService.notice = Lang.t("没有装上：", "Installation failed: ") + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        }
    }
}