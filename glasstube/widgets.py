"""Reusable, GPU-cheap claymorphic GTK4 + libadwaita widgets for GlassTube."""

from __future__ import annotations

import hashlib
from pathlib import Path
from typing import Callable, Optional

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
gi.require_version("Gdk", "4.0")
from gi.repository import Adw, Gdk, GLib, Gtk, Pango

from .youtube_api import VideoItem, download_thumbnail, run_async

# Solid matte M3 Expressive clay tones (zero gradients).
_AVATAR_COLORS = [
    "#d9534f",  # matte coral red
    "#3b7dd8",  # matte cobalt blue
    "#2e9b70",  # matte sage green
    "#d48236",  # matte amber clay
    "#7c66c7",  # matte iris purple
    "#2e8fa8",  # matte teal slate
]


def fade_in(widget: Gtk.Widget, duration_ms: int = 190, start_opacity: float = 0.0) -> None:
    """Cheap GPU opacity fade using Adw.TimedAnimation (no layout thrashing)."""
    widget.set_opacity(start_opacity)
    target = Adw.CallbackAnimationTarget.new(lambda val: widget.set_opacity(val))
    anim = Adw.TimedAnimation.new(widget, start_opacity, 1.0, duration_ms, target)
    anim.set_easing(Adw.Easing.EASE_OUT_CUBIC)
    anim.play()


def apply_avatar_style(lbl: Gtk.Label, name: str, large: bool = False) -> None:
    """Apply deterministic initial & solid matte clay color to an avatar label."""
    letter = (name.strip()[:1] or "Y").upper()
    lbl.set_label(letter)
    digest = int(hashlib.blake2b(name.encode("utf-8"), digest_size=2).hexdigest(), 16)
    color = _AVATAR_COLORS[digest % len(_AVATAR_COLORS)]
    cls = "channel-avatar-lg" if large else "channel-avatar"
    provider = Gtk.CssProvider()
    provider.load_from_string(
        f".{cls} {{ background-image: none; background-color: {color}; }}"
    )
    lbl.get_style_context().add_provider(provider, Gtk.STYLE_PROVIDER_PRIORITY_APPLICATION)


def make_channel_avatar(name: str, large: bool = False) -> Gtk.Label:
    """Generate a tactile circular avatar pill with a deterministic solid color."""
    cls = "channel-avatar-lg" if large else "channel-avatar"
    lbl = Gtk.Label()
    lbl.add_css_class(cls)
    lbl.set_valign(Gtk.Align.CENTER)
    lbl.set_halign(Gtk.Align.CENTER)
    apply_avatar_style(lbl, name, large=large)
    return lbl


def load_thumb_fade(pic: Gtk.Picture, url: str, video_id: str) -> None:
    """Fetch thumbnail asynchronously and fade it in smoothly once ready."""
    pic.set_opacity(0.0)

    def _apply(path: Optional[Path]) -> None:
        if pic.get_parent() is None:
            return
        if path and path.exists():
            try:
                pic.set_paintable(Gdk.Texture.new_from_filename(str(path)))
                fade_in(pic, duration_ms=220, start_opacity=0.0)
            except Exception:
                pass

    run_async(lambda: download_thumbnail(url, video_id), _apply)


class Thumb16x9(Gtk.Widget):
    """Exact full-bleed 16:9 HEIGHT_FOR_WIDTH container that never letterboxes."""

    def __init__(self) -> None:
        super().__init__()
        self.set_hexpand(True)
        self.set_halign(Gtk.Align.FILL)
        self.set_valign(Gtk.Align.FILL)
        self._child: Optional[Gtk.Widget] = None

    def set_child(self, child: Optional[Gtk.Widget]) -> None:
        if self._child is not None:
            self._child.unparent()
        self._child = child
        if child is not None:
            child.set_parent(self)

    def do_get_request_mode(self) -> Gtk.SizeRequestMode:
        return Gtk.SizeRequestMode.HEIGHT_FOR_WIDTH

    def do_measure(self, orientation: Gtk.Orientation, for_size: int) -> tuple[int, int, int, int]:
        if orientation == Gtk.Orientation.HORIZONTAL:
            return 220, 320, -1, -1
        w = for_size if for_size > 0 else 320
        h = max(124, int(round(w * 9.0 / 16.0)))
        return h, h, -1, -1

    def do_size_allocate(self, width: int, height: int, baseline: int) -> None:
        if self._child is not None and self._child.should_layout():
            self._child.allocate(width, height, baseline, None)

    def do_dispose(self) -> None:
        if self._child is not None:
            self._child.unparent()
            self._child = None
        Gtk.Widget.do_dispose(self)


