package com.glasstube.app;

import android.net.Uri;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.util.Locale;

/** Network-level ad and telemetry blocker for YouTube WebView requests. */
final class AdBlocker {
    private static final String[] BLOCKED_HOSTS = {
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "googletagservices.com",
        "googletagmanager.com",
        "google-analytics.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "static.doubleclick.net",
        "ad.doubleclick.net",
        "pubads.g.doubleclick.net",
        "securepubads.g.doubleclick.net",
        "tpc.googlesyndication.com",
        "imasdk.googleapis.com",
        "innovid.com",
        "moatads.com",
        "scorecardresearch.com"
    };

    private static final String[] BLOCKED_PATH_TOKENS = {
        "/pagead/",
        "/api/stats/ads",
        "/api/stats/atr",
        "/ptracking",
        "/get_midroll_info",
        "/pcs/activeview",
        "/youtubei/v1/log_event",
        "/error_204",
        "/generate_204",
        "/ad_companion"
    };

    private AdBlocker() {}

    static boolean shouldBlock(Uri uri) {
        if (uri == null) {
            return false;
        }
        String host = uri.getHost();
        if (host != null) {
            String h = host.toLowerCase(Locale.US);
            for (String blocked : BLOCKED_HOSTS) {
                if (h.equals(blocked) || h.endsWith("." + blocked)) {
                    return true;
                }
            }
        }
        String path = uri.getPath();
        if (path != null) {
            String p = path.toLowerCase(Locale.US);
            for (String token : BLOCKED_PATH_TOKENS) {
                if (p.contains(token)) {
                    return true;
                }
            }
        }
        String full = uri.toString().toLowerCase(Locale.US);
        return full.contains("adformat=") || full.contains("ctier=l") || full.contains("/videoplayback") && full.contains("oad=");
    }

    static WebResourceResponse emptyResponse() {
        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
    }
}
