package com.glasstube.app;

/** Injected CSS/JS for Liquid Glass theme, ad-skip, SponsorBlock, non-pausing PiP, and low-data audio mode. */
final class Scripts {
    private Scripts() {}

    static final String LIQUID_GLASS_AND_ADBLOCK_JS =
        "(function(){"
        + "if(window.__gtInjected) return; window.__gtInjected=true;"
        + "var style=document.createElement('style');"
        + "style.id='glasstube-theme';"
        + "style.textContent=`"
        + "html,body,ytm-app{background:#171a21 !important;color:#f2f5fa !important;overflow-x:hidden !important;max-width:100vw !important;}"
        + "ytm-mobile-topbar-renderer,.mobile-topbar-header{background:#1e222b !important;border-bottom:1px solid rgba(255,255,255,0.06) !important;}"
        + "ytm-pivot-bar-renderer{display:none !important;}"
        + "ytm-promoted-sparkles-web-renderer,ytm-promoted-video-renderer,ytm-ad-slot-renderer,"
        + "ytm-companion-ad-renderer,ytm-in-feed-ad-layout-renderer,ytm-banner-promo-renderer,"
        + "ytm-mealbar-promo-renderer,ytm-statement-banner-renderer,.ad-showing .ytp-ad-overlay-container,"
        + ".ytp-ad-module,.ytp-ad-image-overlay,.video-ads,ytm-engagement-panel-section-list-renderer[target-id='engagement-panel-ads'],"
        + "ytm-upsell-dialog-renderer,tp-yt-paper-dialog ytm-upsell-dialog-renderer{display:none !important;visibility:hidden !important;height:0 !important;max-height:0 !important;overflow:hidden !important;}"
        + "ytm-chip-cloud-chip-renderer .chip-container{background:#262c38 !important;border:1.5px solid rgba(255,255,255,0.08) !important;border-radius:999px !important;color:#eef2fa !important;box-shadow:inset 2px 2px 4px rgba(255,255,255,0.06),inset -2px -2px 5px rgba(0,0,0,0.30) !important;}"
        + "ytm-chip-cloud-chip-renderer[selected] .chip-container{background:#f1f3f7 !important;border-color:#ffffff !important;color:#161920 !important;font-weight:700 !important;}"
        + ".media-item-thumbnail-container,ytm-thumbnail-cover,img.yt-core-image{border-radius:14px !important;}"
        + "html.gt-pip,html.gt-pip body{overflow:hidden !important;background:#000 !important;}"
        + "html.gt-pip video{position:fixed !important;inset:0 !important;top:0 !important;left:0 !important;width:100vw !important;height:100vh !important;max-width:none !important;max-height:none !important;z-index:2147483647 !important;background:#000 !important;object-fit:contain !important;visibility:visible !important;opacity:1 !important;}"
        + "html.gt-pip ytm-mobile-topbar-renderer,html.gt-pip ytm-item-section-renderer,html.gt-pip .slim-video-metadata-header,html.gt-pip .player-controls-content{display:none !important;}"
        + "`;"
        + "document.documentElement.appendChild(style);"
        + "window.__gtSegments=[]; window.__gtSkipped={}; window.__gtSpeed=1.0; window.__gtSB=true;"
        + "window.__gtAudioOnly=false; window.__gtInPip=false; window.__gtWantPlaying=false; window.__gtLastState='';"
        // Block visibility/blur auto-pause during BOTH background audio AND Picture-in-Picture!
        + "try{"
        + "  Object.defineProperty(document,'hidden',{configurable:true,get:function(){return false;}});"
        + "  Object.defineProperty(document,'webkitHidden',{configurable:true,get:function(){return false;}});"
        + "  Object.defineProperty(document,'visibilityState',{configurable:true,get:function(){return 'visible';}});"
        + "  var blockVis=function(e){if(window.__gtAudioOnly||window.__gtInPip){e.stopImmediatePropagation();}};"
        + "  window.addEventListener('visibilitychange',blockVis,true);"
        + "  document.addEventListener('visibilitychange',blockVis,true);"
        + "  document.addEventListener('webkitvisibilitychange',blockVis,true);"
        + "  window.addEventListener('pagehide',blockVis,true);"
        + "  window.addEventListener('blur',blockVis,true);"
        + "}catch(e){}"
        + "function reportState(){"
        + "  var v=document.querySelector('video');"
        + "  var playing=!!(v&&!v.paused&&!v.ended);"
        + "  if(playing){window.__gtWantPlaying=true;}"
        + "  var tEl=document.querySelector('.slim-video-information-title,.ytp-title-link,h2.slim-video-metadata-title,.reel-player-header-title');"
        + "  var aEl=document.querySelector('.slim-owner-channel-name,.ytm-channel-name,.slim-owner-icon-and-title .yt-core-attributed-string');"
        + "  var title=(tEl&&tEl.textContent?tEl.textContent.trim():document.title.replace(/\\s*-\\s*YouTube$/i,'')).slice(0,80);"
        + "  var artist=(aEl&&aEl.textContent?aEl.textContent.trim():'GlassTube').slice(0,50);"
        + "  var key=(playing?'1':'0')+'|'+title+'|'+artist;"
        + "  if(key!==window.__gtLastState){"
        + "    window.__gtLastState=key;"
        + "    if(window.GlassTube&&window.GlassTube.onPlaybackState){window.GlassTube.onPlaybackState(playing,title,artist);}"
        + "  }"
        + "}"
        + "function killAds(){"
        + "  var p=document.querySelector('.html5-video-player');"
        + "  var v=document.querySelector('video');"
        + "  var skip=document.querySelector('.ytp-ad-skip-button,.ytp-ad-skip-button-modern,.ytp-skip-ad-button,.videoAdUiSkipButton');"
        + "  if(skip){try{skip.click();}catch(e){}}"
        + "  var isAd=(p&&(p.classList.contains('ad-showing')||p.classList.contains('ad-interrupting')))||document.querySelector('.ad-showing,.ytp-ad-player-overlay');"
        + "  if(isAd&&v){"
        + "    v.muted=true; v.playbackRate=16;"
        + "    if(isFinite(v.duration)&&v.duration>0){try{v.currentTime=v.duration;}catch(e){}}"
        + "    window.__gtWasAd=true;"
        + "  }else if(v&&window.__gtWasAd){"
        + "    v.muted=false; v.playbackRate=window.__gtSpeed; window.__gtWasAd=false;"
        + "  }"
        + "  if(v&&(window.__gtAudioOnly||window.__gtInPip)&&window.__gtWantPlaying&&v.paused&&!v.ended){"
        + "    try{v.play();}catch(e){}"
        + "  }"
        + "  if(v&&window.__gtSB&&window.__gtSegments.length>0&&!isAd){"
        + "    var t=v.currentTime;"
        + "    for(var i=0;i<window.__gtSegments.length;i++){"
        + "      var s=window.__gtSegments[i]; var key=s.start+'-'+s.end;"
        + "      if(t>=s.start&&t<s.end-0.4&&!window.__gtSkipped[key]){"
        + "        window.__gtSkipped[key]=true; v.currentTime=s.end;"
        + "        if(window.GlassTube&&window.GlassTube.onToast){window.GlassTube.onToast('Skipped '+s.category+' (+'+Math.round(s.end-s.start)+'s)');}"
        + "        break;"
        + "      }"
        + "    }"
        + "  }"
        + "}"
        + "var lastUrl=location.href;"
        + "function watchUrl(){"
        + "  if(location.href!==lastUrl){"
        + "    lastUrl=location.href; window.__gtSegments=[]; window.__gtSkipped={};"
        + "    if(window.GlassTube&&window.GlassTube.onUrl){window.GlassTube.onUrl(location.href);}"
        + "  }"
        + "}"
        + "setInterval(function(){killAds(); watchUrl(); reportState();},320);"
        + "if(window.GlassTube&&window.GlassTube.onUrl){window.GlassTube.onUrl(location.href);}"
        + "reportState();"
        + "})();";