def make_video_card(item: VideoItem, on_play: Callable[[VideoItem], None], animate_delay_ms: int = 0) -> Gtk.Widget:
    """Build a YouTube-style full-bleed 16:9 claymorphic video card."""
    btn = Gtk.Button()
    btn.add_css_class("glass-card")
    btn.set_hexpand(True)
    btn.set_halign(Gtk.Align.FILL)
    btn.set_valign(Gtk.Align.START)
    btn.set_cursor_from_name("pointer")
    btn.connect("clicked", lambda *_: on_play(item))

    box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10)
    box.set_hexpand(True)
    box.set_halign(Gtk.Align.FILL)
    btn.set_child(box)

    # Full-bleed 16:9 thumbnail frame — stretches edge-to-edge with zero side bars.
    overlay = Gtk.Overlay()
    overlay.add_css_class("thumb-frame")
    overlay.set_overflow(Gtk.Overflow.HIDDEN)
    overlay.set_hexpand(True)
    overlay.set_halign(Gtk.Align.FILL)

    thumb_box = Thumb16x9()
    pic = Gtk.Picture()
    pic.set_content_fit(Gtk.ContentFit.COVER)
    pic.set_can_shrink(True)
    pic.set_hexpand(True)
    pic.set_vexpand(True)
    pic.set_halign(Gtk.Align.FILL)
    pic.set_valign(Gtk.Align.FILL)
    thumb_box.set_child(pic)
    overlay.set_child(thumb_box)

    # Center hover play pill (fades & scales in via CSS transform/opacity)
    play_pill = Gtk.Box()
    play_pill.add_css_class("hover-play-pill")
    play_pill.set_halign(Gtk.Align.CENTER)
    play_pill.set_valign(Gtk.Align.CENTER)
    play_icon = Gtk.Image.new_from_icon_name("media-playback-start-symbolic")
    play_icon.set_pixel_size(20)
    play_icon.set_halign(Gtk.Align.CENTER)
    play_icon.set_valign(Gtk.Align.CENTER)
    play_icon.set_hexpand(True)
    play_pill.append(play_icon)
    overlay.add_overlay(play_pill)

    dur = Gtk.Label(label=item.duration_str)
    dur.add_css_class("duration-badge")
    dur.set_halign(Gtk.Align.END)
    dur.set_valign(Gtk.Align.END)
    dur.set_margin_end(8)
    dur.set_margin_bottom(8)
    overlay.add_overlay(dur)

    box.append(overlay)

    # Info row: avatar + 2-line title + channel/views
    info_row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
    info_row.set_hexpand(True)
    info_row.set_margin_start(2)
    info_row.set_margin_end(2)
    info_row.set_margin_bottom(2)

    avatar = make_channel_avatar(item.channel)
    avatar.set_valign(Gtk.Align.START)
    info_row.append(avatar)

    text_col = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=3)
    text_col.set_hexpand(True)
    title = Gtk.Label(label=item.title, xalign=0, wrap=True)
    title.add_css_class("card-title")
    title.set_lines(2)
    title.set_max_width_chars(24)
    title.set_wrap_mode(Pango.WrapMode.WORD_CHAR)
    title.set_ellipsize(Pango.EllipsizeMode.END)
    title.set_hexpand(True)
    text_col.append(title)

    meta_txt = item.channel if not item.views_str else f"{item.channel}  •  {item.views_str}"
    meta = Gtk.Label(label=meta_txt, xalign=0)
    meta.add_css_class("card-meta")
    meta.set_max_width_chars(26)
    meta.set_ellipsize(Pango.EllipsizeMode.END)
    text_col.append(meta)

    info_row.append(text_col)
    box.append(info_row)

    if item.thumbnail:
        load_thumb_fade(pic, item.thumbnail, item.video_id)

    if animate_delay_ms > 0:
        btn.set_opacity(0.0)
        GLib.timeout_add(animate_delay_ms, lambda: (fade_in(btn, 210), False)[1])
    elif animate_delay_ms == 0:
        fade_in(btn, 180)

    return btn


