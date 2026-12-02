package com.kompik.litebrowser;

/** Обычный браузер. */
public class MainActivity extends BrowserActivity {
    @Override
    boolean incognito() {
        return false;
    }
}
