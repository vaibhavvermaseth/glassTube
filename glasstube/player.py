"""Native GStreamer 1.0 dual-stream GPU-accelerated video player for GTK4."""

from __future__ import annotations

import os
import time
from pathlib import Path
from typing import Callable, Optional

if Path("/usr/lib64/dri/i965_drv_video.so").exists():
    os.environ.setdefault("LIBVA_DRIVER_NAME", "i965")

import gi

gi.require_version("Gst", "1.0")
gi.require_version("Gdk", "4.0")
from gi.repository import Gdk, Gst

Gst.init(None)


class GstVideoPlayer:
    """Zero-CPU-color-convert GStreamer pipeline (glsinkbin -> gtk4paintablesink)."""

    def __init__(self) -> None:
        self.pipeline: Optional[Gst.Pipeline] = None
        self.video_sink: Optional[Gst.Element] = Gst.ElementFactory.make("gtk4paintablesink", "gtk4sink")
        self.gl_bin: Optional[Gst.Element] = None
        self.volume_el: Optional[Gst.Element] = None
        self._rate: float = 1.0
        self._is_playing: bool = False
        self._buffering_paused: bool = False
        self._duration_sec: float = 0.0
        self._volume: float = 1.0
        self._muted: bool = False
        self._pending_seek_target: Optional[float] = None
        self._pending_seek_until: float = 0.0
        self._on_eos: Optional[Callable[[], None]] = None
        self._on_error: Optional[Callable[[str], None]] = None
        self._on_buffering: Optional[Callable[[int], None]] = None
        self._on_state: Optional[Callable[[bool], None]] = None

    @property
    def paintable(self) -> Optional[Gdk.Paintable]:
        if self.video_sink is None:
            return None
        return self.video_sink.get_property("paintable")

    def set_callbacks(
        self,
        on_eos: Optional[Callable[[], None]] = None,
        on_error: Optional[Callable[[str], None]] = None,
        on_buffering: Optional[Callable[[int], None]] = None,
        on_state: Optional[Callable[[bool], None]] = None,
    ) -> None:
        self._on_eos = on_eos
        self._on_error = on_error
        self._on_buffering = on_buffering
        self._on_state = on_state

    def stop(self) -> None:
        if self.pipeline is not None:
            bus = self.pipeline.get_bus()
            if bus is not None:
                bus.remove_signal_watch()
            self.pipeline.set_state(Gst.State.NULL)
            self.pipeline = None
        self.gl_bin = None
        self.volume_el = None
        self._is_playing = False
        self._buffering_paused = False
        self._duration_sec = 0.0
        self._pending_seek_target = None
        self._pending_seek_until = 0.0

    @staticmethod
    def _configure_http_source(_bin: Gst.Element, elem: Gst.Element, headers: dict[str, str]) -> None:
        if not headers:
            return
        try:
            ua = headers.get("User-Agent")
            if ua and elem.find_property("user-agent") is not None:
                elem.set_property("user-agent", ua)
            if elem.find_property("extra-headers") is not None:
                extra = Gst.Structure.new_empty("extra-headers")
                has_extra = False
                for k, v in headers.items():
                    if k.lower() in ("user-agent", "host", "range", "connection", "content-length"):
                        continue
                    extra.set_value(k, str(v))
                    has_extra = True
                if has_extra:
                    elem.set_property("extra-headers", extra)
        except Exception:
            pass

    def load(
        self,
        video_url: str,
        audio_url: Optional[str] = None,
        video_headers: Optional[dict[str, str]] = None,
        audio_headers: Optional[dict[str, str]] = None,
    ) -> None:
        if not video_url.startswith(("http://", "https://")):
            raise ValueError("Unsupported video stream scheme.")
        if audio_url is not None and not audio_url.startswith(("http://", "https://")):
            raise ValueError("Unsupported audio stream scheme.")
        self.stop()
        pipe = Gst.Pipeline.new("glasstube-player")
        self.pipeline = pipe

        # Fresh sink per load avoids stale GL state across video switches.
        self.video_sink = Gst.ElementFactory.make("gtk4paintablesink", "gtk4sink")

        # Generous non-stuttering video queue feeding GPU glsinkbin (zero CPU convert/scale).
        v_queue = Gst.ElementFactory.make("queue", "vqueue")
        v_queue.set_property("max-size-buffers", 0)
        v_queue.set_property("max-size-bytes", 0)
        v_queue.set_property("max-size-time", 5 * Gst.SECOND)
        pipe.add(v_queue)

        gl_bin = Gst.ElementFactory.make("glsinkbin", "glbin")
        if gl_bin is not None:
            gl_bin.set_property("sink", self.video_sink)
            self.gl_bin = gl_bin
            pipe.add(gl_bin)
            v_queue.link(gl_bin)
        else:
            v_conv = Gst.ElementFactory.make("videoconvert", "vconv")
            v_scale = Gst.ElementFactory.make("videoscale", "vscale")
            for el in (v_conv, v_scale, self.video_sink):
                pipe.add(el)
            v_queue.link(v_conv)
            v_conv.link(v_scale)
            v_scale.link(self.video_sink)

        # Audio branch
        a_queue = Gst.ElementFactory.make("queue", "aqueue")
        a_queue.set_property("max-size-buffers", 0)
        a_queue.set_property("max-size-bytes", 0)
        a_queue.set_property("max-size-time", 5 * Gst.SECOND)
        a_conv = Gst.ElementFactory.make("audioconvert", "aconv")
        a_res = Gst.ElementFactory.make("audioresample", "aresample")
        vol = Gst.ElementFactory.make("volume", "volume")
        vol.set_property("volume", self._volume)
        vol.set_property("mute", self._muted)
        a_sink = Gst.ElementFactory.make("autoaudiosink", "asink")
        self.volume_el = vol

        for el in (a_queue, a_conv, a_res, vol, a_sink):
            pipe.add(el)
        a_queue.link(a_conv)
        a_conv.link(a_res)
        a_res.link(vol)
        vol.link(a_sink)

        v_src = Gst.ElementFactory.make("uridecodebin", "vsrc")
        v_src.set_property("uri", video_url)
        v_src.set_property("buffer-duration", 2 * Gst.SECOND)
        # RAM ring buffer enables random-access range seeking in qtdemux for YouTube fMP4 streams
        # without writing video files to disk.
        v_src.set_property("ring-buffer-max-size", 16 * 1024 * 1024)
        if video_headers:
            v_src.connect("source-setup", self._configure_http_source, video_headers)
        pipe.add(v_src)

        if audio_url:
            v_src.connect("pad-added", self._on_pad_added, v_queue, None)
            a_src = Gst.ElementFactory.make("uridecodebin", "asrc")
            a_src.set_property("uri", audio_url)
            a_src.set_property("buffer-duration", 2 * Gst.SECOND)
            a_src.set_property("ring-buffer-max-size", 8 * 1024 * 1024)
            if audio_headers:
                a_src.connect("source-setup", self._configure_http_source, audio_headers)
            pipe.add(a_src)
            a_src.connect("pad-added", self._on_pad_added, None, a_queue)
        else:
            v_src.connect("pad-added", self._on_pad_added, v_queue, a_queue)

        bus = pipe.get_bus()
        bus.add_signal_watch()
        bus.connect("message", self._on_bus_message)

        self._rate = 1.0
        self._is_playing = True
        self._buffering_paused = False
        pipe.set_state(Gst.State.PLAYING)
        if self._on_state:
            self._on_state(True)

    @staticmethod
    def _on_pad_added(_src: Gst.Element, pad: Gst.Pad, v_queue: Optional[Gst.Element], a_queue: Optional[Gst.Element]) -> None:
        caps = pad.get_current_caps() or pad.query_caps(None)
        if not caps or caps.is_empty():
            return
        name = caps.get_structure(0).get_name()
        if name.startswith("video/") and v_queue is not None:
            sink_pad = v_queue.get_static_pad("sink")
            if sink_pad and not sink_pad.is_linked():
                pad.link(sink_pad)
        elif name.startswith("audio/") and a_queue is not None:
            sink_pad = a_queue.get_static_pad("sink")
            if sink_pad and not sink_pad.is_linked():
                pad.link(sink_pad)

    def _on_bus_message(self, _bus: Gst.Bus, msg: Gst.Message) -> None:
        mtype = msg.type
        if mtype == Gst.MessageType.EOS:
            self._is_playing = False
            if self._on_state:
                self._on_state(False)
            if self._on_eos:
                self._on_eos()
        elif mtype == Gst.MessageType.ERROR:
            err, _dbg = msg.parse_error()
            self._is_playing = False
            if self._on_state:
                self._on_state(False)
            if self._on_error:
                self._on_error(err.message if err else "Playback error")
        elif mtype == Gst.MessageType.BUFFERING:
            percent = msg.parse_buffering()
            if self.pipeline:
                # Hysteresis avoids stutter loops from micro-dips below 100%.
                if percent < 15 and not self._buffering_paused:
                    self._buffering_paused = True
                    self.pipeline.set_state(Gst.State.PAUSED)
                elif percent >= 90 and self._buffering_paused:
                    self._buffering_paused = False
                    if self._is_playing:
                        self.pipeline.set_state(Gst.State.PLAYING)
            if self._on_buffering:
                self._on_buffering(percent)

    def toggle_play(self) -> bool:
        if not self.pipeline:
            return False
        if self._is_playing:
            self.pipeline.set_state(Gst.State.PAUSED)
            self._is_playing = False
        else:
            self._buffering_paused = False
            self.pipeline.set_state(Gst.State.PLAYING)
            self._is_playing = True
        if self._on_state:
            self._on_state(self._is_playing)
        return self._is_playing

    def set_playing(self, play: bool) -> None:
        if not self.pipeline:
            return
        self._is_playing = play
        if play:
            self._buffering_paused = False
        self.pipeline.set_state(Gst.State.PLAYING if play else Gst.State.PAUSED)
        if self._on_state:
            self._on_state(self._is_playing)

    def get_position(self) -> float:
        if not self.pipeline:
            return 0.0
        ok, pos = self.pipeline.query_position(Gst.Format.TIME)
        return (pos / Gst.SECOND) if ok and pos >= 0 else 0.0

    def get_duration(self) -> float:
        if not self.pipeline:
            return 0.0
        ok, dur = self.pipeline.query_duration(Gst.Format.TIME)
        if ok and dur > 0:
            self._duration_sec = dur / Gst.SECOND
        return self._duration_sec

    def is_seek_pending(self) -> bool:
        if self._pending_seek_target is None:
            return False
        if time.monotonic() >= self._pending_seek_until:
            self._pending_seek_target = None
            return False
        pos = self.get_position()
        if abs(pos - self._pending_seek_target) < 1.5:
            self._pending_seek_target = None
            return False
        return True

    def get_seek_base_position(self) -> float:
        if self.is_seek_pending() and self._pending_seek_target is not None:
            return self._pending_seek_target
        return self.get_position()

    def seek(self, seconds: float) -> bool:
        if not self.pipeline:
            return False
        dur = self.get_duration()
        target = max(0.0, seconds)
        if dur > 0:
            target = min(target, max(0.0, dur - 0.5))
        pos_ns = int(target * Gst.SECOND)
        self._pending_seek_target = target
        self._pending_seek_until = time.monotonic() + 2.5
        ok = self.pipeline.seek(
            self._rate,
            Gst.Format.TIME,
            Gst.SeekFlags.FLUSH | Gst.SeekFlags.ACCURATE,
            Gst.SeekType.SET,
            pos_ns,
            Gst.SeekType.NONE,
            -1,
        )
        if not ok:
            ok = self.pipeline.seek(
                self._rate,
                Gst.Format.TIME,
                Gst.SeekFlags.FLUSH | Gst.SeekFlags.KEY_UNIT,
                Gst.SeekType.SET,
                pos_ns,
                Gst.SeekType.NONE,
                -1,
            )
        if not ok:
            self._pending_seek_target = None
            self._pending_seek_until = 0.0
        return ok

    def set_rate(self, rate: float) -> bool:
        if not self.pipeline:
            return False
        self._rate = rate
        pos = self.get_seek_base_position()
        pos_ns = int(max(0.0, pos) * Gst.SECOND)
        return self.pipeline.seek(
            rate,
            Gst.Format.TIME,
            Gst.SeekFlags.FLUSH | Gst.SeekFlags.ACCURATE,
            Gst.SeekType.SET,
            pos_ns,
            Gst.SeekType.NONE,
            -1,
        )

    def set_volume(self, vol: float) -> None:
        self._volume = max(0.0, min(1.5, vol))
        if self.volume_el:
            self.volume_el.set_property("volume", self._volume)

    def set_mute(self, muted: bool) -> None:
        self._muted = muted
        if self.volume_el:
            self.volume_el.set_property("mute", muted)
