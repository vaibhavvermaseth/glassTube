package com.glasstube.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.TextUtils;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.OrientationEventListener;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * GlassTube Android v1.6 — Non-pausing PiP with On/Off switch, dedicated Liquid Glass
 * Settings page (Sign In / Change Account / Sign Out / PiP / BG Audio / SponsorBlock /
 * Auto-Rotate / Speed), dedicated Local Playlists page, Predictive Back, AdBlock & Lock.
 */
public class MainActivity extends Activity {
    private static final String HOME_URL = "https://m.youtube.com/";
    private static final String SIGN_IN_URL = "https://accounts.google.com/ServiceLogin?continue=https://m.youtube.com/";
    private static final String SWITCH_ACCOUNT_URL = "https://accounts.google.com/AccountChooser?continue=https://m.youtube.com/";
    private static final double[] SPEEDS = {0.75, 1.0, 1.25, 1.5, 2.0};
    private static final int REQ_NOTIF = 404;

    private static final String PIP_ACTION_PREV = "com.glasstube.app.PIP_PREV";
    private static final String PIP_ACTION_TOGGLE = "com.glasstube.app.PIP_TOGGLE";
    private static final String PIP_ACTION_NEXT = "com.glasstube.app.PIP_NEXT";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SettingsPrefs settings;
    private PlaylistStore playlistStore;
    private OrientationEventListener orientationListener;
    private OnBackInvokedCallback backCallback;

    private FrameLayout rootLayout;
    private FrameLayout fullscreenContainer;
    private BackgroundWebView webView;
    private LinearLayout topBar;
    private LinearLayout bottomDock;
    private TextView speedBtn;
    private TextView bgBtn;
    private TextView sbBtn;
    private TextView toastView;
    private FrameLayout lockOverlay;
    private TextView unlockPill;

    // Dedicated full-screen pages
    private LinearLayout settingsPage;
    private LinearLayout settingsContent;
    private LinearLayout playlistsPage;
    private LinearLayout playlistsContent;
    private TextView playlistsHeaderTitle;
    private TextView playlistsBackBtn;
    private int openedPlaylistIndex = -1;

    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;

    private int speedIdx = 1;
    private boolean sbEnabled = true;
    private boolean bgPlayEnabled = true;
    private boolean pipEnabled = true;
    private boolean autoRotateEnabled = true;
    private boolean locked = false;
    private boolean isMediaPlaying = false;
    private boolean isInPip = false;
    private boolean enteringPip = false;
    private boolean isForeground = true;
    private int insetTop = 0;
    private int insetBottom = 0;
    private int pendingOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    private String currentTitle = "GlassTube";
    private String currentArtist = "YouTube";
    private String currentUrl = HOME_URL;
    private String lastVideoId = "";
    private volatile boolean pageIsYouTube = true;
    private List<PlaylistStore.Track> activeQueue = null;
    private int activeQueueIndex = -1;

    private final Runnable applyOrientTask = new Runnable() {
        @Override
        public void run() {
            if (autoRotateEnabled && !locked && !isInPip && pendingOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                setRequestedOrientation(pendingOrientation);
            }
        }
    };

