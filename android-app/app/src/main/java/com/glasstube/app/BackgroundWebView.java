package com.glasstube.app;

import android.content.Context;
import android.view.View;
import android.webkit.WebView;

/**
 * WebView subclass that avoids halting HTML5 media decoding when the screen locks
 * or the app enters background while audio-only background playback is enabled.
 */
class BackgroundWebView extends WebView {
    private boolean keepAliveInBackground = false;

    BackgroundWebView(Context context) {
        super(context);
    }

    void setKeepAliveInBackground(boolean keepAlive) {
        this.keepAliveInBackground = keepAlive;
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        if (keepAliveInBackground && visibility != View.VISIBLE) {
            super.onWindowVisibilityChanged(View.VISIBLE);
            return;
        }
        super.onWindowVisibilityChanged(visibility);
    }
}
