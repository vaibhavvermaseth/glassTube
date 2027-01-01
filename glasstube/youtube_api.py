"""YouTube search, feed, stream extraction, SponsorBlock, and local library."""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable, Optional

import yt_dlp


DATA_DIR = Path.home() / ".local" / "share" / "glasstube"
CACHE_DIR = Path.home() / ".cache" / "glasstube" / "thumbs"
LIBRARY_FILE = DATA_DIR / "library.json"

NODE_PATH = shutil.which("node") or (
    str(Path.home() / ".local" / "node" / "bin" / "node")
    if (Path.home() / ".local" / "node" / "bin" / "node").exists()
    else None
)


def _is_http_url(url: Optional[str]) -> bool:
    if not url:
        return False
    parsed = urllib.parse.urlparse(url)
    return parsed.scheme in ("http", "https") and bool(parsed.netloc)


def _safe_thumb_name(video_id: str, url: str) -> str:
    cleaned = re.sub(r"[^A-Za-z0-9_-]", "", video_id or "")[:64]
    if cleaned:
        return f"{cleaned}.jpg"
    return f"{hashlib.sha256(url.encode('utf-8')).hexdigest()[:16]}.jpg"

def _has_fast_h264_decoder() -> bool:
    """Return True if GStreamer has hardware VA-API or FFmpeg avdec_h264."""
    try:
        import gi
        gi.require_version("Gst", "1.0")
        from gi.repository import Gst
        Gst.init(None)
        for factory in ("vah264dec", "vaapih264dec", "avdec_h264"):
            if Gst.ElementFactory.find(factory) is not None:
                return True
    except Exception:
        pass
    return False


_FAST_H264 = _has_fast_h264_decoder()

if _FAST_H264:
    # With VA-API (libva-intel-driver) or FFmpeg avdec_h264, H.264 is fastest.
    QUALITY_FORMATS = {
        "1080p": "bestvideo[height<=1080][vcodec^=avc1]+bestaudio[ext=m4a]/bestvideo[height<=1080][vcodec^=vp9]+bestaudio/best[height<=1080]",
        "1080p30": "bestvideo[height<=1080][fps<=30][vcodec^=avc1]+bestaudio[ext=m4a]/bestvideo[height<=720][vcodec^=avc1]+bestaudio[ext=m4a]/best[height<=1080]",
        "720p": "bestvideo[height<=720][vcodec^=avc1]+bestaudio[ext=m4a]/bestvideo[height<=720][vcodec^=vp9]+bestaudio/best[height<=720]",
        "480p": "bestvideo[height<=480][vcodec^=avc1]+bestaudio[ext=m4a]/bestvideo[height<=480]+bestaudio/best[height<=480]",
        "360p": "best[height<=360][vcodec^=avc1]/best[height<=360]",
    }
    CODEC_LABEL = "Ad-Free • H.264 HW"
else:
    # Stock Fedora uses slow single-threaded openh264dec for H.264, whereas
    # avdec_vp9 (multi-threaded FFmpeg) is ~2-6x faster and hits locked 60fps.
    QUALITY_FORMATS = {
        "1080p": "bestvideo[height<=1080][vcodec^=vp9]+bestaudio[acodec=opus]/bestvideo[height<=1080][vcodec^=vp9]+bestaudio/bestvideo[height<=1080][vcodec^=vp09]+bestaudio/bestvideo[height<=1080][vcodec^=av01]+bestaudio/best[height<=1080]",
        "1080p30": "bestvideo[height<=1080][fps<=30][vcodec^=vp9]+bestaudio[acodec=opus]/bestvideo[height<=1080][fps<=30][vcodec^=vp9]+bestaudio/bestvideo[height<=720][vcodec^=vp9]+bestaudio/best[height<=1080]",
        "720p": "bestvideo[height<=720][vcodec^=vp9]+bestaudio[acodec=opus]/bestvideo[height<=720][vcodec^=vp9]+bestaudio/bestvideo[height<=720][vcodec^=av01]+bestaudio/best[height<=720]",
        "480p": "bestvideo[height<=480][vcodec^=vp9]+bestaudio/bestvideo[height<=480]+bestaudio/best[height<=480]",
        "360p": "best[height<=360]/bestvideo[height<=360]+bestaudio",
    }
    CODEC_LABEL = "Ad-Free • VP9 GL"