    private final BroadcastReceiver pipReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            if (PIP_ACTION_PREV.equals(act)) {
                playPrevTrack();
            } else if (PIP_ACTION_TOGGLE.equals(act)) {
                webView.evaluateJavascript(Scripts.TOGGLE_PLAY_JS, null);
            } else if (PIP_ACTION_NEXT.equals(act)) {
                playNextTrack();
            }
        }
    };

    private final Runnable hideToastTask = new Runnable() {
        @Override
        public void run() {
            if (toastView != null) {
                toastView.animate().alpha(0f).translationY(dp(10)).setDuration(180).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        toastView.setVisibility(View.GONE);
                    }
                }).start();
            }
        }
    };

    private final Runnable hideUnlockTask = new Runnable() {
        @Override
        public void run() {
            if (unlockPill != null) {
                unlockPill.animate().alpha(0f).setDuration(220).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        unlockPill.setVisibility(View.GONE);
                    }
                }).start();
            }
        }
    };

    @SuppressLint({"SetJavaScriptEnabled", "UnspecifiedRegisterReceiverFlag"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        settings = new SettingsPrefs(this);
        playlistStore = new PlaylistStore(this);
        bgPlayEnabled = settings.isBgEnabled();
        pipEnabled = settings.isPipEnabled();
        sbEnabled = settings.isSbEnabled();
        autoRotateEnabled = settings.isAutoRotateEnabled();
        speedIdx = Math.max(0, Math.min(SPEEDS.length - 1, settings.getSpeedIdx()));

        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = new OnBackInvokedCallback() {
                @Override
                public void onBackInvoked() {
                    handleBack();
                }
            };
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }

        setupOrientationDetector();

        IntentFilter pipFilter = new IntentFilter();
        pipFilter.addAction(PIP_ACTION_PREV);
        pipFilter.addAction(PIP_ACTION_TOGGLE);
        pipFilter.addAction(PIP_ACTION_NEXT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(pipReceiver, pipFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(pipReceiver, pipFilter);
        }

        PlaybackService.setControlListener(new PlaybackService.ControlListener() {
            @Override
            public void onPrev() {
                handler.post(new Runnable() {
                    @Override
                    public void run() { playPrevTrack(); }
                });
            }

            @Override
            public void onTogglePlay() {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (webView != null) webView.evaluateJavascript(Scripts.TOGGLE_PLAY_JS, null);
                    }
                });
            }

            @Override
            public void onNext() {
                handler.post(new Runnable() {
                    @Override
                    public void run() { playNextTrack(); }
                });
            }

            @Override
            public void onStopPlayback() {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        isMediaPlaying = false;
                        if (webView != null) {
                            webView.evaluateJavascript(Scripts.PAUSE_JS, null);
                            webView.setKeepAliveInBackground(false);
                        }
                        updatePipParams();
                    }
                });
            }
        });

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.parseColor("#171A21"));
        setContentView(rootLayout);

        webView = new BackgroundWebView(this);
        webView.setBackgroundColor(Color.parseColor("#171A21"));
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        configureWebView(webView);
        rootLayout.addView(webView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        fullscreenContainer = new FrameLayout(this);
        fullscreenContainer.setBackgroundColor(Color.BLACK);
        fullscreenContainer.setVisibility(View.GONE);
        rootLayout.addView(fullscreenContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildTopBar();
        buildBottomDock();
        buildSettingsPage();
        buildPlaylistsPage();
        buildToast();
        buildLockOverlay();
        applyInsets();
        updatePipParams();

        String startUrl = resolveIntentUrl(getIntent());
        webView.loadUrl(startUrl != null ? startUrl : HOME_URL);

        if (!settings.isBgConfigured()) {
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isFinishing()) {
                        showBackgroundSetupDialog();
                    }
                }
            }, 350);
        }
    }

    private void showBackgroundSetupDialog() {
        String msg = "Choose what GlassTube should do when you lock your screen or leave the app without pausing:\n\n"
            + "\u2022 Play Audio (Low Data): Keeps audio playing on lock (144p & video hidden) with lock-screen Prev/Play/Next controls.\n"
            + "\u2022 Pause Playback: Stops playback when leaving.\n\n"
            + "You can change this and PiP anytime inside Settings.";
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Background Playback Setup")
            .setMessage(msg)
            .setCancelable(false)
            .setPositiveButton("Play Audio (Low Data)", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    applyBgSetting(true);
                    requestNotificationPermissionIfNeeded();
                    showToast("Background audio enabled");
                }
            })
            .setNegativeButton("Pause Playback", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    applyBgSetting(false);
                    showToast("Will pause when leaving");
                }
            })
            .show();
    }

    private void applyBgSetting(boolean enable) {
        bgPlayEnabled = enable;
        settings.setBgEnabled(enable);
        refreshTopBarBadges();
        updatePipParams();
    }

    private void refreshTopBarBadges() {
        if (bgBtn != null) {
            bgBtn.setText(bgPlayEnabled ? "BG" : "PAUSE");
            bgBtn.setBackgroundResource(bgPlayEnabled ? R.drawable.glass_badge : R.drawable.glass_pill);
            bgBtn.setTextColor(bgPlayEnabled ? Color.parseColor("#96F2D4") : Color.WHITE);
        }
        if (sbBtn != null) {
            sbBtn.setText(sbEnabled ? "SB" : "SB OFF");
            sbBtn.setBackgroundResource(sbEnabled ? R.drawable.glass_accent : R.drawable.glass_pill);
        }
        if (speedBtn != null) {
            speedBtn.setText(SPEEDS[speedIdx] + "x");
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String url = resolveIntentUrl(intent);
        if (url != null) {
            closeOverlayPages();
            webView.loadUrl(url);
        }
    }

    private String resolveIntentUrl(Intent intent) {
        if (intent == null || intent.getData() == null) return null;
        String s = intent.getData().toString();
        if (!isAllowedYouTubeUrl(s)) return null;
        Uri uri = Uri.parse(s);
        String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.US) : "";
        if ("www.youtube.com".equals(host) || "youtube.com".equals(host)) {
            return uri.buildUpon().authority("m.youtube.com").build().toString();
        }
        return s;
    }

    private static boolean isAllowedYouTubeUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            Uri uri = Uri.parse(url);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) return false;
            if (!"https".equalsIgnoreCase(scheme)) return false;
            String h = host.toLowerCase(Locale.US);
            return h.equals("youtube.com") || h.endsWith(".youtube.com") || h.equals("youtu.be");
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isAllowedNavigationUrl(Uri uri) {
        if (uri == null) return false;
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null) return false;
        if (!"https".equalsIgnoreCase(scheme)) return false;
        String h = host.toLowerCase(Locale.US);
        if (h.equals("youtube.com") || h.endsWith(".youtube.com") || h.equals("youtu.be")) return true;
        if (h.equals("myaccount.google.com") || h.equals("consent.google.com") || h.equals("ogs.google.com")) return true;
        if (h.equals("accounts.google.com")) return true;
        return h.matches("^accounts\\.google\\.(com?\\.)?[a-z]{2}$");
    }

    private void loadYouTubeUrl(String url) {
        if (webView != null && isAllowedYouTubeUrl(url)) {
            webView.loadUrl(url);
        } else {
            showToast("Blocked non-YouTube URL");
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView(WebView wv) {
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setBuiltInZoomControls(false);
        ws.setSupportZoom(false);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);

        wv.addJavascriptInterface(new Bridge(), "GlassTube");

        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (isAllowedNavigationUrl(uri)) {
                    return false;
                }
                if (uri != null && "https".equalsIgnoreCase(uri.getScheme())) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (Exception ignored) {
                    }
                }
                return true;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (AdBlocker.shouldBlock(request.getUrl())) {
                    return AdBlocker.emptyResponse();
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                pageIsYouTube = isAllowedYouTubeUrl(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pageIsYouTube = isAllowedYouTubeUrl(url);
                if (pageIsYouTube) {
                    view.evaluateJavascript(Scripts.LIQUID_GLASS_AND_ADBLOCK_JS, null);
                    view.evaluateJavascript(Scripts.setSpeedJs(SPEEDS[speedIdx]), null);
                    view.evaluateJavascript(Scripts.setSponsorBlockJs(sbEnabled), null);
                    handleVideoUrl(url);
                }
            }
        });

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                fullscreenContainer.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                fullscreenContainer.setVisibility(View.VISIBLE);
                webView.setVisibility(View.GONE);
                setWebViewMargins(0, 0);
                setChromeVisible(false);
                applyImmersive(true);
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                fullscreenContainer.removeView(customView);
                fullscreenContainer.setVisibility(View.GONE);
                customView = null;
                if (customViewCallback != null) {
                    customViewCallback.onCustomViewHidden();
                    customViewCallback = null;
                }
                webView.setVisibility(View.VISIBLE);
                if (!locked && !isInPip) {
                    applyStandardMargins();
                    setChromeVisible(true);
                    applyImmersive(false);
                }
            }
        });
    }

    // ───────────────────────────── Top Bar & Bottom Dock ─────────────────────────────

    private void buildTopBar() {
        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundResource(R.drawable.glass_bar);
        topBar.setPadding(dp(8), dp(5), dp(8), dp(5));
        topBar.setElevation(dp(8));

        TextView mark = new TextView(this);
        mark.setText("\u25B6");
        mark.setTextColor(Color.WHITE);
        mark.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        mark.setTypeface(Typeface.DEFAULT_BOLD);
        mark.setGravity(Gravity.CENTER);
        mark.setBackgroundResource(R.drawable.glass_accent);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(dp(24), dp(24));
        mLp.rightMargin = dp(7);
        topBar.addView(mark, mLp);

        TextView title = new TextView(this);
        title.setText("GlassTube");
        title.setTextColor(Color.parseColor("#F6F8FC"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        bgBtn = makeCompactPill("BG", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyBgSetting(!bgPlayEnabled);
                if (bgPlayEnabled) requestNotificationPermissionIfNeeded();
                showToast(bgPlayEnabled ? "Background audio ON" : "Pause when leaving");
            }
        });
        LinearLayout.LayoutParams bgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bgLp.rightMargin = dp(5);
        topBar.addView(bgBtn, bgLp);

        sbBtn = makeCompactPill("SB", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sbEnabled = !sbEnabled;
                settings.setSbEnabled(sbEnabled);
                refreshTopBarBadges();
                webView.evaluateJavascript(Scripts.setSponsorBlockJs(sbEnabled), null);
                showToast(sbEnabled ? "SponsorBlock ON" : "SponsorBlock OFF");
            }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.rightMargin = dp(5);
        topBar.addView(sbBtn, sbLp);

        speedBtn = makeCompactPill("1.0x", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                speedIdx = (speedIdx + 1) % SPEEDS.length;
                settings.setSpeedIdx(speedIdx);
                double rate = SPEEDS[speedIdx];
                refreshTopBarBadges();
                webView.evaluateJavascript(Scripts.setSpeedJs(rate), null);
                showToast("Speed " + rate + "x");
            }
        });
        topBar.addView(speedBtn);
        refreshTopBarBadges();

        FrameLayout.LayoutParams tbLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(42), Gravity.TOP);
        tbLp.setMargins(dp(10), dp(8), dp(10), 0);
        rootLayout.addView(topBar, tbLp);
    }

    private void buildBottomDock() {
        bottomDock = new LinearLayout(this);
        bottomDock.setOrientation(LinearLayout.HORIZONTAL);
        bottomDock.setGravity(Gravity.CENTER_VERTICAL);
        bottomDock.setBackgroundResource(R.drawable.glass_bar);
        bottomDock.setPadding(dp(6), dp(6), dp(6), dp(6));
        bottomDock.setElevation(dp(10));

        addDockBtn("Home", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeOverlayPages();
                webView.loadUrl(HOME_URL);
            }
        });
        addDockBtn("Search", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeOverlayPages();
                webView.evaluateJavascript(Scripts.FOCUS_SEARCH_JS, null);
            }
        });
        addDockBtn("Lists", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPlaylistsPage(-1);
            }
        });
        addDockBtn("Settings", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSettingsPage();
            }
        });
        addDockBtn("Lock", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeOverlayPages();
                setLocked(true);
            }
        });

        FrameLayout.LayoutParams bdLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(50), Gravity.BOTTOM);
        bdLp.setMargins(dp(10), 0, dp(10), dp(10));
        rootLayout.addView(bottomDock, bdLp);
    }

    private void addDockBtn(String label, boolean accent, View.OnClickListener listener) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setGravity(Gravity.CENTER);
        btn.setBackgroundResource(accent ? R.drawable.glass_accent : R.drawable.glass_pill);
        btn.setPadding(dp(2), dp(8), dp(2), dp(8));
        btn.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        bottomDock.addView(btn, lp);
    }

    // ───────────────────────────── Dedicated Settings Page ─────────────────────────────

    private void buildSettingsPage() {
        settingsPage = new LinearLayout(this);
        settingsPage.setOrientation(LinearLayout.VERTICAL);
        settingsPage.setBackgroundColor(Color.parseColor("#FA171A21"));
        settingsPage.setVisibility(View.GONE);
        settingsPage.setClickable(true);
        settingsPage.setElevation(dp(20));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundResource(R.drawable.glass_bar);
        header.setPadding(dp(10), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        hLp.setMargins(dp(12), dp(10), dp(12), dp(6));

        TextView back = makeCompactPill("\u2190 Back", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) { closeOverlayPages(); }
        });
        back.setPadding(dp(12), dp(6), dp(12), dp(6));
        header.addView(back);

        TextView hTitle = new TextView(this);
        hTitle.setText("Settings");
        hTitle.setTextColor(Color.WHITE);
        hTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        hTitle.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams htLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        htLp.leftMargin = dp(12);
        header.addView(hTitle, htLp);

        settingsPage.addView(header, hLp);

        ScrollView scroll = new ScrollView(this);
        settingsContent = new LinearLayout(this);
        settingsContent.setOrientation(LinearLayout.VERTICAL);
        settingsContent.setPadding(dp(14), dp(4), dp(14), dp(36));
        scroll.addView(settingsContent);
        settingsPage.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        rootLayout.addView(settingsPage, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void openSettingsPage() {
        closePageImmediate(playlistsPage);
        renderSettingsRows();
        settingsPage.setPadding(0, insetTop, 0, insetBottom);
        settingsPage.setVisibility(View.VISIBLE);
        settingsPage.setAlpha(0f);
        settingsPage.setTranslationY(dp(24));
        settingsPage.animate().alpha(1f).translationY(0f).setDuration(180).start();
    }

    private void renderSettingsRows() {
        settingsContent.removeAllViews();

        addSectionHeader(settingsContent, "ACCOUNT");
        addActionRow(settingsContent, "Sign In to Google / YouTube", "Sync subscriptions, history & comments", "Sign In", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeOverlayPages();
                webView.loadUrl(SIGN_IN_URL);
            }
        });
        addActionRow(settingsContent, "Switch / Change Account", "Choose a different Google account", "Switch", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeOverlayPages();
                webView.loadUrl(SWITCH_ACCOUNT_URL);
            }
        });
        addActionRow(settingsContent, "Sign Out & Clear Cookies", "Remove saved login session from device", "Sign Out", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CookieManager.getInstance().removeAllCookies(null);
                CookieManager.getInstance().flush();
                webView.loadUrl(HOME_URL);
                closeOverlayPages();
                showToast("Signed out & cookies cleared");
            }
        });

        addSectionHeader(settingsContent, "PLAYBACK & PICTURE-IN-PICTURE");
        addToggleRow(settingsContent, "Picture-in-Picture (PiP)", "Float playing video without pausing on Home", pipEnabled, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pipEnabled = !pipEnabled;
                settings.setPipEnabled(pipEnabled);
                updatePipParams();
                renderSettingsRows();
                showToast(pipEnabled ? "PiP turned ON" : "PiP turned OFF");
            }
        });
        if (pipEnabled) {
            addActionRow(settingsContent, "Enter PiP Now", "Float current video immediately", "Open PiP", true, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    closeOverlayPages();
                    enterPip();
                }
            });
        }
        addToggleRow(settingsContent, "Background Audio (Low Data)", "Keep audio playing when locked (144p, video off)", bgPlayEnabled, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                applyBgSetting(!bgPlayEnabled);
                if (bgPlayEnabled) requestNotificationPermissionIfNeeded();
                renderSettingsRows();
                showToast(bgPlayEnabled ? "Background audio ON" : "Background audio OFF");
            }
        });
        addToggleRow(settingsContent, "SponsorBlock Auto-Skip", "Skip sponsor, intro, outro & promo segments", sbEnabled, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sbEnabled = !sbEnabled;
                settings.setSbEnabled(sbEnabled);
                refreshTopBarBadges();
                webView.evaluateJavascript(Scripts.setSponsorBlockJs(sbEnabled), null);
                renderSettingsRows();
            }
        });
        addToggleRow(settingsContent, "Auto-Rotate on Landscape", "Fullscreen smoothly when tilted sideways", autoRotateEnabled, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                autoRotateEnabled = !autoRotateEnabled;
                settings.setAutoRotateEnabled(autoRotateEnabled);
                if (!autoRotateEnabled) {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                } else {
                    setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
                }
                renderSettingsRows();
            }
        });
        addActionRow(settingsContent, "Default Playback Speed", "Tap to cycle 0.75x – 2.0x", SPEEDS[speedIdx] + "x", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                speedIdx = (speedIdx + 1) % SPEEDS.length;
                settings.setSpeedIdx(speedIdx);
                refreshTopBarBadges();
                webView.evaluateJavascript(Scripts.setSpeedJs(SPEEDS[speedIdx]), null);
                renderSettingsRows();
            }
        });

        addSectionHeader(settingsContent, "LIBRARY & STORAGE");
        int listCount = playlistStore.loadAll().size();
        addActionRow(settingsContent, "Local Playlists", listCount + " saved playlists (no login required)", "Open", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openPlaylistsPage(-1);
            }
        });
        addActionRow(settingsContent, "Clear Web Cache & History", "Frees temporary YouTube assets", "Clear", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                webView.clearCache(true);
                webView.clearHistory();
                showToast("Cache & history cleared");
            }
        });

        addSectionHeader(settingsContent, "ABOUT");
        addInfoRow(settingsContent, "GlassTube Android v0.9.0.0", "Network + JS AdBlock Active  •  No-login Local Playlists  •  Non-pausing PiP & Lock-Screen Media Controls");
    }

    // ───────────────────────────── Dedicated Local Playlists Page ─────────────────────────────

    private void buildPlaylistsPage() {
        playlistsPage = new LinearLayout(this);
        playlistsPage.setOrientation(LinearLayout.VERTICAL);
        playlistsPage.setBackgroundColor(Color.parseColor("#FA171A21"));
        playlistsPage.setVisibility(View.GONE);
        playlistsPage.setClickable(true);
        playlistsPage.setElevation(dp(20));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundResource(R.drawable.glass_bar);
        header.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        hLp.setMargins(dp(12), dp(10), dp(12), dp(6));

        playlistsBackBtn = makeCompactPill("\u2190 Back", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (openedPlaylistIndex >= 0) {
                    openedPlaylistIndex = -1;
                    renderPlaylists();
                } else {
                    closeOverlayPages();
                }
            }
        });
        playlistsBackBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        header.addView(playlistsBackBtn);

        playlistsHeaderTitle = new TextView(this);
        playlistsHeaderTitle.setText("Local Playlists");
        playlistsHeaderTitle.setTextColor(Color.WHITE);
        playlistsHeaderTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        playlistsHeaderTitle.setTypeface(Typeface.DEFAULT_BOLD);
        playlistsHeaderTitle.setSingleLine(true);
        playlistsHeaderTitle.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams htLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        htLp.leftMargin = dp(10);
        header.addView(playlistsHeaderTitle, htLp);

        TextView newBtn = makeCompactPill("+ New", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) { showCreatePlaylistDialog(); }
        });
        newBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        header.addView(newBtn);

        playlistsPage.addView(header, hLp);

        ScrollView scroll = new ScrollView(this);
        playlistsContent = new LinearLayout(this);
        playlistsContent.setOrientation(LinearLayout.VERTICAL);
        playlistsContent.setPadding(dp(14), dp(6), dp(14), dp(36));
        scroll.addView(playlistsContent);
        playlistsPage.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        rootLayout.addView(playlistsPage, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void openPlaylistsPage(int playlistIndex) {
        closePageImmediate(settingsPage);
        openedPlaylistIndex = playlistIndex;
        renderPlaylists();
        playlistsPage.setPadding(0, insetTop, 0, insetBottom);
        playlistsPage.setVisibility(View.VISIBLE);
        playlistsPage.setAlpha(0f);
        playlistsPage.setTranslationY(dp(24));
        playlistsPage.animate().alpha(1f).translationY(0f).setDuration(180).start();
    }

    private void renderPlaylists() {
        playlistsContent.removeAllViews();
        final List<PlaylistStore.Playlist> all = playlistStore.loadAll();

        if (openedPlaylistIndex >= 0 && openedPlaylistIndex < all.size()) {
            final int pIdx = openedPlaylistIndex;
            final PlaylistStore.Playlist p = all.get(pIdx);
            playlistsHeaderTitle.setText(p.name);

            // Action strip: Play All & Delete List
            LinearLayout strip = new LinearLayout(this);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setPadding(0, dp(4), 0, dp(10));
            if (!p.tracks.isEmpty()) {
                TextView playAll = makeCompactPill("\u25B6 Play All (" + p.tracks.size() + ")", true, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        activeQueue = p.tracks;
                        activeQueueIndex = 0;
                        closeOverlayPages();
                        loadYouTubeUrl(p.tracks.get(0).url);
                        showToast("Playing " + p.name);
                    }
                });
                playAll.setPadding(dp(14), dp(8), dp(14), dp(8));
                LinearLayout.LayoutParams paLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                paLp.rightMargin = dp(8);
                strip.addView(playAll, paLp);
            }
            if (isWatchPage()) {
                TextView saveHere = makeCompactPill("+ Save Current", false, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        PlaylistStore.Track t = new PlaylistStore.Track(
                            lastVideoId, currentTitle, currentArtist,
                            currentUrl != null && !currentUrl.isEmpty() ? currentUrl : "https://m.youtube.com/watch?v=" + lastVideoId);
                        boolean ok = playlistStore.addTrack(pIdx, t);
                        showToast(ok ? "Added to " + p.name : "Already saved");
                        renderPlaylists();
                    }
                });
                saveHere.setPadding(dp(12), dp(8), dp(12), dp(8));
                LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                shLp.rightMargin = dp(8);
                strip.addView(saveHere, shLp);
            }
            TextView delList = makeCompactPill("Delete", false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    playlistStore.deletePlaylist(pIdx);
                    openedPlaylistIndex = -1;
                    showToast("Deleted " + p.name);
                    renderPlaylists();
                }
            });
            delList.setPadding(dp(12), dp(8), dp(12), dp(8));
            strip.addView(delList);
            playlistsContent.addView(strip);

            if (p.tracks.isEmpty()) {
                addInfoRow(playlistsContent, "No videos saved yet", "Open any video or song, then tap Lists → Save Current.");
                return;
            }
            for (int i = 0; i < p.tracks.size(); i++) {
                final int tIdx = i;
                final PlaylistStore.Track tr = p.tracks.get(i);
                LinearLayout row = makeCardRow();
                LinearLayout txt = new LinearLayout(this);
                txt.setOrientation(LinearLayout.VERTICAL);
                TextView t1 = new TextView(this);
                t1.setText((i + 1) + ". " + tr.title);
                t1.setTextColor(Color.WHITE);
                t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                t1.setTypeface(Typeface.DEFAULT_BOLD);
                t1.setMaxLines(2);
                t1.setEllipsize(TextUtils.TruncateAt.END);
                TextView t2 = new TextView(this);
                t2.setText(tr.artist);
                t2.setTextColor(Color.parseColor("#9FB0CC"));
                t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                txt.addView(t1);
                txt.addView(t2);
                row.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        activeQueue = p.tracks;
                        activeQueueIndex = tIdx;
                        closeOverlayPages();
                        loadYouTubeUrl(tr.url);
                    }
                });
                TextView rm = makeCompactPill("\u2715", false, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        playlistStore.removeTrack(pIdx, tIdx);
                        renderPlaylists();
                    }
                });
                LinearLayout.LayoutParams rmLp = new LinearLayout.LayoutParams(dp(34), dp(32));
                rmLp.leftMargin = dp(8);
                row.addView(rm, rmLp);
                playlistsContent.addView(row);
            }
            return;
        }

        playlistsHeaderTitle.setText("Local Playlists");
        if (isWatchPage()) {
            addActionRow(playlistsContent, "Save Current Video", currentTitle, "+ Save", true, new View.OnClickListener() {
                @Override
                public void onClick(View v) { showAddCurrentToPlaylistDialog(); }
            });
        } else {
            addInfoRow(playlistsContent, "Works Offline — No Login Needed", "Open any video or song and save it straight to a local playlist.");
        }

        addSectionHeader(playlistsContent, "YOUR PLAYLISTS");
        for (int i = 0; i < all.size(); i++) {
            final int idx = i;
            PlaylistStore.Playlist p = all.get(i);
            addActionRow(playlistsContent, p.name, p.tracks.size() + " saved track" + (p.tracks.size() == 1 ? "" : "s"), "Open", false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openedPlaylistIndex = idx;
                    renderPlaylists();
                }
            });
        }
    }

    private void closeOverlayPages() {
        closePageSmooth(settingsPage);
        closePageSmooth(playlistsPage);
        openedPlaylistIndex = -1;
    }

    private void closePageImmediate(View page) {
        if (page != null) page.setVisibility(View.GONE);
    }

    private void closePageSmooth(final View page) {
        if (page != null && page.getVisibility() == View.VISIBLE) {
            page.animate().alpha(0f).translationY(dp(20)).setDuration(150).withEndAction(new Runnable() {
                @Override
                public void run() { page.setVisibility(View.GONE); }
            }).start();
        }
    }

    // ───────────────────────────── Card Row Helpers ─────────────────────────────

    private void addSectionHeader(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#8899B8"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(4), dp(14), dp(4), dp(6));
        parent.addView(tv);
    }

    private LinearLayout makeCardRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.glass_bar);
        row.setPadding(dp(14), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    private void addActionRow(LinearLayout parent, String title, String sub, String btnLabel, boolean accent, View.OnClickListener listener) {
        LinearLayout row = makeCardRow();
        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(Color.WHITE);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        t1.setSingleLine(true);
        t1.setEllipsize(TextUtils.TruncateAt.END);
        TextView t2 = new TextView(this);
        t2.setText(sub);
        t2.setTextColor(Color.parseColor("#9FB0CC"));
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        t2.setMaxLines(2);
        t2.setEllipsize(TextUtils.TruncateAt.END);
        txt.addView(t1);
        txt.addView(t2);
        row.addView(txt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pill = makeCompactPill(btnLabel, accent, listener);
        pill.setPadding(dp(13), dp(7), dp(13), dp(7));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.leftMargin = dp(10);
        row.addView(pill, pLp);
        row.setOnClickListener(listener);
        parent.addView(row);
    }

    private void addToggleRow(LinearLayout parent, String title, String sub, boolean enabled, View.OnClickListener listener) {
        addActionRow(parent, title, sub, enabled ? "ON" : "OFF", enabled, listener);
    }

    private void addInfoRow(LinearLayout parent, String title, String sub) {
        LinearLayout row = makeCardRow();
        LinearLayout txt = new LinearLayout(this);
        txt.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = new TextView(this);
        t1.setText(title);
        t1.setTextColor(Color.WHITE);
        t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        t1.setTypeface(Typeface.DEFAULT_BOLD);
        TextView t2 = new TextView(this);
        t2.setText(sub);
        t2.setTextColor(Color.parseColor("#9FB0CC"));
        t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        txt.addView(t1);
        txt.addView(t2);
        row.addView(txt);
        parent.addView(row);
    }

    private TextView makeCompactPill(String label, boolean accent, View.OnClickListener listener) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setBackgroundResource(accent ? R.drawable.glass_accent : R.drawable.glass_pill);
        tv.setPadding(dp(9), dp(4), dp(9), dp(4));
        tv.setOnClickListener(listener);
        return tv;
    }

    // ───────────────────────────── Toast & Screen Lock ─────────────────────────────

    private void buildToast() {
        toastView = new TextView(this);
        toastView.setBackgroundResource(R.drawable.glass_toast);
        toastView.setTextColor(Color.parseColor("#E8F4FF"));
        toastView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        toastView.setTypeface(Typeface.DEFAULT_BOLD);
        toastView.setPadding(dp(14), dp(7), dp(14), dp(7));
        toastView.setElevation(dp(26));
        toastView.setVisibility(View.GONE);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(74);
        rootLayout.addView(toastView, lp);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void buildLockOverlay() {
        lockOverlay = new FrameLayout(this);
        lockOverlay.setVisibility(View.GONE);
        lockOverlay.setClickable(true);
        lockOverlay.setFocusable(true);
        lockOverlay.setElevation(dp(24));
        lockOverlay.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_DOWN) revealUnlockPill();
                return true;
            }
        });

        unlockPill = makeCompactPill("Unlock Screen", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) { setLocked(false); }
        });
        unlockPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        unlockPill.setPadding(dp(18), dp(9), dp(18), dp(9));
        unlockPill.setVisibility(View.GONE);
        FrameLayout.LayoutParams upLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        upLp.bottomMargin = dp(28);
        lockOverlay.addView(unlockPill, upLp);

        rootLayout.addView(lockOverlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void revealUnlockPill() {
        unlockPill.setVisibility(View.VISIBLE);
        unlockPill.setAlpha(0f);
        unlockPill.animate().alpha(1f).setDuration(160).start();
        handler.removeCallbacks(hideUnlockTask);
        handler.postDelayed(hideUnlockTask, 2200);
    }

    private void setLocked(boolean enable) {
        locked = enable;
        if (locked) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LOCKED);
            setChromeVisible(false);
            setWebViewMargins(0, 0);
            applyImmersive(true);
            lockOverlay.setVisibility(View.VISIBLE);
            unlockPill.setVisibility(View.GONE);
            showToast("Locked — tap screen to unlock");
        } else {
            lockOverlay.setVisibility(View.GONE);
            handler.removeCallbacks(hideUnlockTask);
            setRequestedOrientation(autoRotateEnabled
                ? ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            if (customView == null) {
                boolean isLandscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
                if (isLandscape && isWatchPage()) {
                    setChromeVisible(false);
                    setWebViewMargins(0, 0);
                    applyImmersive(true);
                } else {
                    applyStandardMargins();
                    setChromeVisible(true);
                    applyImmersive(false);
                }
            }
            showToast("Unlocked");
        }
        updatePipParams();
    }

    private void setChromeVisible(boolean show) {
        if (show) {
            topBar.setVisibility(View.VISIBLE);
            bottomDock.setVisibility(View.VISIBLE);
            topBar.animate().alpha(1f).translationY(0f).setDuration(180).start();
            bottomDock.animate().alpha(1f).translationY(0f).setDuration(180).start();
        } else {
            topBar.animate().alpha(0f).translationY(-dp(24)).setDuration(160).withEndAction(new Runnable() {
                @Override
                public void run() { topBar.setVisibility(View.GONE); }
            }).start();
            bottomDock.animate().alpha(0f).translationY(dp(24)).setDuration(160).withEndAction(new Runnable() {
                @Override
                public void run() { bottomDock.setVisibility(View.GONE); }
            }).start();
        }
    }

    private void applyImmersive(boolean immersive) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = getWindow().getInsetsController();
            if (ctrl != null) {
                if (immersive) {
                    ctrl.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                    ctrl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                } else {
                    ctrl.show(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                }
            }
        } else {
            int flags = immersive
                ? (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
                : View.SYSTEM_UI_FLAG_VISIBLE;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
    }

    private void setWebViewMargins(int topPx, int bottomPx) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) webView.getLayoutParams();
        lp.topMargin = topPx;
        lp.bottomMargin = bottomPx;
        webView.setLayoutParams(lp);
    }

    private void applyStandardMargins() {
        setWebViewMargins(insetTop + dp(56), insetBottom + dp(66));
    }

    private void applyInsets() {
        rootLayout.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int top;
                int bottom;
                if (Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets sys = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    top = sys.top;
                    bottom = sys.bottom;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                insetTop = top;
                insetBottom = bottom;
                FrameLayout.LayoutParams tbLp = (FrameLayout.LayoutParams) topBar.getLayoutParams();
                tbLp.topMargin = top + dp(8);
                topBar.setLayoutParams(tbLp);
                FrameLayout.LayoutParams bdLp = (FrameLayout.LayoutParams) bottomDock.getLayoutParams();
                bdLp.bottomMargin = bottom + dp(10);
                bottomDock.setLayoutParams(bdLp);
                FrameLayout.LayoutParams tsLp = (FrameLayout.LayoutParams) toastView.getLayoutParams();
                tsLp.bottomMargin = bottom + dp(74);
                toastView.setLayoutParams(tsLp);
                if (!isInPip && !locked && customView == null) {
                    applyStandardMargins();
                } else {
                    setWebViewMargins(0, 0);
                }
                return insets;
            }
        });
    }

    // ───────────────────────────── Non-Pausing PiP & Background Lifecycle ─────────────────────────────

    private PictureInPictureParams buildPipParams() {
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder()
            .setAspectRatio(new Rational(16, 9));
        if (Build.VERSION.SDK_INT >= 31) {
            b.setAutoEnterEnabled(pipEnabled && isMediaPlaying && !locked);
            b.setSeamlessResizeEnabled(true);
        }
        int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        List<RemoteAction> actions = new ArrayList<RemoteAction>();
        actions.add(new RemoteAction(
            Icon.createWithResource(this, R.drawable.ic_prev),
            "Previous", "Previous",
            PendingIntent.getBroadcast(this, 10, new Intent(PIP_ACTION_PREV).setPackage(getPackageName()), pFlags)));
        actions.add(new RemoteAction(
            Icon.createWithResource(this, isMediaPlaying ? R.drawable.ic_pause : R.drawable.ic_play),
            isMediaPlaying ? "Pause" : "Play", isMediaPlaying ? "Pause" : "Play",
            PendingIntent.getBroadcast(this, 11, new Intent(PIP_ACTION_TOGGLE).setPackage(getPackageName()), pFlags)));
        actions.add(new RemoteAction(
            Icon.createWithResource(this, R.drawable.ic_next),
            "Next", "Next",
            PendingIntent.getBroadcast(this, 12, new Intent(PIP_ACTION_NEXT).setPackage(getPackageName()), pFlags)));
        b.setActions(actions);
        return b.build();
    }

    private void updatePipParams() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                setPictureInPictureParams(buildPipParams());
            } catch (Exception ignored) {
            }
        }
    }

    private void enterPip() {
        if (!pipEnabled) {
            showToast("Enable PiP in Settings first");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                enteringPip = true;
                // Keep WebView alive BEFORE Android transitions the window into PiP!
                webView.setKeepAliveInBackground(true);
                webView.evaluateJavascript(Scripts.setPipVideoOnlyJs(true), null);
                boolean ok = enterPictureInPictureMode(buildPipParams());
                if (!ok) {
                    enteringPip = false;
                    webView.evaluateJavascript(Scripts.setPipVideoOnlyJs(false), null);
                    showToast("PiP blocked by system settings");
                }
            } catch (Exception e) {
                enteringPip = false;
                webView.evaluateJavascript(Scripts.setPipVideoOnlyJs(false), null);
                showToast("PiP unavailable right now");
            }
        } else {
            showToast("PiP requires Android 8.0+");
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (pipEnabled && isMediaPlaying && !isInPictureInPictureMode() && !enteringPip && !isScreenOff() && !locked) {
            enterPip();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        isForeground = false;
        if (orientationListener != null) orientationListener.disable();
        boolean inPipNow = isInPictureInPictureMode() || enteringPip;
        if (inPipNow) {
            // CRITICAL: keep WebView timers & decoding running so PiP NEVER pauses!
            webView.setKeepAliveInBackground(true);
            webView.onResume();
            webView.evaluateJavascript(Scripts.setPipVideoOnlyJs(true), null);
            return;
        }
        if (bgPlayEnabled && isMediaPlaying) {
            enterLowBandwidthAudioMode();
        } else if (!bgPlayEnabled) {
            webView.setKeepAliveInBackground(false);
            webView.evaluateJavascript(Scripts.PAUSE_JS, null);
            webView.onPause();
            PlaybackService.stop(this);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (isInPictureInPictureMode()) {
            webView.setKeepAliveInBackground(true);
            return;
        }
        if (bgPlayEnabled && isMediaPlaying) {
            enterLowBandwidthAudioMode();
        } else if (!bgPlayEnabled) {
            webView.evaluateJavascript(Scripts.PAUSE_JS, null);
            PlaybackService.stop(this);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        isForeground = true;
        enteringPip = false;
        if (autoRotateEnabled && orientationListener != null && orientationListener.canDetectOrientation()) {
            orientationListener.enable();
        }
        webView.onResume();
        // Keep WebView alive while media plays so upcoming PiP/lock never pauses on transition
        webView.setKeepAliveInBackground(isMediaPlaying && (pipEnabled || bgPlayEnabled));
        webView.evaluateJavascript(Scripts.setAudioOnlyModeJs(false), null);
        if (!isInPictureInPictureMode()) {
            webView.evaluateJavascript(Scripts.setPipVideoOnlyJs(false), null);
        }
        PlaybackService.stop(this);
        updatePipParams();
    }

    private void enterLowBandwidthAudioMode() {
        webView.setKeepAliveInBackground(true);
        webView.evaluateJavascript(Scripts.setPipVideoOnlyJs(false), null);
        webView.evaluateJavascript(Scripts.setAudioOnlyModeJs(true), null);
        PlaybackService.start(this, currentTitle, currentArtist, isMediaPlaying);
    }

    private boolean isScreenOff() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && !pm.isInteractive();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration newConfig) {
        super.onPictureInPictureModeChanged(inPip, newConfig);
        isInPip = inPip;
        enteringPip = false;
        if (inPip) {
            closeOverlayPages();
            topBar.setVisibility(View.GONE);
            bottomDock.setVisibility(View.GONE);
            lockOverlay.setVisibility(View.GONE);
            setWebViewMargins(0, 0);
            webView.setKeepAliveInBackground(true);
            webView.onResume();
            webView.evaluateJavascript(Scripts.setPipVideoOnlyJs(true), null);
        } else {
            webView.evaluateJavascript(Scripts.setPipVideoOnlyJs(false), null);
            if (!locked && customView == null) {
                applyStandardMargins();
                setChromeVisible(true);
            }
            if (!isForeground && bgPlayEnabled && isMediaPlaying) {
                enterLowBandwidthAudioMode();
            }
        }
    }

    // ───────────────────────────── Orientation & Playlists Logic ─────────────────────────────

    private void setupOrientationDetector() {
        orientationListener = new OrientationEventListener(this) {
            @Override
            public void onOrientationChanged(int degrees) {
                if (!autoRotateEnabled || degrees == ORIENTATION_UNKNOWN || locked || isInPip) return;
                int target;
                if (degrees >= 65 && degrees <= 115) {
                    target = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
                } else if (degrees >= 245 && degrees <= 295) {
                    target = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
                } else if (degrees <= 25 || degrees >= 335) {
                    target = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
                } else {
                    return;
                }
                if (target != pendingOrientation) {
                    pendingOrientation = target;
                    handler.removeCallbacks(applyOrientTask);
                    handler.postDelayed(applyOrientTask, 650);
                }
            }
        };
    }

    private boolean isWatchPage() {
        return lastVideoId != null && !lastVideoId.isEmpty();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (isInPip || locked || customView != null) return;
        if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE && isWatchPage()) {
            setChromeVisible(false);
            setWebViewMargins(0, 0);
            applyImmersive(true);
        } else {
            applyStandardMargins();
            setChromeVisible(true);
            applyImmersive(false);
        }
    }

    private void playPrevTrack() {
        if (activeQueue != null && activeQueueIndex > 0 && activeQueueIndex < activeQueue.size()) {
            activeQueueIndex--;
            PlaylistStore.Track t = activeQueue.get(activeQueueIndex);
            loadYouTubeUrl(t.url);
            showToast("Playing: " + t.title);
            return;
        }
        if (webView != null) webView.evaluateJavascript(Scripts.PREV_JS, null);
    }

    private void playNextTrack() {
        if (activeQueue != null && activeQueueIndex >= 0 && activeQueueIndex + 1 < activeQueue.size()) {
            activeQueueIndex++;
            PlaylistStore.Track t = activeQueue.get(activeQueueIndex);
            loadYouTubeUrl(t.url);
            showToast("Playing: " + t.title);
            return;
        }
        if (webView != null) webView.evaluateJavascript(Scripts.NEXT_JS, null);
    }

    private void showCreatePlaylistDialog() {
        final EditText input = new EditText(this);
        input.setHint("e.g. Favorites, Workout, Study");
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(Color.parseColor("#88A0B0C8"));
        input.setSingleLine(true);
        FrameLayout wrap = new FrameLayout(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(20), dp(8), dp(20), dp(4));
        wrap.addView(input, lp);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Create Local Playlist")
            .setView(wrap)
            .setPositiveButton("Create", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) {
                    String name = input.getText().toString().trim();
                    if (playlistStore.createPlaylist(name)) {
                        showToast("Created \"" + name + "\"");
                    } else {
                        showToast("Enter a unique name");
                    }
                    renderPlaylists();
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void showAddCurrentToPlaylistDialog() {
        final List<PlaylistStore.Playlist> lists = playlistStore.loadAll();
        if (lists.isEmpty()) {
            showCreatePlaylistDialog();
            return;
        }
        String[] names = new String[lists.size()];
        for (int i = 0; i < lists.size(); i++) {
            names[i] = lists.get(i).name + " (" + lists.get(i).tracks.size() + ")";
        }
        final PlaylistStore.Track track = new PlaylistStore.Track(
            lastVideoId, currentTitle, currentArtist,
            currentUrl != null && !currentUrl.isEmpty() ? currentUrl : "https://m.youtube.com/watch?v=" + lastVideoId);
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Save to Playlist")
            .setItems(names, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    boolean added = playlistStore.addTrack(which, track);
                    String pname = lists.get(which).name;
                    showToast(added ? "Saved to " + pname : "Already in " + pname);
                    renderPlaylists();
                }
            })
            .setNeutralButton("+ New", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int w) { showCreatePlaylistDialog(); }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void handleVideoUrl(String url) {
        if (!isAllowedYouTubeUrl(url)) return;
        currentUrl = url;
        String vid = extractVideoId(url);
        if (vid != null && !vid.equals(lastVideoId)) {
            lastVideoId = vid;
            SponsorBlockClient.fetchAsync(vid, new SponsorBlockClient.Callback() {
                @Override
                public void onSegments(final String id, final List<SponsorBlockClient.Segment> segments) {
                    if (!id.equals(lastVideoId) || segments.isEmpty()) return;
                    try {
                        final JSONArray arr = new JSONArray();
                        for (SponsorBlockClient.Segment s : segments) {
                            JSONObject o = new JSONObject();
                            o.put("start", s.start);
                            o.put("end", s.end);
                            o.put("category", s.category);
                            arr.put(o);
                        }
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                webView.evaluateJavascript(Scripts.setSegmentsJs(arr.toString()), null);
                                showToast(segments.size() + " SponsorBlock skip" + (segments.size() == 1 ? "" : "s") + " ready");
                            }
                        });
                    } catch (Exception ignored) {
                    }
                }
            });
        } else if (vid == null) {
            lastVideoId = "";
        }
    }

    private String extractVideoId(String url) {
        if (!isAllowedYouTubeUrl(url)) return null;
        try {
            Uri uri = Uri.parse(url);
            String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.US) : "";
            String path = uri.getPath() != null ? uri.getPath() : "";
            if ("youtu.be".equals(host)) {
                String seg = uri.getLastPathSegment();
                return (seg != null && seg.length() >= 6) ? seg : null;
            }
            if (path.startsWith("/watch")) return uri.getQueryParameter("v");
            if (path.startsWith("/shorts/")) return uri.getLastPathSegment();
        } catch (Exception ignored) {
        }
        return null;
    }

    private void showToast(final String msg) {
        handler.post(new Runnable() {
            @Override
            public void run() {
                toastView.setText(msg);
                toastView.setVisibility(View.VISIBLE);
                toastView.setAlpha(0f);
                toastView.setTranslationY(dp(10));
                toastView.animate().alpha(1f).translationY(0f).setDuration(170).start();
                handler.removeCallbacks(hideToastTask);
                handler.postDelayed(hideToastTask, 2300);
            }
        });
    }

    private void handleBack() {
        if (locked) {
            revealUnlockPill();
            return;
        }
        if (playlistsPage != null && playlistsPage.getVisibility() == View.VISIBLE) {
            if (openedPlaylistIndex >= 0) {
                openedPlaylistIndex = -1;
                renderPlaylists();
            } else {
                closeOverlayPages();
            }
            return;
        }
        if (settingsPage != null && settingsPage.getVisibility() == View.VISIBLE) {
            closeOverlayPages();
            return;
        }
        if (customView != null) {
            webView.getWebChromeClient().onHideCustomView();
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        if (bgPlayEnabled && isMediaPlaying) {
            moveTaskToBack(true);
            return;
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        handleBack();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (orientationListener != null) orientationListener.disable();
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
            } catch (Exception ignored) {
            }
            backCallback = null;
        }
        try {
            unregisterReceiver(pipReceiver);
        } catch (Exception ignored) {
        }
        PlaybackService.setControlListener(null);
        if (!bgPlayEnabled || !isMediaPlaying) {
            PlaybackService.stop(this);
        }
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    final class Bridge {
        @JavascriptInterface
        public void onUrl(final String url) {
            if (!pageIsYouTube || !isAllowedYouTubeUrl(url)) return;
            handler.post(new Runnable() {
                @Override
                public void run() { handleVideoUrl(url); }
            });
        }

        @JavascriptInterface
        public void onPlaybackState(final boolean playing, final String title, final String artist) {
            if (!pageIsYouTube) return;
            handler.post(new Runnable() {
                @Override
                public void run() {
                    isMediaPlaying = playing;
                    if (title != null && !title.trim().isEmpty()) {
                        currentTitle = title.trim();
                    }
                    if (artist != null && !artist.trim().isEmpty()) {
                        currentArtist = artist.trim();
                    }
                    if (webView != null) {
                        webView.setKeepAliveInBackground(isMediaPlaying && (pipEnabled || bgPlayEnabled));
                    }
                    updatePipParams();
                    if (PlaybackService.isRunning()) {
                        PlaybackService.update(MainActivity.this, currentTitle, currentArtist, isMediaPlaying);
                    }
                }
            });
        }

        @JavascriptInterface
        public void onToast(final String msg) {
            if (!pageIsYouTube || msg == null) return;
            showToast(msg.length() > 120 ? msg.substring(0, 120) : msg);
        }
    }
}
