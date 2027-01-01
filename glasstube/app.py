"""GlassTube GTK4 + libadwaita Professional Liquid Glass YouTube Application."""

from __future__ import annotations

import shutil
import subprocess
import time
from pathlib import Path
from typing import Optional

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")
gi.require_version("Gdk", "4.0")
from gi.repository import Adw, Gdk, GLib, Gtk

from .player import GstVideoPlayer
from .widgets import (
    apply_avatar_style,
    fade_in,
    make_channel_avatar,
    make_queue_card,
    make_shortcuts_popover,
    make_skeleton_card,
    make_video_card,
)
from .youtube_api import (
    CODEC_LABEL,
    LocalLibrary,
    StreamInfo,
    VideoItem,
    extract_stream,
    fetch_feed,
    run_async,
    search_videos,
)

APP_ID = "com.glasstube.App"
CSS_PATH = Path(__file__).parent / "style.css"
QUALITIES = ["1080p", "1080p30", "720p", "480p", "360p"]
SPEEDS = [0.5, 0.75, 1.0, 1.25, 1.5, 2.0]


def _fmt_time(sec: float) -> str:
    sec = max(0, int(sec))
    m, s = divmod(sec, 60)
    h, m = divmod(m, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"


def _centered_icon(icon_name: str, size: int = 16) -> Gtk.Image:
    img = Gtk.Image.new_from_icon_name(icon_name)
    img.set_pixel_size(size)
    img.set_valign(Gtk.Align.CENTER)
    img.set_halign(Gtk.Align.CENTER)
    return img


class GlassTubeWindow(Adw.ApplicationWindow):
    def __init__(self, app: Adw.Application) -> None:
        super().__init__(application=app, title="GlassTube")
        self.set_default_size(1260, 780)
        self.set_size_request(760, 520)
        self.add_css_class("glasstube-window")

        self.library = LocalLibrary()
        self.player = GstVideoPlayer()
        self.current_stream: Optional[StreamInfo] = None
        self.current_queue: list[VideoItem] = []
        self.current_nav: str = "Home"
        self.is_fullscreen: bool = False
        self._hud_hide_id: int = 0
        self._toast_hide_id: int = 0
        self._pulse_id: int = 0
        self._vol_hide_id: int = 0
        self._seek_commit_id: int = 0
        self._seek_drag_until: float = 0.0
        self._updating_seek_ui: bool = False
        self._desc_expanded: bool = False
        self._load_token: int = 0
        self._controls_locked: bool = False
        self._skipped_segments: set[tuple[float, float]] = set()
        self._muted: bool = False

        self.player.set_callbacks(
            on_eos=lambda: GLib.idle_add(self._on_eos),
            on_error=lambda err: GLib.idle_add(self._on_player_error, err),
            on_buffering=lambda pct: GLib.idle_add(self._on_buffering, pct),
            on_state=lambda playing: GLib.idle_add(self._on_play_state, playing),
        )

        self._build_ui()
        self._bind_shortcuts()
        self.connect("close-request", self._on_close)
        GLib.timeout_add(300, self._tick_playback)

        self._load_nav("Home")

    # ───────────────────────────── UI Construction ─────────────────────────────

    def _build_ui(self) -> None:
        root_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=0)
        self.set_content(root_box)

        # HeaderBar
        self.header = Adw.HeaderBar()
        self.header.add_css_class("glass-header")
        root_box.append(self.header)

        # Animated Back Button
        self.back_revealer = Gtk.Revealer()
        self.back_revealer.set_transition_type(Gtk.RevealerTransitionType.SLIDE_RIGHT)
        self.back_revealer.set_transition_duration(180)
        self.back_btn = Gtk.Button()
        self.back_btn.set_child(_centered_icon("go-previous-symbolic", 15))
        self.back_btn.add_css_class("glass-icon-circle")
        self.back_btn.set_tooltip_text("Back to Browse (Esc)")
        self.back_btn.connect("clicked", lambda *_: self._show_browse())
        self.back_revealer.set_child(self.back_btn)
        self.header.pack_start(self.back_revealer)

        # Brand Mark + Title
        brand_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
        brand_box.set_margin_start(4)
        brand_box.set_valign(Gtk.Align.CENTER)
        mark = Gtk.Label(label="▶")
        mark.add_css_class("brand-mark")
        mark.set_valign(Gtk.Align.CENTER)
        brand = Gtk.Label(label="GlassTube")
        brand.add_css_class("brand-title")
        brand.set_valign(Gtk.Align.CENTER)
        brand_box.append(mark)
        brand_box.append(brand)
        self.header.pack_start(brand_box)

        # Centered Glass Search Pill
        search_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        search_box.add_css_class("glass-search-box")
        search_box.set_size_request(400, -1)
        search_box.set_valign(Gtk.Align.CENTER)
        search_box.append(_centered_icon("system-search-symbolic", 15))
        self.search_entry = Gtk.Entry()
        self.search_entry.set_placeholder_text("Search YouTube or paste URL...")
        self.search_entry.add_css_class("glass-search-entry")
        self.search_entry.set_hexpand(True)
        self.search_entry.connect("activate", self._on_search)
        self.search_entry.connect("changed", self._on_search_changed)
        self.search_entry.connect("icon-press", lambda e, *_: e.set_text(""))
        search_box.append(self.search_entry)
        self.header.set_title_widget(search_box)

        # Right Header Controls: Shortcuts ?, Quality Dropdown, Ad-Free HW Badge
        help_btn = Gtk.MenuButton()
        help_btn.set_child(_centered_icon("help-about-symbolic", 15))
        help_btn.add_css_class("glass-icon-circle")
        help_btn.set_valign(Gtk.Align.CENTER)
        help_btn.set_tooltip_text("Keyboard Shortcuts")
        help_btn.set_popover(make_shortcuts_popover())
        self.header.pack_end(help_btn)

        ad_badge = Gtk.Label(label=CODEC_LABEL)
        ad_badge.add_css_class("adfree-badge")
        ad_badge.set_valign(Gtk.Align.CENTER)
        self.header.pack_end(ad_badge)

        qualities = Gtk.StringList.new(QUALITIES)
        self.quality_dd = Gtk.DropDown(model=qualities)
        self.quality_dd.add_css_class("glass-dropdown")
        self.quality_dd.set_valign(Gtk.Align.CENTER)
        self.quality_dd.set_tooltip_text("Preferred video quality")
        saved_q = self.library.data.get("quality", "1080p")
        q_idx = QUALITIES.index(saved_q) if saved_q in QUALITIES else 0
        self.quality_dd.set_selected(q_idx)
        self.quality_dd.connect("notify::selected", self._on_quality_changed)
        self.header.pack_end(self.quality_dd)

        # Slim animated loading progress bar
        self.load_bar = Gtk.ProgressBar()
        self.load_bar.add_css_class("glass-progress")
        self.load_bar.set_visible(False)
        root_box.append(self.load_bar)

        # Main Body: Animated Sidebar + View Stack
        self.body_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=0)
        self.body_box.set_vexpand(True)
        root_box.append(self.body_box)

        self._build_sidebar()

        self.main_stack = Gtk.Stack()
        self.main_stack.set_transition_type(Gtk.StackTransitionType.SLIDE_LEFT_RIGHT)
        self.main_stack.set_transition_duration(210)
        self.main_stack.set_hexpand(True)
        self.main_stack.set_vexpand(True)
        self.body_box.append(self.main_stack)

        self._build_browse_page()
        self._build_watch_page()

    def _build_sidebar(self) -> None:
        self.sidebar_revealer = Gtk.Revealer()
        self.sidebar_revealer.set_transition_type(Gtk.RevealerTransitionType.SLIDE_RIGHT)
        self.sidebar_revealer.set_transition_duration(200)
        self.sidebar_revealer.set_hexpand(False)
        self.sidebar_revealer.set_halign(Gtk.Align.START)
        self.sidebar_revealer.set_reveal_child(True)
        self.body_box.append(self.sidebar_revealer)

        self.sidebar = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        self.sidebar.add_css_class("glass-sidebar")
        self.sidebar.set_hexpand(False)
        self.sidebar.set_size_request(212, -1)
        self.sidebar_revealer.set_child(self.sidebar)

        self.nav_buttons: dict[str, Gtk.Button] = {}

        def add_section(title: str, items: list[tuple[str, str]]) -> None:
            sec = Gtk.Label(label=title, xalign=0)
            sec.add_css_class("sidebar-section-label")
            self.sidebar.append(sec)
            for name, icon in items:
                btn = Gtk.Button()
                btn.add_css_class("glass-nav-btn")
                btn.set_cursor_from_name("pointer")
                row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
                dot = Gtk.Box()
                dot.add_css_class("nav-dot")
                dot.set_valign(Gtk.Align.CENTER)
                row.append(dot)
                row.append(_centered_icon(icon, 16))
                lbl = Gtk.Label(label=name, xalign=0)
                lbl.set_valign(Gtk.Align.CENTER)
                row.append(lbl)
                btn.set_child(row)
                btn.connect("clicked", lambda _b, n=name: self._load_nav(n))
                self.sidebar.append(btn)
                self.nav_buttons[name] = btn

        add_section("DISCOVER", [
            ("Home", "go-home-symbolic"),
            ("Trending", "starred-symbolic"),
            ("Music", "audio-x-generic-symbolic"),
            ("Tech", "computer-symbolic"),
            ("Gaming", "input-gaming-symbolic"),
        ])
        add_section("LIBRARY", [
            ("Subscriptions", "emblem-favorite-symbolic"),
            ("Saved", "bookmark-new-symbolic"),
            ("History", "document-open-recent-symbolic"),
        ])

        self.sidebar.append(Gtk.Box(vexpand=True))

        sb_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
        sb_box.add_css_class("glass-panel-compact")
        sb_col = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=1)
        sb_col.set_hexpand(True)
        sb_lbl = Gtk.Label(label="SponsorBlock", xalign=0)
        sb_lbl.add_css_class("card-title")
        sb_sub = Gtk.Label(label="Auto-skip sponsors", xalign=0)
        sb_sub.add_css_class("card-meta")
        sb_col.append(sb_lbl)
        sb_col.append(sb_sub)
        self.sb_switch = Gtk.Switch()
        self.sb_switch.set_valign(Gtk.Align.CENTER)
        self.sb_switch.set_active(bool(self.library.data.get("sponsorblock", True)))
        self.sb_switch.connect("state-set", self._on_sponsorblock_toggled)
        sb_box.append(sb_col)
        sb_box.append(self.sb_switch)
        self.sidebar.append(sb_box)

    def _build_browse_page(self) -> None:
        browse_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=14)
        browse_box.set_margin_top(18)
        browse_box.set_margin_bottom(12)
        browse_box.set_margin_start(22)
        browse_box.set_margin_end(22)

        # Heading + Refresh
        top_row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=12)
        title_col = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        title_col.set_hexpand(True)
        self.browse_title = Gtk.Label(label="Home", xalign=0)
        self.browse_title.add_css_class("browse-heading")
        self.browse_sub = Gtk.Label(label="Curated ad-free streams ready for instant playback", xalign=0)
        self.browse_sub.add_css_class("browse-sub")
        title_col.append(self.browse_title)
        title_col.append(self.browse_sub)
        top_row.append(title_col)

        refresh_btn = Gtk.Button()
        refresh_btn.set_child(_centered_icon("view-refresh-symbolic", 15))
        refresh_btn.add_css_class("glass-icon-circle")
        refresh_btn.set_valign(Gtk.Align.CENTER)
        refresh_btn.set_tooltip_text("Refresh feed")
        refresh_btn.connect("clicked", lambda *_: self._load_nav(self.current_nav))
        top_row.append(refresh_btn)
        browse_box.append(top_row)

        # Quick Category Chips
        self.chip_bar = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
        self.chip_buttons: dict[str, Gtk.Button] = {}
        for cat in ("Home", "Trending", "Music", "Tech", "Gaming"):
            chip = Gtk.Button(label=cat)
            chip.add_css_class("glass-pill")
            chip.set_cursor_from_name("pointer")
            chip.connect("clicked", lambda _b, c=cat: self._load_nav(c))
            self.chip_bar.append(chip)
            self.chip_buttons[cat] = chip
        browse_box.append(self.chip_bar)

        scroll = Gtk.ScrolledWindow()
        scroll.set_vexpand(True)
        scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)

        self.flow = Gtk.FlowBox()
        self.flow.set_valign(Gtk.Align.START)
        self.flow.set_halign(Gtk.Align.FILL)
        self.flow.set_hexpand(True)
        self.flow.set_homogeneous(True)
        self.flow.set_max_children_per_line(3)
        self.flow.set_min_children_per_line(3)
        self.flow.set_column_spacing(10)
        self.flow.set_row_spacing(14)
        self.flow.set_selection_mode(Gtk.SelectionMode.NONE)
        self.flow.set_margin_bottom(28)
        scroll.set_child(self.flow)
        browse_box.append(scroll)
        self.connect("notify::default-width", self._update_grid_columns)
        self.connect("notify::maximized", self._update_grid_columns)
        self.connect("notify::fullscreened", self._update_grid_columns)
        GLib.timeout_add(250, self._update_grid_columns)

        self.main_stack.add_named(browse_box, "browse")

    def _update_grid_columns(self, *_args) -> bool:
        w = self.get_width() or self.get_default_size()[0] or 1260
        cols = 4 if w >= 1580 else (3 if w >= 980 else 2)
        if self.flow.get_max_children_per_line() != cols:
            self.flow.set_min_children_per_line(cols)
            self.flow.set_max_children_per_line(cols)
        return False

    def _build_watch_page(self) -> None:
        self.watch_scroll = Gtk.ScrolledWindow()
        self.watch_scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)

        self.watch_root = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=18)
        self.watch_root.set_margin_top(14)
        self.watch_root.set_margin_bottom(22)
        self.watch_root.set_margin_start(18)
        self.watch_root.set_margin_end(18)
        self.watch_scroll.set_child(self.watch_root)

        # Left Column: Video Stage + Metadata
        left_col = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=14)
        left_col.set_hexpand(True)
        self.watch_root.append(left_col)

        self.video_overlay = Gtk.Overlay()
        self.video_overlay.add_css_class("video-stage")
        self.video_overlay.set_overflow(Gtk.Overflow.HIDDEN)
        self.video_overlay.set_size_request(-1, 490)
        self.video_overlay.set_hexpand(True)
        self.video_overlay.set_vexpand(False)
        left_col.append(self.video_overlay)

        self.picture = Gtk.Picture()
        self.picture.set_paintable(self.player.paintable)
        self.picture.set_content_fit(Gtk.ContentFit.CONTAIN)
        self.picture.set_hexpand(True)
        self.picture.set_vexpand(True)

        if hasattr(Gtk, "GraphicsOffload"):
            self.video_overlay.set_child(Gtk.GraphicsOffload.new(self.picture))
        else:
            self.video_overlay.set_child(self.picture)

        motion = Gtk.EventControllerMotion()
        motion.connect("motion", lambda *_: self._show_hud())
        motion.connect("leave", lambda *_: self._schedule_hud_hide(450))
        self.video_overlay.add_controller(motion)

        click = Gtk.GestureClick()
        click.connect("released", self._on_video_clicked)
        self.picture.add_controller(click)

        # Top Floating HUD Bar (auto-hides with controls; shown on hover in fullscreen)
        self.top_hud_revealer = Gtk.Revealer()
        self.top_hud_revealer.set_transition_type(Gtk.RevealerTransitionType.SLIDE_DOWN)
        self.top_hud_revealer.set_transition_duration(180)
        self.top_hud_revealer.set_valign(Gtk.Align.START)
        self.top_hud_revealer.set_reveal_child(False)

        top_hud = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
        top_hud.add_css_class("glass-hud-top")
        fs_back = Gtk.Button()
        fs_back.set_child(_centered_icon("go-previous-symbolic", 15))
        fs_back.add_css_class("glass-hud-btn")
        fs_back.add_css_class("glass-hud-circle")
        fs_back.connect("clicked", lambda *_: self._toggle_fullscreen() if self.is_fullscreen else self._show_browse())
        self.hud_title_lbl = Gtk.Label(label="", xalign=0, hexpand=True)
        self.hud_title_lbl.add_css_class("card-title")
        self.hud_title_lbl.set_ellipsize(3)
        top_hud.append(fs_back)
        top_hud.append(self.hud_title_lbl)
        self.top_hud_revealer.set_child(top_hud)
        self.video_overlay.add_overlay(self.top_hud_revealer)

        # Animated Toast Pill (top-right inside video)
        self.toast_revealer = Gtk.Revealer()
        self.toast_revealer.set_transition_type(Gtk.RevealerTransitionType.SLIDE_DOWN)
        self.toast_revealer.set_transition_duration(170)
        self.toast_revealer.set_halign(Gtk.Align.END)
        self.toast_revealer.set_valign(Gtk.Align.START)
        self.toast_revealer.set_margin_top(14)
        self.toast_revealer.set_margin_end(14)
        self.toast_lbl = Gtk.Label(label="")
        self.toast_lbl.add_css_class("glass-toast")
        self.toast_revealer.set_child(self.toast_lbl)
        self.video_overlay.add_overlay(self.toast_revealer)

        # Center Loading Spinner
        self.video_spinner = Gtk.Spinner()
        self.video_spinner.set_size_request(46, 46)
        self.video_spinner.set_halign(Gtk.Align.CENTER)
        self.video_spinner.set_valign(Gtk.Align.CENTER)
        self.video_overlay.add_overlay(self.video_spinner)

        # Bottom Auto-Hiding Liquid Glass HUD inside Gtk.Revealer (hidden when video starts)
        self.hud_revealer = Gtk.Revealer()
        self.hud_revealer.set_transition_type(Gtk.RevealerTransitionType.SLIDE_UP)
        self.hud_revealer.set_transition_duration(190)
        self.hud_revealer.set_valign(Gtk.Align.END)
        self.hud_revealer.set_reveal_child(False)

        hud_box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=8)
        hud_box.add_css_class("glass-hud")
        self.hud_revealer.set_child(hud_box)
        self.video_overlay.add_overlay(self.hud_revealer)

        seek_row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
        self.time_cur = Gtk.Label(label="0:00")
        self.time_cur.add_css_class("time-label")
        self.seek_scale = Gtk.Scale.new_with_range(Gtk.Orientation.HORIZONTAL, 0, 100, 1)
        self.seek_scale.add_css_class("glass-scale")
        self.seek_scale.set_draw_value(False)
        self.seek_scale.set_hexpand(True)
        self.seek_scale.set_can_focus(False)
        self.seek_scale.set_cursor_from_name("pointer")
        self.seek_scale.connect("value-changed", self._on_seek_value_changed)
        self.time_tot = Gtk.Label(label="0:00")
        self.time_tot.add_css_class("time-label")
        seek_row.append(self.time_cur)
        seek_row.append(self.seek_scale)
        seek_row.append(self.time_tot)
        hud_box.append(seek_row)

        ctrl_row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
        ctrl_row.set_valign(Gtk.Align.CENTER)

        self.play_btn = Gtk.Button()
        self.play_btn.set_child(_centered_icon("media-playback-pause-symbolic", 16))
        self.play_btn.add_css_class("glass-hud-btn")
        self.play_btn.add_css_class("glass-hud-play")
        self.play_btn.set_valign(Gtk.Align.CENTER)
        self.play_btn.connect("clicked", lambda *_: self.player.toggle_play())

        rew_btn = Gtk.Button()
        rew_btn.set_child(_centered_icon("media-seek-backward-symbolic", 15))
        rew_btn.add_css_class("glass-hud-btn")
        rew_btn.add_css_class("glass-hud-circle")
        rew_btn.set_valign(Gtk.Align.CENTER)
        rew_btn.set_tooltip_text("Back 10s (J)")
        rew_btn.connect("clicked", lambda *_: self._seek_rel(-10))

        fwd_btn = Gtk.Button()
        fwd_btn.set_child(_centered_icon("media-seek-forward-symbolic", 15))
        fwd_btn.add_css_class("glass-hud-btn")
        fwd_btn.add_css_class("glass-hud-circle")
        fwd_btn.set_valign(Gtk.Align.CENTER)
        fwd_btn.set_tooltip_text("Forward 10s (L)")
        fwd_btn.connect("clicked", lambda *_: self._seek_rel(10))

        # Hover-revealing Volume Control
        vol_wrap = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        vol_wrap.set_valign(Gtk.Align.CENTER)
        vol_hover = Gtk.EventControllerMotion()
        vol_hover.connect("enter", lambda *_: self._set_vol_revealed(True))
        vol_hover.connect("leave", lambda *_: self._schedule_vol_hide())
        vol_wrap.add_controller(vol_hover)

        self.mute_btn = Gtk.Button()
        self.mute_btn.set_child(_centered_icon("audio-volume-high-symbolic", 15))
        self.mute_btn.add_css_class("glass-hud-btn")
        self.mute_btn.add_css_class("glass-hud-circle")
        self.mute_btn.set_valign(Gtk.Align.CENTER)
        self.mute_btn.connect("clicked", lambda *_: self._toggle_mute())
        vol_wrap.append(self.mute_btn)

        self.vol_revealer = Gtk.Revealer()
        self.vol_revealer.set_transition_type(Gtk.RevealerTransitionType.SLIDE_RIGHT)
        self.vol_revealer.set_transition_duration(150)
        self.vol_revealer.set_valign(Gtk.Align.CENTER)
        self.vol_scale = Gtk.Scale.new_with_range(Gtk.Orientation.HORIZONTAL, 0.0, 1.2, 0.05)
        self.vol_scale.add_css_class("glass-scale")
        self.vol_scale.add_css_class("glass-vol")
        self.vol_scale.set_value(1.0)
        self.vol_scale.set_draw_value(False)
        self.vol_scale.set_can_focus(False)
        self.vol_scale.set_size_request(82, -1)
        self.vol_scale.connect("value-changed", lambda s: self.player.set_volume(s.get_value()))
        self.vol_revealer.set_child(self.vol_scale)
        vol_wrap.append(self.vol_revealer)

        self.stream_badge = Gtk.Label(label="")
        self.stream_badge.add_css_class("hud-codec-badge")
        self.stream_badge.set_hexpand(True)
        self.stream_badge.set_halign(Gtk.Align.END)
        self.stream_badge.set_valign(Gtk.Align.CENTER)

        # Speed Popover MenuButton
        self.speed_btn = Gtk.MenuButton(label="1.0x")
        self.speed_btn.add_css_class("glass-hud-btn")
        self.speed_btn.add_css_class("glass-hud-pill")
        self.speed_btn.set_valign(Gtk.Align.CENTER)
        self.speed_btn.set_popover(self._build_speed_popover())

        self.fs_btn = Gtk.Button()
        self.fs_btn.set_child(_centered_icon("view-fullscreen-symbolic", 15))
        self.fs_btn.add_css_class("glass-hud-btn")
        self.fs_btn.add_css_class("glass-hud-circle")
        self.fs_btn.set_valign(Gtk.Align.CENTER)
        self.fs_btn.connect("clicked", lambda *_: self._toggle_fullscreen())

        for w in (self.play_btn, rew_btn, fwd_btn, vol_wrap, self.stream_badge, self.speed_btn):
            ctrl_row.append(w)

        if shutil.which("mpv"):
            mpv_btn = Gtk.Button(label="mpv")
            mpv_btn.add_css_class("glass-hud-btn")
            mpv_btn.add_css_class("glass-hud-pill")
            mpv_btn.set_valign(Gtk.Align.CENTER)
            mpv_btn.set_tooltip_text("Open in external mpv (VA-API)")
            mpv_btn.connect("clicked", lambda *_: self._open_external_mpv())
            ctrl_row.append(mpv_btn)

        ctrl_row.append(self.fs_btn)
        hud_box.append(ctrl_row)

        # Metadata Panel
        self.meta_panel = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12)
        self.meta_panel.add_css_class("glass-panel")
        left_col.append(self.meta_panel)

        self.watch_title = Gtk.Label(label="", xalign=0, wrap=True)
        self.watch_title.add_css_class("title-2")
        self.meta_panel.append(self.watch_title)

        action_row = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=10)
        self.watch_avatar = make_channel_avatar("Y", large=True)
        action_row.append(self.watch_avatar)

        ch_col = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
        ch_col.set_hexpand(True)
        self.watch_channel = Gtk.Label(label="", xalign=0)
        self.watch_channel.add_css_class("title-4")
        self.watch_views = Gtk.Label(label="", xalign=0)
        self.watch_views.add_css_class("card-meta")
        ch_col.append(self.watch_channel)
        ch_col.append(self.watch_views)
        action_row.append(ch_col)

        self.sb_count_badge = Gtk.Label(label="")
        self.sb_count_badge.add_css_class("sponsor-badge")
        self.sb_count_badge.set_visible(False)
        self.sb_count_badge.set_valign(Gtk.Align.CENTER)
        action_row.append(self.sb_count_badge)

        self.sub_btn = Gtk.Button(label="Subscribe")
        self.sub_btn.add_css_class("glass-pill")
        self.sub_btn.add_css_class("subscribe-cta")
        self.sub_btn.set_cursor_from_name("pointer")
        self.sub_btn.connect("clicked", lambda *_: self._toggle_sub())
        self.save_btn = Gtk.Button(label="Save")
        self.save_btn.add_css_class("glass-pill")
        self.save_btn.set_cursor_from_name("pointer")
        self.save_btn.connect("clicked", lambda *_: self._toggle_save())
        copy_btn = Gtk.Button(label="Copy Link")
        copy_btn.add_css_class("glass-pill")
        copy_btn.set_cursor_from_name("pointer")
        copy_btn.connect("clicked", lambda *_: self._copy_link())
        action_row.append(self.sub_btn)
        action_row.append(self.save_btn)
        action_row.append(copy_btn)
        self.meta_panel.append(action_row)

        # Clickable Chapters Strip
        self.chapters_scroll = Gtk.ScrolledWindow()
        self.chapters_scroll.set_policy(Gtk.PolicyType.AUTOMATIC, Gtk.PolicyType.NEVER)
        self.chapters_scroll.set_visible(False)
        self.chapters_box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=8)
        self.chapters_scroll.set_child(self.chapters_box)
        self.meta_panel.append(self.chapters_scroll)

        # Expandable Description with smooth Revealer
        self.watch_desc_preview = Gtk.Label(label="", xalign=0, wrap=True)
        self.watch_desc_preview.add_css_class("card-meta")
        self.watch_desc_preview.set_lines(2)
        self.watch_desc_preview.set_ellipsize(3)
        self.meta_panel.append(self.watch_desc_preview)

        self.desc_revealer = Gtk.Revealer()
        self.desc_revealer.set_transition_type(Gtk.RevealerTransitionType.SLIDE_DOWN)
        self.desc_revealer.set_transition_duration(190)
        self.watch_desc_full = Gtk.Label(label="", xalign=0, wrap=True)
        self.watch_desc_full.add_css_class("card-meta")
        self.watch_desc_full.set_selectable(True)
        self.desc_revealer.set_child(self.watch_desc_full)
        self.meta_panel.append(self.desc_revealer)

        self.desc_toggle_btn = Gtk.Button(label="Show more")
        self.desc_toggle_btn.add_css_class("glass-pill")
        self.desc_toggle_btn.set_halign(Gtk.Align.START)
        self.desc_toggle_btn.connect("clicked", lambda *_: self._toggle_desc())
        self.desc_toggle_btn.set_visible(False)
        self.meta_panel.append(self.desc_toggle_btn)

        # Right Column: Up Next Queue
        self.queue_col = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=10)
        self.queue_col.set_size_request(332, -1)
        self.watch_root.append(self.queue_col)

        q_title = Gtk.Label(label="Up Next", xalign=0)
        q_title.add_css_class("title-4")
        self.queue_col.append(q_title)

        self.queue_list = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=9)
        self.queue_col.append(self.queue_list)

        self.main_stack.add_named(self.watch_scroll, "watch")

    def _build_speed_popover(self) -> Gtk.Popover:
        pop = Gtk.Popover()
        pop.add_css_class("glass-popover")
        box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=4)
        for rate in SPEEDS:
            b = Gtk.Button(label=f"{rate}x")
            b.add_css_class("glass-pill")
            b.connect("clicked", lambda _btn, r=rate, p=pop: self._set_speed(r, p))
            box.append(b)
        pop.set_child(box)
        return pop

    # ───────────────────────────── Shortcuts ─────────────────────────────

    def _bind_shortcuts(self) -> None:
        ctrl = Gtk.EventControllerKey()
        ctrl.set_propagation_phase(Gtk.PropagationPhase.CAPTURE)
        ctrl.connect("key-pressed", self._on_key_pressed)
        self.add_controller(ctrl)

    def _on_key_pressed(self, _ctrl, keyval: int, _keycode: int, state: Gdk.ModifierType) -> bool:
        focus = self.get_focus()
        if isinstance(focus, Gtk.Text) or focus is self.search_entry:
            if keyval == Gdk.KEY_Escape:
                self.set_focus(None)
                return True
            return False

        if (state & Gdk.ModifierType.CONTROL_MASK) and keyval == Gdk.KEY_f:
            if self._controls_locked:
                return True
            self.search_entry.grab_focus()
            return True

        if self.main_stack.get_visible_child_name() != "watch":
            return False

        if keyval == Gdk.KEY_apostrophe:
            self._toggle_controls_lock()
            return True

        if self._controls_locked:
            return True

        if keyval in (Gdk.KEY_space, Gdk.KEY_k, Gdk.KEY_K):
            self.player.toggle_play()
            self._show_hud()
            return True
        if keyval in (Gdk.KEY_f, Gdk.KEY_F):
            self._toggle_fullscreen()
            return True
        if keyval == Gdk.KEY_Escape:
            if self.is_fullscreen:
                self._toggle_fullscreen()
            else:
                self._show_browse()
            return True
        if keyval in (Gdk.KEY_m, Gdk.KEY_M):
            self._toggle_mute()
            return True
        if keyval == Gdk.KEY_Left:
            self._seek_rel(-5)
            return True
        if keyval == Gdk.KEY_Right:
            self._seek_rel(5)
            return True
        if keyval in (Gdk.KEY_j, Gdk.KEY_J):
            self._seek_rel(-10)
            return True
        if keyval in (Gdk.KEY_l, Gdk.KEY_L):
            self._seek_rel(10)
            return True
        return False

    # ───────────────────────────── Loading Indicators ─────────────────────────────

    def _set_loading(self, active: bool) -> None:
        self.load_bar.set_visible(active)
        if active and not self._pulse_id:
            self._pulse_id = GLib.timeout_add(90, self._pulse_bar)
        elif not active and self._pulse_id:
            GLib.source_remove(self._pulse_id)
            self._pulse_id = 0

    def _pulse_bar(self) -> bool:
        self.load_bar.pulse()
        return True

    def _show_skeletons(self, count: int = 9) -> None:
        self._clear_flow()
        for _ in range(count):
            self.flow.append(make_skeleton_card())

    def _clear_flow(self) -> None:
        child = self.flow.get_first_child()
        while child is not None:
            nxt = child.get_next_sibling()
            self.flow.remove(child)
            child = nxt

    # ───────────────────────────── Browse / Navigation ─────────────────────────────

    def _set_active_nav(self, name: str) -> None:
        for k, btn in self.nav_buttons.items():
            if k == name:
                btn.add_css_class("active")
            else:
                btn.remove_css_class("active")
        for k, chip in self.chip_buttons.items():
            if k == name:
                chip.add_css_class("active")
            else:
                chip.remove_css_class("active")

    def _load_nav(self, name: str) -> None:
        self.current_nav = name
        self._set_active_nav(name)
        self._show_browse()
        self.browse_title.set_label(name)
        subtitles = {
            "Home": "Curated ad-free streams ready for instant playback",
            "Trending": "Popular videos right now — zero ads, hardware-decoded",
            "Music": "Official videos, sessions, and playlists",
            "Tech": "Linux, programming, reviews, and deep dives",
            "Gaming": "Gameplay, trailers, and walkthroughs",
            "Subscriptions": "Latest uploads from your local followed channels",
            "Saved": "Videos bookmarked locally on this laptop",
            "History": "Recently watched videos stored privately on-device",
        }
        self.browse_sub.set_label(subtitles.get(name, ""))

        if name == "History":
            items = [VideoItem.from_dict(x) for x in self.library.data.get("history", [])]
            self._populate_grid(items)
            return
        if name == "Saved":
            items = [VideoItem.from_dict(x) for x in self.library.data.get("saved", [])]
            self._populate_grid(items)
            return
        if name == "Subscriptions":
            subs = self.library.data.get("subscriptions", [])
            if not subs:
                self._populate_grid([])
                return
            query = " OR ".join(s["channel"] for s in subs[:5])
            self._show_skeletons(9)
            self._set_loading(True)
            run_async(lambda: search_videos(query, limit=18), self._on_feed_loaded, self._on_feed_error)
            return

        self._show_skeletons(9)
        self._set_loading(True)
        run_async(lambda: fetch_feed(name), self._on_feed_loaded, self._on_feed_error)

    def _on_search_changed(self, entry: Gtk.Entry) -> None:
        if entry.get_text():
            entry.set_icon_from_icon_name(Gtk.EntryIconPosition.SECONDARY, "edit-clear-symbolic")
        else:
            entry.set_icon_from_icon_name(Gtk.EntryIconPosition.SECONDARY, None)

    def _on_search(self, entry: Gtk.Entry) -> None:
        q = entry.get_text().strip()
        if not q:
            return
        if q.startswith("http://") or q.startswith("https://"):
            item = VideoItem(video_id="url", title="Loading URL...", channel="YouTube", url=q)
            self._play_item(item)
            return
        self._show_browse()
        self.browse_title.set_label(f"Results for “{q}”")
        self.browse_sub.set_label("Searching YouTube without ads or tracking...")
        self._show_skeletons(9)
        self._set_loading(True)
        run_async(lambda: search_videos(q, limit=20), self._on_feed_loaded, self._on_feed_error)

    def _on_feed_loaded(self, items: list[VideoItem]) -> None:
        self._set_loading(False)
        self.current_queue = items
        self._populate_grid(items)

    def _on_feed_error(self, exc: Exception) -> None:
        self._set_loading(False)
        self._clear_flow()
        err = Gtk.Label(label=f"Could not load feed: {exc}")
        err.add_css_class("card-meta")
        self.flow.append(err)

    def _populate_grid(self, items: list[VideoItem]) -> None:
        self._clear_flow()
        if not items:
            empty = Gtk.Label(label="Nothing here yet — search or play a video to populate your library.")
            empty.add_css_class("card-meta")
            self.flow.append(empty)
            return

        for i, item in enumerate(items):
            # Stagger first 8 visible cards gently; keep the rest immediate for low CPU cost.
            delay = i * 28 if i < 8 else -1
            self.flow.append(make_video_card(item, self._play_item, animate_delay_ms=delay))

    def _show_browse(self) -> None:
        self._controls_locked = False
        self.picture.set_cursor_from_name(None)
        self.video_overlay.set_cursor_from_name(None)
        if self.is_fullscreen:
            self._toggle_fullscreen()
        self._load_token += 1
        self._cancel_seek_drag()
        self.player.stop()
        self._set_loading(False)
        self.video_spinner.stop()
        self.back_revealer.set_reveal_child(False)
        self.sidebar_revealer.set_visible(True)
        self.sidebar_revealer.set_reveal_child(True)
        self.main_stack.set_visible_child_name("browse")

    # ───────────────────────────── Watch View & Playback ─────────────────────────────

    def _play_item(self, item: VideoItem) -> None:
        self._load_token += 1
        token = self._load_token
        self.set_focus(None)
        self.back_revealer.set_reveal_child(True)
        self.sidebar_revealer.set_reveal_child(False)
        self.sidebar_revealer.set_visible(False)
        self.main_stack.set_visible_child_name("watch")
        self.watch_title.set_label(item.title)
        self.hud_title_lbl.set_label(item.title)
        self.watch_channel.set_label(item.channel)
        apply_avatar_style(self.watch_avatar, item.channel, large=True)
        self.watch_views.set_label(item.views_str)
        self.watch_desc_preview.set_label("Extracting ad-free stream...")
        self.watch_desc_preview.set_visible(True)
        self.desc_revealer.set_reveal_child(False)
        self.desc_toggle_btn.set_visible(False)
        self.chapters_scroll.set_visible(False)
        self.sb_count_badge.set_visible(False)
        self.video_spinner.start()
        self._set_loading(True)
        self._desc_expanded = False
        self._skipped_segments.clear()
        self._cancel_seek_drag()
        self._hide_hud_now()
        self._refresh_queue_ui(item)

        q_idx = self.quality_dd.get_selected()
        quality = QUALITIES[q_idx] if 0 <= q_idx < len(QUALITIES) else "1080p"

        run_async(
            lambda: extract_stream(item.watch_url, quality=quality),
            lambda s, t=token: self._on_stream_ready(s, t),
            lambda e, t=token: self._on_stream_error(e, t),
        )

    def _on_stream_ready(self, stream: StreamInfo, token: int) -> None:
        if token != self._load_token:
            return
        self._set_loading(False)
        self.video_spinner.stop()
        self.current_stream = stream
        v = stream.video
        self.library.add_history(v)

        self.watch_title.set_label(v.title)
        self.hud_title_lbl.set_label(v.title)
        self.watch_channel.set_label(v.channel)
        apply_avatar_style(self.watch_avatar, v.channel, large=True)
        self.watch_views.set_label(v.views_str or f"Duration {v.duration_str}")
        self.stream_badge.set_label(f"{stream.resolution} • {stream.codec} • Ad-Free")
        self._update_library_buttons()

        desc = (stream.description or "").strip()
        preview = desc[:220] + ("…" if len(desc) > 220 else "")
        self.watch_desc_preview.set_label(preview or "No description provided.")
        self.watch_desc_full.set_label(desc[:2500])
        self.desc_toggle_btn.set_label("Show more")
        self.desc_toggle_btn.set_visible(len(desc) > 220)

        # SponsorBlock pill count
        sb_n = len(stream.sponsor_segments)
        if sb_n > 0:
            self.sb_count_badge.set_label(f"{sb_n} skip{'s' if sb_n != 1 else ''} ready")
            self.sb_count_badge.set_visible(True)
            fade_in(self.sb_count_badge, 180)
        else:
            self.sb_count_badge.set_visible(False)

        # Clickable Chapters strip
        ch = self.chapters_box.get_first_child()
        while ch is not None:
            nxt = ch.get_next_sibling()
            self.chapters_box.remove(ch)
            ch = nxt
        if stream.chapters:
            for c in stream.chapters[:20]:
                cb = Gtk.Button(label=f"{_fmt_time(c['start'])}  {c['title'][:28]}")
                cb.add_css_class("chapter-pill")
                cb.set_cursor_from_name("pointer")
                cb.connect("clicked", lambda _b, ts=c["start"]: self._seek_to(ts))
                self.chapters_box.append(cb)
            self.chapters_scroll.set_visible(True)
        else:
            self.chapters_scroll.set_visible(False)

        self.player.load(
            stream.video_url,
            stream.audio_url,
            video_headers=stream.video_headers,
            audio_headers=stream.audio_headers,
        )
        self.picture.set_paintable(self.player.paintable)
        self._hide_hud_now()
        self._show_toast(f"Playing {stream.resolution} ({stream.codec}) • Ad-Free")

    def _on_stream_error(self, exc: Exception, token: int) -> None:
        if token != self._load_token:
            return
        self._set_loading(False)
        self.video_spinner.stop()
        self.watch_desc_preview.set_label(f"Failed to load stream: {exc}")
        self._show_toast("Stream extraction failed")

    def _refresh_queue_ui(self, current: VideoItem) -> None:
        child = self.queue_list.get_first_child()
        while child is not None:
            nxt = child.get_next_sibling()
            self.queue_list.remove(child)
            child = nxt

        idx = 0
        for item in self.current_queue[:12]:
            if item.video_id == current.video_id:
                continue
            delay = idx * 30 if idx < 6 else 0
            self.queue_list.append(make_queue_card(item, self._play_item, animate_delay_ms=delay))
            idx += 1

    def _toggle_desc(self) -> None:
        self._desc_expanded = not self._desc_expanded
        self.watch_desc_preview.set_visible(not self._desc_expanded)
        self.desc_revealer.set_reveal_child(self._desc_expanded)
        self.desc_toggle_btn.set_label("Show less" if self._desc_expanded else "Show more")

    def _copy_link(self) -> None:
        if not self.current_stream:
            return
        disp = Gdk.Display.get_default()
        if disp:
            disp.get_clipboard().set(self.current_stream.video.watch_url)
            self._show_toast("Video link copied!")

    def _tick_playback(self) -> bool:
        if self.main_stack.get_visible_child_name() == "watch" and self.player.pipeline is not None:
            pos = self.player.get_position()
            dur = self.player.get_duration()
            if dur > 0:
                is_user_scrubbing = time.monotonic() < self._seek_drag_until or bool(self._seek_commit_id)
                if not is_user_scrubbing:
                    self._set_seek_scale_ui(pos, dur)
                    if not self.player.is_seek_pending():
                        self.time_cur.set_label(_fmt_time(pos))
                self.time_tot.set_label(_fmt_time(dur))

            if (
                self.current_stream
                and self.sb_switch.get_active()
                and not is_user_scrubbing
                and not self.player.is_seek_pending()
            ):
                for start, end, cat in self.current_stream.sponsor_segments:
                    if start <= pos < end - 0.5 and (start, end) not in self._skipped_segments:
                        self._skipped_segments.add((start, end))
                        self._seek_to(end, toast=f"Skipped {cat} (+{int(end - start)}s)")
                        break
        return True

    def _set_seek_scale_ui(self, pos: float, dur: float = 0.0) -> None:
        self._updating_seek_ui = True
        try:
            if dur > 0:
                self.seek_scale.set_range(0, dur)
            self.seek_scale.set_value(pos)
        finally:
            self._updating_seek_ui = False

    def _cancel_seek_drag(self) -> None:
        if self._seek_commit_id:
            GLib.source_remove(self._seek_commit_id)
            self._seek_commit_id = 0
        self._seek_drag_until = 0.0

    def _on_seek_value_changed(self, scale: Gtk.Scale) -> None:
        if self._updating_seek_ui or self.player.pipeline is None:
            return
        value = scale.get_value()
        dur = self.player.get_duration()
        clamped = max(0.0, min(value, dur)) if dur > 0 else max(0.0, value)
        self.time_cur.set_label(_fmt_time(clamped))
        self._seek_drag_until = time.monotonic() + 0.45
        self._show_hud()
        if self._seek_commit_id:
            GLib.source_remove(self._seek_commit_id)
        self._seek_commit_id = GLib.timeout_add(90, self._commit_debounced_seek, clamped)

    def _commit_debounced_seek(self, target: float) -> bool:
        self._seek_commit_id = 0
        self._seek_drag_until = 0.0
        self._seek_to(target)
        return False

    def _seek_to(self, target: float, toast: Optional[str] = None) -> None:
        dur = self.player.get_duration()
        clamped = max(0.0, target)
        if dur > 0:
            clamped = min(clamped, max(0.0, dur - 0.5))
        self._set_seek_scale_ui(clamped, dur)
        self.time_cur.set_label(_fmt_time(clamped))
        ok = self.player.seek(clamped)
        if toast and ok:
            self._show_toast(toast)
        elif not ok and self.player.pipeline is not None:
            self._show_toast("Seek unavailable for this stream")

    def _seek_rel(self, delta: float) -> None:
        target = self.player.get_seek_base_position() + delta
        self._seek_to(target, toast=f"» +{int(delta)}s" if delta > 0 else f"« {int(delta)}s")
        self._show_hud()

    def _toggle_mute(self) -> None:
        self._muted = not self._muted
        self.player.set_mute(self._muted)
        icon = "audio-volume-muted-symbolic" if self._muted else "audio-volume-high-symbolic"
        self.mute_btn.set_child(_centered_icon(icon, 15))

    def _set_vol_revealed(self, show: bool) -> None:
        if self._vol_hide_id:
            GLib.source_remove(self._vol_hide_id)
            self._vol_hide_id = 0
        self.vol_revealer.set_reveal_child(show)

    def _schedule_vol_hide(self) -> None:
        if self._vol_hide_id:
            GLib.source_remove(self._vol_hide_id)
        self._vol_hide_id = GLib.timeout_add(900, lambda: (self.vol_revealer.set_reveal_child(False), False)[1])

    def _set_speed(self, rate: float, pop: Gtk.Popover) -> None:
        pop.popdown()
        self.player.set_rate(rate)
        self.speed_btn.set_label(f"{rate}x")
        self._show_toast(f"Speed set to {rate}x")

    def _toggle_controls_lock(self) -> None:
        self._controls_locked = not self._controls_locked
        if self._controls_locked:
            self.set_focus(None)
            if not self.is_fullscreen:
                self._toggle_fullscreen(silent=True)
            self._hide_hud_now()
            self.picture.set_cursor_from_name("none")
            self.video_overlay.set_cursor_from_name("none")
            self._show_toast("Locked — press ' to unlock")
        else:
            self.picture.set_cursor_from_name(None)
            self.video_overlay.set_cursor_from_name(None)
            self._show_hud()
            self._show_toast("Unlocked")

    def _toggle_fullscreen(self, silent: bool = False) -> None:
        self.is_fullscreen = not self.is_fullscreen
        if self.is_fullscreen:
            self.fullscreen()
            self.header.set_visible(False)
            self.load_bar.set_visible(False)
            self.sidebar_revealer.set_visible(False)
            self.meta_panel.set_visible(False)
            self.queue_col.set_visible(False)
            self.watch_scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.NEVER)
            self.video_overlay.set_size_request(-1, -1)
            self.video_overlay.set_vexpand(True)
            self.video_overlay.set_hexpand(True)
            self.video_overlay.set_overflow(Gtk.Overflow.VISIBLE)
            self.video_overlay.add_css_class("is-fullscreen")
            self.watch_root.set_margin_top(0)
            self.watch_root.set_margin_bottom(0)
            self.watch_root.set_margin_start(0)
            self.watch_root.set_margin_end(0)
            self.fs_btn.set_child(_centered_icon("view-restore-symbolic", 15))
        else:
            self.unfullscreen()
            self.header.set_visible(True)
            self.meta_panel.set_visible(True)
            self.queue_col.set_visible(True)
            self.watch_scroll.set_policy(Gtk.PolicyType.NEVER, Gtk.PolicyType.AUTOMATIC)
            self.video_overlay.set_size_request(-1, 490)
            self.video_overlay.set_vexpand(False)
            self.video_overlay.set_overflow(Gtk.Overflow.HIDDEN)
            self.video_overlay.remove_css_class("is-fullscreen")
            self.watch_root.set_margin_top(14)
            self.watch_root.set_margin_bottom(22)
            self.watch_root.set_margin_start(18)
            self.watch_root.set_margin_end(18)
            self.fs_btn.set_child(_centered_icon("view-fullscreen-symbolic", 15))
        if not silent:
            self._show_hud()

    def _on_video_clicked(self, _gesture: Gtk.GestureClick, n_press: int, _x: float, _y: float) -> None:
        if self._controls_locked:
            return
        if n_press == 2:
            self._toggle_fullscreen()
        else:
            self.player.toggle_play()
            self._show_hud()

    def _show_hud(self) -> None:
        if self._controls_locked:
            return
        self.hud_revealer.set_reveal_child(True)
        self.top_hud_revealer.set_reveal_child(self.is_fullscreen)
        self._schedule_hud_hide(2200)

    def _schedule_hud_hide(self, delay_ms: int) -> None:
        if self._hud_hide_id:
            GLib.source_remove(self._hud_hide_id)
        self._hud_hide_id = GLib.timeout_add(delay_ms, self._hide_hud)

    def _hide_hud_now(self) -> None:
        if self._hud_hide_id:
            GLib.source_remove(self._hud_hide_id)
            self._hud_hide_id = 0
        self.hud_revealer.set_reveal_child(False)
        self.top_hud_revealer.set_reveal_child(False)

    def _hide_hud(self) -> bool:
        self._hud_hide_id = 0
        if time.monotonic() < self._seek_drag_until or self._seek_commit_id:
            return False
        if self.player._is_playing and not self.speed_btn.get_active():
            self.hud_revealer.set_reveal_child(False)
            self.top_hud_revealer.set_reveal_child(False)
        return False

    def _show_toast(self, text: str) -> None:
        self.toast_lbl.set_label(text)
        self.toast_revealer.set_reveal_child(True)
        if self._toast_hide_id:
            GLib.source_remove(self._toast_hide_id)
        self._toast_hide_id = GLib.timeout_add(2600, self._hide_toast)

    def _hide_toast(self) -> bool:
        self._toast_hide_id = 0
        self.toast_revealer.set_reveal_child(False)
        return False

    def _on_play_state(self, playing: bool) -> None:
        icon = "media-playback-pause-symbolic" if playing else "media-playback-start-symbolic"
        self.play_btn.set_child(_centered_icon(icon, 16))
        if self._controls_locked:
            return
        if not playing:
            self._show_hud()
        elif self.hud_revealer.get_reveal_child():
            self._schedule_hud_hide(1200)

    def _on_buffering(self, pct: int) -> None:
        if pct < 95:
            self.video_spinner.start()
        else:
            self.video_spinner.stop()

    def _on_player_error(self, err: str) -> None:
        self.video_spinner.stop()
        self._show_toast(f"Player error: {err}")

    def _on_eos(self) -> None:
        if self.current_stream and self.current_queue:
            cur_id = self.current_stream.video.video_id
            for idx, it in enumerate(self.current_queue):
                if it.video_id == cur_id and idx + 1 < len(self.current_queue):
                    self._play_item(self.current_queue[idx + 1])
                    return

    def _on_quality_changed(self, dd: Gtk.DropDown, _param) -> None:
        idx = dd.get_selected()
        q = QUALITIES[idx] if 0 <= idx < len(QUALITIES) else "1080p"
        self.library.data["quality"] = q
        self.library.save()
        if self.current_stream and self.main_stack.get_visible_child_name() == "watch":
            self._play_item(self.current_stream.video)

    def _on_sponsorblock_toggled(self, _sw: Gtk.Switch, state: bool) -> bool:
        self.library.data["sponsorblock"] = state
        self.library.save()
        return False

    def _toggle_sub(self) -> None:
        if not self.current_stream:
            return
        v = self.current_stream.video
        self.library.toggle_subscription(v.channel, v.channel_url)
        self._update_library_buttons()

    def _toggle_save(self) -> None:
        if not self.current_stream:
            return
        self.library.toggle_saved(self.current_stream.video)
        self._update_library_buttons()

    def _update_library_buttons(self) -> None:
        if not self.current_stream:
            return
        v = self.current_stream.video
        sub = self.library.is_subscribed(v.channel)
        sav = self.library.is_saved(v.video_id)
        self.sub_btn.set_label("Subscribed ✓" if sub else "Subscribe")
        if sub:
            self.sub_btn.remove_css_class("subscribe-cta")
            self.sub_btn.add_css_class("subscribed")
        else:
            self.sub_btn.remove_css_class("subscribed")
            self.sub_btn.add_css_class("subscribe-cta")
        self.save_btn.set_label("Saved ✓" if sav else "Save")
        if sav:
            self.save_btn.add_css_class("accent")
        else:
            self.save_btn.remove_css_class("accent")

    def _open_external_mpv(self) -> None:
        if not self.current_stream:
            return
        url = self.current_stream.video.watch_url
        if not url.startswith(("http://", "https://")):
            self._show_toast("Unsupported URL scheme")
            return
        self.player.set_playing(False)
        subprocess.Popen(["mpv", "--hwdec=auto-safe", "--", url])

    def _on_close(self, *_args) -> bool:
        if self._pulse_id:
            GLib.source_remove(self._pulse_id)
        self._cancel_seek_drag()
        self.player.stop()
        return False


class GlassTubeApp(Adw.Application):
    def __init__(self) -> None:
        super().__init__(application_id=APP_ID)
        self.win: Optional[GlassTubeWindow] = None

    def do_activate(self) -> None:
        Adw.StyleManager.get_default().set_color_scheme(Adw.ColorScheme.FORCE_DARK)
        if CSS_PATH.exists():
            provider = Gtk.CssProvider()
            provider.load_from_path(str(CSS_PATH))
            Gtk.StyleContext.add_provider_for_display(
                Gdk.Display.get_default(),
                provider,
                Gtk.STYLE_PROVIDER_PRIORITY_USER + 1,
            )
        if self.win is None:
            self.win = GlassTubeWindow(self)
        self.win.present()


def main() -> int:
    app = GlassTubeApp()
    return app.run(None)


if __name__ == "__main__":
    raise SystemExit(main())