@dataclass
class VideoItem:
    video_id: str
    title: str
    channel: str
    duration: int = 0
    view_count: int = 0
    thumbnail: str = ""
    url: str = ""
    channel_url: str = ""

    @property
    def watch_url(self) -> str:
        return self.url or f"https://www.youtube.com/watch?v={self.video_id}"

    @property
    def duration_str(self) -> str:
        if not self.duration:
            return "LIVE"
        m, s = divmod(int(self.duration), 60)
        h, m = divmod(m, 60)
        if h:
            return f"{h}:{m:02d}:{s:02d}"
        return f"{m}:{s:02d}"

    @property
    def views_str(self) -> str:
        v = self.view_count or 0
        if v >= 1_000_000:
            return f"{v / 1_000_000:.1f}M views"
        if v >= 1_000:
            return f"{v / 1_000:.1f}K views"
        if v > 0:
            return f"{v} views"
        return ""

    def to_dict(self) -> dict:
        return {
            "video_id": self.video_id,
            "title": self.title,
            "channel": self.channel,
            "duration": self.duration,
            "view_count": self.view_count,
            "thumbnail": self.thumbnail,
            "url": self.watch_url,
            "channel_url": self.channel_url,
        }

    @classmethod
    def from_dict(cls, d: dict) -> "VideoItem":
        return cls(
            video_id=d.get("video_id", ""),
            title=d.get("title", "Untitled"),
            channel=d.get("channel", "Unknown"),
            duration=int(d.get("duration") or 0),
            view_count=int(d.get("view_count") or 0),
            thumbnail=d.get("thumbnail", ""),
            url=d.get("url", ""),
            channel_url=d.get("channel_url", ""),
        )


@dataclass
class StreamInfo:
    video: VideoItem
    video_url: str
    audio_url: Optional[str] = None
    resolution: str = ""
    codec: str = ""
    description: str = ""
    chapters: list[dict] = field(default_factory=list)
    sponsor_segments: list[tuple[float, float, str]] = field(default_factory=list)
    video_headers: dict[str, str] = field(default_factory=dict)
    audio_headers: dict[str, str] = field(default_factory=dict)


def _base_ydl_opts() -> dict:
    opts: dict = {
        "quiet": True,
        "no_warnings": True,
        "noplaylist": True,
        "geo_bypass": True,
        "socket_timeout": 15,
    }
    if NODE_PATH:
        opts["js_runtimes"] = {"node": {"path": NODE_PATH}}
    return opts


def _pick_thumbnail(entry: dict) -> str:
    vid = entry.get("id", "")
    thumbs = entry.get("thumbnails") or []
    if thumbs:
        # Prefer medium/hq thumbnail (~320-480px) for fast UI rendering
        for t in thumbs:
            w = t.get("width") or 0
            if 300 <= w <= 640 and t.get("url"):
                return t["url"]
        if thumbs[-1].get("url"):
            return thumbs[-1]["url"]
    if entry.get("thumbnail"):
        return entry["thumbnail"]
    if vid:
        return f"https://i.ytimg.com/vi/{vid}/hqdefault.jpg"
    return ""


def _entry_to_video(entry: dict) -> Optional[VideoItem]:
    if not entry:
        return None
    vid = entry.get("id") or ""
    if not vid or len(vid) < 6:
        return None
    return VideoItem(
        video_id=vid,
        title=entry.get("title") or "Untitled",
        channel=entry.get("uploader") or entry.get("channel") or "YouTube",
        duration=int(entry.get("duration") or 0),
        view_count=int(entry.get("view_count") or 0),
        thumbnail=_pick_thumbnail(entry),
        url=entry.get("webpage_url") or f"https://www.youtube.com/watch?v={vid}",
        channel_url=entry.get("uploader_url") or entry.get("channel_url") or "",
    )


