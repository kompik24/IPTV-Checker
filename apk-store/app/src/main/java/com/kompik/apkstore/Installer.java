package com.kompik.apkstore;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Установка скачанного APK через системный PackageInstaller (без сторонних библиотек и FileProvider). */
final class Installer {
    static final String ACTION = "com.kompik.apkstore.INSTALL_RESULT";

    interface Listener {
        void onResult(String itemId, boolean ok, String message);
    }

    /** Получатель результата; выставляет открытый экран. */
    static volatile Listener listener;

    private Installer() {}

    static void install(Context ctx, File apk, String itemId) throws IOException {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int sessionId = pi.createSession(params);
        try (PackageInstaller.Session session = pi.openSession(sessionId)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("app", 0, apk.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
            }
            Intent i = new Intent(ctx, InstallReceiver.class).setAction(ACTION).setPackage(ctx.getPackageName());
            i.putExtra("item", itemId);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent pending = PendingIntent.getBroadcast(ctx, sessionId, i, flags);
            session.commit(pending.getIntentSender());
        } catch (IOException | RuntimeException e) {
            try {
                pi.abandonSession(sessionId);
            } catch (RuntimeException ignored) {
                // сессия уже закрыта
            }
            throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage());
        }
    }

    static String explain(int status, String system) {
        switch (status) {
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                return "Установка отменена";
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                return "Установка заблокирована системой";
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                return "Конфликт: приложение подписано другим ключом. Удалите установленную версию и повторите";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                return "Приложение не подходит этому устройству";
            case PackageInstaller.STATUS_FAILURE_INVALID:
                return "Файл APK повреждён";
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                return "Не хватает места";
            default:
                return system == null || system.isEmpty() ? "Не удалось установить" : system;
        }
    }
}
