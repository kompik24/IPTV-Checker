package com.kompik.cleanup;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;

/** Работа с памятью и завершение фоновых приложений. Использует только API, доступные с Android 2.2. */
final class Cleaner {
    private Cleaner() {}

    static long availableRam(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.availMem;
    }

    static long totalRam(Context c) {
        if (Build.VERSION.SDK_INT >= 16) {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.totalMem;
        }
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader("/proc/meminfo"), 1024);
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null && sb.length() < 2048) sb.append(line).append('\n');
            return Fmt.parseMemTotalBytes(sb.toString());
        } catch (IOException e) {
            return -1;
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (IOException ignored) {
                    // нечего делать
                }
            }
        }
    }

    /** Свободно / всего на внутреннем накопителе: {free, total}. */
    @SuppressWarnings("deprecation")
    static long[] storage() {
        try {
            StatFs s = new StatFs(Environment.getDataDirectory().getPath());
            long block = s.getBlockSize();
            return new long[]{s.getAvailableBlocks() * block, s.getBlockCount() * block};
        } catch (Exception e) {
            return new long[]{0, 0};
        }
    }

    /**
     * Завершает фоновые процессы пользовательских приложений.
     * Системные приложения, сама программа и текущий рабочий стол не трогаются.
     * Возвращает, сколько запущенных приложений было закрыто (то, что видно системе).
     */
    static int cleanBackground(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        PackageManager pm = c.getPackageManager();

        HashSet<String> protect = new HashSet<String>();
        protect.add(c.getPackageName());
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo launcher = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        if (launcher != null && launcher.activityInfo != null) protect.add(launcher.activityInfo.packageName);

        // Какие приложения реально работают. На Android 5.1+ система показывает только свои — тогда счётчик останется 0.
        HashSet<String> running = new HashSet<String>();
        List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
        if (procs != null) {
            for (ActivityManager.RunningAppProcessInfo p : procs) {
                if (p.pkgList != null) {
                    for (String pkg : p.pkgList) running.add(pkg);
                }
            }
        }

        int closed = 0;
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
            if (protect.contains(ai.packageName)) continue;
            try {
                am.killBackgroundProcesses(ai.packageName);
            } catch (Exception ignored) {
                continue;
            }
            if (running.contains(ai.packageName)) closed++;
        }
        return closed;
    }
}
