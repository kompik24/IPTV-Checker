package com.kompik.litebrowser;

import android.app.Application;
import android.os.Build;
import android.webkit.WebView;

/** Для процесса «Инкогнито» задаёт отдельную папку данных WebView — куки и кэш не смешиваются с обычными. */
public class BrowserApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 28) {
            String process = Application.getProcessName();
            if (process != null && process.endsWith(":incognito")) WebView.setDataDirectorySuffix("incognito");
        }
    }
}
