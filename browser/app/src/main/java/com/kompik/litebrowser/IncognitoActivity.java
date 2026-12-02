package com.kompik.litebrowser;

/** Инкогнито: отдельный процесс и отдельное хранилище, всё стирается при закрытии. */
public class IncognitoActivity extends BrowserActivity {
    @Override
    boolean incognito() {
        return true;
    }
}
