package com.glasstube.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** On-device JSON playlist manager — works 100% locally with no login or sign-up. */
final class PlaylistStore {
    static final class Track {
        final String videoId;
        final String title;
        final String artist;
        final String url;

        Track(String videoId, String title, String artist, String url) {
            this.videoId = videoId;
            this.title = title;
            this.artist = artist;
            this.url = url;
        }
    }

    static final class Playlist {
        final String name;
        final List<Track> tracks;

        Playlist(String name, List<Track> tracks) {
            this.name = name;
            this.tracks = tracks;
        }
    }

    private static final String PREFS = "glasstube_playlists";
    private static final String KEY_DATA = "playlists_json";

    private final SharedPreferences prefs;

    PlaylistStore(Context ctx) {
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!prefs.contains(KEY_DATA)) {
            List<Playlist> init = new ArrayList<Playlist>();
            init.add(new Playlist("Favorites", new ArrayList<Track>()));
            save(init);
        }
    }

    synchronized List<Playlist> loadAll() {
        List<Playlist> out = new ArrayList<Playlist>();
        try {
            String raw = prefs.getString(KEY_DATA, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject pObj = arr.getJSONObject(i);
                String name = pObj.optString("name", "Playlist");
                JSONArray tArr = pObj.optJSONArray("tracks");
                List<Track> tracks = new ArrayList<Track>();
                if (tArr != null) {
                    for (int j = 0; j < tArr.length(); j++) {
                        JSONObject t = tArr.getJSONObject(j);
                        String vid = t.optString("videoId", "");
                        if (!vid.isEmpty()) {
                            tracks.add(new Track(
                                vid,
                                t.optString("title", "Video"),
                                t.optString("artist", "YouTube"),
                                t.optString("url", "https://m.youtube.com/watch?v=" + vid)
                            ));
                        }
                    }
                }
                out.add(new Playlist(name, tracks));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    synchronized void save(List<Playlist> playlists) {
        try {
            JSONArray arr = new JSONArray();
            for (Playlist p : playlists) {
                JSONObject pObj = new JSONObject();
                pObj.put("name", p.name);
                JSONArray tArr = new JSONArray();
                for (Track t : p.tracks) {
                    JSONObject o = new JSONObject();
                    o.put("videoId", t.videoId);
                    o.put("title", t.title);
                    o.put("artist", t.artist);
                    o.put("url", t.url);
                    tArr.put(o);
                }
                pObj.put("tracks", tArr);
                arr.put(pObj);
            }
            prefs.edit().putString(KEY_DATA, arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    synchronized boolean createPlaylist(String name) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty()) return false;
        List<Playlist> all = loadAll();
        for (Playlist p : all) {
            if (p.name.equalsIgnoreCase(clean)) return false;
        }
        all.add(new Playlist(clean, new ArrayList<Track>()));
        save(all);
        return true;
    }

    synchronized void deletePlaylist(int index) {
        List<Playlist> all = loadAll();
        if (index >= 0 && index < all.size()) {
            all.remove(index);
            save(all);
        }
    }

    synchronized boolean addTrack(int playlistIndex, Track track) {
        List<Playlist> all = loadAll();
        if (playlistIndex < 0 || playlistIndex >= all.size() || track == null || track.videoId.isEmpty()) {
            return false;
        }
        Playlist p = all.get(playlistIndex);
        for (Track existing : p.tracks) {
            if (existing.videoId.equals(track.videoId)) {
                return false;
            }
        }
        p.tracks.add(track);
        save(all);
        return true;
    }

    synchronized void removeTrack(int playlistIndex, int trackIndex) {
        List<Playlist> all = loadAll();
        if (playlistIndex >= 0 && playlistIndex < all.size()) {
            List<Track> tracks = all.get(playlistIndex).tracks;
            if (trackIndex >= 0 && trackIndex < tracks.size()) {
                tracks.remove(trackIndex);
                save(all);
            }
        }
    }
}