    static String setAudioOnlyModeJs(boolean enable) {
        if (enable) {
            return "(function(){"
                + "window.__gtAudioOnly=true;"
                + "var v=document.querySelector('video');"
                + "if(v){window.__gtWantPlaying=window.__gtWantPlaying||(!v.paused&&!v.ended); v.style.visibility='hidden'; v.style.opacity='0';}"
                + "var mp=document.getElementById('movie_player')||document.querySelector('.html5-video-player');"
                + "if(mp){try{if(mp.setPlaybackQualityRange){mp.setPlaybackQualityRange('tiny','tiny');}if(mp.setPlaybackQuality){mp.setPlaybackQuality('tiny');}}catch(e){}}"
                + "var keep=function(){var vv=document.querySelector('video');if(vv&&window.__gtWantPlaying&&vv.paused&&!vv.ended){try{vv.play();}catch(e){}}};"
                + "keep(); setTimeout(keep,150); setTimeout(keep,450);"
                + "})();";
        }
        return "(function(){"
            + "window.__gtAudioOnly=false;"
            + "var v=document.querySelector('video');"
            + "if(v){v.style.visibility=''; v.style.opacity='';}"
            + "var mp=document.getElementById('movie_player')||document.querySelector('.html5-video-player');"
            + "if(mp){try{if(mp.setPlaybackQualityRange){mp.setPlaybackQualityRange('medium','hd1080');}if(mp.setPlaybackQuality){mp.setPlaybackQuality('auto');}}catch(e){}}"
            + "})();";
    }