def make_queue_card(item: VideoItem, on_play: Callable[[VideoItem], None], animate_delay_ms: int = 0) -> Gtk.Widget:
    """Build a compact horizontal claymorphic Up Next card with smooth hover slide."""
    btn = Gtk.Button()
    btn.add_css_class("queue-card")
    btn.set_hexpand(True)
    btn.set_cursor_from_name("pointer")
    btn.connect("clicked", lambda *_: on_play(item))

    row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
    btn.set_child(row)

    overlay = Gtk.Overlay()
    overlay.add_css_class("thumb-frame")
    overlay.set_overflow(Gtk.Overflow.HIDDEN)
    overlay.set_size_request(132, 74)
    pic = Gtk.Picture()
    pic.set_content_fit(Gtk.ContentFit.COVER)
    pic.set_can_shrink(True)
    pic.set_size_request(132, 74)
    overlay.set_child(pic)

    dur = Gtk.Label(label=item.duration_str)
    dur.add_css_class("duration-badge")
    dur.set_halign(Gtk.Align.END)
    dur.set_valign(Gtk.Align.END)
    dur.set_margin_end(5)
    dur.set_margin_bottom(5)
    overlay.add_overlay(dur)
    row.append(overlay)

    meta = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=3)
    meta.set_hexpand(True)
    meta.set_valign(Gtk.Align.CENTER)
    lbl = Gtk.Label(label=item.title, xalign=0, wrap=True)
    lbl.add_css_class("card-title")
    lbl.set_lines(2)
    lbl.set_max_width_chars(20)
    lbl.set_ellipsize(Pango.EllipsizeMode.END)
    ch = Gtk.Label(label=item.channel, xalign=0)
    ch.add_css_class("card-meta")
    ch.set_ellipsize(Pango.EllipsizeMode.END)
    meta.append(lbl)
    meta.append(ch)
    if item.views_str:
        vw = Gtk.Label(label=item.views_str, xalign=0)
        vw.add_css_class("card-meta")
        meta.append(vw)
    row.append(meta)

    if item.thumbnail:
        load_thumb_fade(pic, item.thumbnail, item.video_id)

    if animate_delay_ms > 0:
        btn.set_opacity(0.0)
        GLib.timeout_add(animate_delay_ms, lambda: (fade_in(btn, 180), False)[1])
    return btn


def make_skeleton_card() -> Gtk.Widget:
    """Solid matte clay loading placeholder matching the 16:9 YouTube card grid."""
    card = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10)
    card.add_css_class("skeleton-card")
    card.set_hexpand(True)
    card.set_halign(Gtk.Align.FILL)
    card.set_valign(Gtk.Align.START)

    thumb_box = Thumb16x9()
    thumb = Gtk.Box()
    thumb.add_css_class("skeleton-thumb")
    thumb.set_hexpand(True)
    thumb.set_vexpand(True)
    thumb_box.set_child(thumb)
    card.append(thumb_box)

    info_row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
    info_row.set_margin_start(2)
    info_row.set_margin_end(2)
    info_row.set_margin_bottom(2)

    av = Gtk.Box()
    av.add_css_class("skeleton-avatar")
    av.set_valign(Gtk.Align.START)
    info_row.append(av)

    lines = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=6)
    lines.set_hexpand(True)
    lines.set_valign(Gtk.Align.CENTER)
    line1 = Gtk.Box()
    line1.add_css_class("skeleton-line")
    line1.set_margin_end(20)
    line2 = Gtk.Box()
    line2.add_css_class("skeleton-line-short")
    line2.set_margin_end(72)
    lines.append(line1)
    lines.append(line2)
    info_row.append(lines)

    card.append(info_row)
    return card


def make_shortcuts_popover() -> Gtk.Popover:
    """Crisp keyboard shortcuts guide popover."""
    pop = Gtk.Popover()
    pop.add_css_class("glass-popover")
    grid = Gtk.Grid(column_spacing=18, row_spacing=8)
    rows = [
        ("Space / K", "Play / Pause"),
        ("← / →", "Seek ±5s"),
        ("J / L", "Seek ±10s"),
        ("F", "Fullscreen"),
        ("'", "Lock / Unlock Fullscreen"),
        ("M", "Mute / Unmute"),
        ("Ctrl + F", "Search / Paste URL"),
        ("Esc", "Exit Fullscreen / Unfocus"),
    ]
    for i, (key, desc) in enumerate(rows):
        k_lbl = Gtk.Label(label=key, xalign=0.5)
        k_lbl.add_css_class("kbd-key")
        d_lbl = Gtk.Label(label=desc, xalign=0)
        d_lbl.add_css_class("card-meta")
        grid.attach(k_lbl, 0, i, 1, 1)
        grid.attach(d_lbl, 1, i, 1, 1)
    pop.set_child(grid)
    return pop
