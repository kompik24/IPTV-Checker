package com.kompik.apkstore;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/** Принимает ответы установщика: просит подтверждение у пользователя и сообщает итог экрану. */
public class InstallReceiver extends BroadcastReceiver {
    @SuppressWarnings({"deprecation", "RedundantSuppression"})
    @Override
    public void onReceive(Context ctx, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String itemId = intent.getStringExtra("item");
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(confirm);
            }
            return;
        }
        Installer.Listener l = Installer.listener;
        if (l != null) {
            boolean ok = status == PackageInstaller.STATUS_SUCCESS;
            l.onResult(itemId, ok, ok ? "Установлено" : Installer.explain(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)));
        }
    }
}