def search_videos(query: str, limit: int = 18) -> list[VideoItem]:
    opts = _base_ydl_opts()
    opts["extract_flat"] = True
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(f"ytsearch{limit}:{query}", download=False)
    items: list[VideoItem] = []
    for entry in (info or {}).get("entries") or []:
        item = _entry_to_video(entry)
        if item:
            items.append(item)
    return items


def fetch_feed(category: str = "Home") -> list[VideoItem]:
    queries = {
        "Home": "ytsearch18:trending technology science music documentary 2026",
        "Trending": "https://www.youtube.com/feed/trending",
        "Music": "ytsearch18:official music video 4k 2026",
        "Tech": "ytsearch18:linux programming hardware review 2026",
        "Gaming": "ytsearch18:gameplay trailer walkthrough 2026",
    }
    target = queries.get(category, queries["Home"])
    opts = _base_ydl_opts()
    opts["extract_flat"] = True
    opts["playlistend"] = 18
    try:
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(target, download=False)
        items: list[VideoItem] = []
        for entry in (info or {}).get("entries") or []:
            item = _entry_to_video(entry)
            if item:
                items.append(item)
        if items:
            return items
    except Exception:
        if category == "Trending":
            return search_videos("trending videos today", limit=18)
    return []


def fetch_sponsor_segments(video_id: str) -> list[tuple[float, float, str]]:
    cats = json.dumps(["sponsor", "selfpromo", "interaction", "intro", "outro"])
    url = f"https://sponsor.ajay.app/api/skipSegments?videoID={urllib.parse.quote(video_id)}&categories={urllib.parse.quote(cats)}"
    req = urllib.request.Request(url, headers={"User-Agent": "GlassTube/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=4) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        segments = []
        for seg in data:
            span = seg.get("segment")
            cat = seg.get("category", "sponsor")
            if isinstance(span, list) and len(span) == 2:
                segments.append((float(span[0]), float(span[1]), str(cat)))
        segments.sort(key=lambda x: x[0])
        return segments
    except Exception:
        return []


def extract_stream(video_url: str, quality: str = "1080p") -> StreamInfo:
    if not _is_http_url(video_url):
        raise ValueError("Only http/https video URLs are supported.")
    fmt = QUALITY_FORMATS.get(quality, QUALITY_FORMATS["1080p"])
    opts = _base_ydl_opts()
    opts["format"] = fmt
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(video_url, download=False)

    requested = info.get("requested_formats")
    if requested and len(requested) >= 2:
        v_fmt, a_fmt = requested[0], requested[1]
        v_url = v_fmt.get("url", "")
        a_url = a_fmt.get("url", "")
        v_headers = dict(v_fmt.get("http_headers") or info.get("http_headers") or {})
        a_headers = dict(a_fmt.get("http_headers") or info.get("http_headers") or {})
        res = f"{v_fmt.get('height', '?')}p"
        vcodec = (v_fmt.get("vcodec") or "").split(".")[0]
    else:
        v_url = info.get("url", "")
        a_url = None
        v_headers = dict(info.get("http_headers") or {})
        a_headers = {}
        res = f"{info.get('height', '?')}p"
        vcodec = (info.get('vcodec') or "").split(".")[0]

    if not _is_http_url(v_url) or (a_url and not _is_http_url(a_url)):
        raise ValueError("Extracted stream returned an unsupported URL scheme.")

    item = _entry_to_video(info) or VideoItem(
        video_id=info.get("id", ""),
        title=info.get("title", "Video"),
        channel=info.get("uploader") or "YouTube",
        duration=int(info.get("duration") or 0),
        view_count=int(info.get("view_count") or 0),
        thumbnail=_pick_thumbnail(info),
        url=info.get("webpage_url") or video_url,
    )

    chapters = []
    for ch in info.get("chapters") or []:
        chapters.append({
            "title": ch.get("title", "Chapter"),
            "start": float(ch.get("start_time") or 0),
            "end": float(ch.get("end_time") or 0),
        })

    sponsors = fetch_sponsor_segments(item.video_id) if item.video_id else []
    return StreamInfo(
        video=item,
        video_url=v_url,
        audio_url=a_url,
        resolution=res,
        codec=vcodec,
        description=info.get("description") or "",
        chapters=chapters,
        sponsor_segments=sponsors,
        video_headers=v_headers,
        audio_headers=a_headers,
    )


def download_thumbnail(url: str, video_id: str) -> Optional[Path]:
    if not _is_http_url(url):
        return None
    CACHE_DIR.mkdir(parents=True, exist_ok=True)
    target = (CACHE_DIR / _safe_thumb_name(video_id, url)).resolve()
    if target.parent != CACHE_DIR.resolve():
        return None
    if target.exists() and target.stat().st_size > 500:
        return target
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
        with urllib.request.urlopen(req, timeout=8) as resp:
            data = resp.read()
        if data:
            target.write_bytes(data)
            return target
    except Exception:
        return None
    return None


class LocalLibrary:
    """Thread-safe local JSON store for history, saved videos, and subscriptions."""

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.data = {"history": [], "saved": [], "subscriptions": [], "quality": "1080p", "sponsorblock": True}
        self.load()

    def load(self) -> None:
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        if LIBRARY_FILE.exists():
            try:
                loaded = json.loads(LIBRARY_FILE.read_text(encoding="utf-8"))
                self.data.update(loaded)
            except Exception:
                pass

    def save(self) -> None:
        DATA_DIR.mkdir(parents=True, exist_ok=True)
        with self._lock:
            LIBRARY_FILE.write_text(json.dumps(self.data, indent=2), encoding="utf-8")

    def add_history(self, item: VideoItem) -> None:
        with self._lock:
            hist = [x for x in self.data["history"] if x.get("video_id") != item.video_id]
            entry = item.to_dict()
            entry["watched_at"] = int(time.time())
            hist.insert(0, entry)
            self.data["history"] = hist[:80]
        self.save()

    def toggle_saved(self, item: VideoItem) -> bool:
        with self._lock:
            saved = self.data["saved"]
            exists = any(x.get("video_id") == item.video_id for x in saved)
            if exists:
                self.data["saved"] = [x for x in saved if x.get("video_id") != item.video_id]
                result = False
            else:
                saved.insert(0, item.to_dict())
                result = True
        self.save()
        return result

    def is_saved(self, video_id: str) -> bool:
        return any(x.get("video_id") == video_id for x in self.data["saved"])

    def toggle_subscription(self, channel: str, channel_url: str = "") -> bool:
        with self._lock:
            subs = self.data["subscriptions"]
            exists = any(x.get("channel") == channel for x in subs)
            if exists:
                self.data["subscriptions"] = [x for x in subs if x.get("channel") != channel]
                result = False
            else:
                subs.insert(0, {"channel": channel, "channel_url": channel_url})
                result = True
        self.save()
        return result

    def is_subscribed(self, channel: str) -> bool:
        return any(x.get("channel") == channel for x in self.data["subscriptions"])


EXECUTOR = ThreadPoolExecutor(max_workers=4, thread_name_prefix="glasstube-io")


def run_async(fn: Callable, on_success: Callable, on_error: Optional[Callable] = None) -> None:
    from gi.repository import GLib

    def _worker() -> None:
        try:
            res = fn()
            GLib.idle_add(on_success, res)
        except Exception as exc:
            if on_error:
                GLib.idle_add(on_error, exc)

    EXECUTOR.submit(_worker)