    static String setPipVideoOnlyJs(boolean enable) {
        if (enable) {
            return "(function(){"
                + "window.__gtInPip=true;"
                + "window.__gtAudioOnly=false;"
                + "document.documentElement.classList.add('gt-pip');"
                + "var v=document.querySelector('video');"
                + "if(v){v.style.visibility='visible';v.style.opacity='1';window.__gtWantPlaying=true;}"
                + "var kick=function(){var vv=document.querySelector('video');if(vv&&window.__gtWantPlaying&&vv.paused&&!vv.ended){try{vv.play();}catch(e){}}};"
                + "kick(); setTimeout(kick,120); setTimeout(kick,350); setTimeout(kick,700);"
                + "})();";
        }
        return "(function(){"
            + "window.__gtInPip=false;"
            + "document.documentElement.classList.remove('gt-pip');"
            + "})();";
    }

    static final String PAUSE_JS =
        "(function(){window.__gtWantPlaying=false;var v=document.querySelector('video');if(v){try{v.pause();}catch(e){}}})();";

    static final String TOGGLE_PLAY_JS =
        "(function(){var v=document.querySelector('video');if(v){if(v.paused){window.__gtWantPlaying=true;v.play();}else{window.__gtWantPlaying=false;v.pause();}}})();";

    static final String PREV_JS =
        "(function(){"
        + "var v=document.querySelector('video');"
        + "if(v&&v.currentTime>4){v.currentTime=0;return;}"
        + "var btn=document.querySelector('.ytp-prev-button,button[aria-label*=\"Previous\"],a[aria-label*=\"Previous\"]');"
        + "if(btn){btn.click();return;}"
        + "if(history.length>1){history.back();}else if(v){v.currentTime=0;}"
        + "})();";

    static final String NEXT_JS =
        "(function(){"
        + "var btn=document.querySelector('.ytp-next-button,button[aria-label*=\"Next video\"],button[aria-label*=\"Next\"],a[aria-label*=\"Next\"]');"
        + "if(btn){btn.click();return;}"
        + "var nextLink=document.querySelector('ytm-video-with-context-renderer a.media-item-thumbnail-container,ytm-compact-video-renderer a');"
        + "if(nextLink&&nextLink.href){location.href=nextLink.href;return;}"
        + "var v=document.querySelector('video');if(v&&isFinite(v.duration)){v.currentTime=Math.min(v.duration,v.currentTime+15);}"
        + "})();";

    static String setSegmentsJs(String jsonArray) {
        return "window.__gtSegments=" + jsonArray + "; window.__gtSkipped={};";
    }

    static String setSpeedJs(double rate) {
        return "window.__gtSpeed=" + rate + ";var v=document.querySelector('video');if(v&&!window.__gtWasAd){v.playbackRate=" + rate + ";}";
    }

    static String setSponsorBlockJs(boolean enabled) {
        return "window.__gtSB=" + (enabled ? "true" : "false") + ";";
    }

    static final String FOCUS_SEARCH_JS =
        "(function(){var b=document.querySelector('button[aria-label*=\"Search\"],.icon-button.topbar-menu-button-avatar-button,ytm-searchbox button');if(b){b.click();}else{location.href='https://m.youtube.com/results?search_query=';}})();";
}
