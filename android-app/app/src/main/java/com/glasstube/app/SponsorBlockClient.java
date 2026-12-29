package com.glasstube.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/** Lightweight SponsorBlock REST client using built-in Android APIs. */
final class SponsorBlockClient {
    static final class Segment {
        final double start;
        final double end;
        final String category;

        Segment(double start, double end, String category) {
            this.start = start;
            this.end = end;
            this.category = category;
        }
    }

    interface Callback {
        void onSegments(String videoId, List<Segment> segments);
    }

    private SponsorBlockClient() {}

    static void fetchAsync(final String videoId, final Callback cb) {
        if (videoId == null || videoId.length() < 6) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<Segment> out = new ArrayList<Segment>();
                HttpURLConnection conn = null;
                try {
                    String cats = URLEncoder.encode(
                        "[\"sponsor\",\"selfpromo\",\"interaction\",\"intro\",\"outro\"]", "UTF-8");
                    String urlStr = "https://sponsor.ajay.app/api/skipSegments?videoID="
                        + URLEncoder.encode(videoId, "UTF-8") + "&categories=" + cats;
                    conn = (HttpURLConnection) new URL(urlStr).openConnection();
                    conn.setConnectTimeout(4500);
                    conn.setReadTimeout(4500);
                    conn.setRequestProperty("User-Agent", "GlassTube-Android/1.0");
                    if (conn.getResponseCode() == 200) {
                        BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null) {
                            sb.append(line);
                        }
                        br.close();
                        JSONArray arr = new JSONArray(sb.toString());
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject obj = arr.getJSONObject(i);
                            JSONArray span = obj.optJSONArray("segment");
                            if (span != null && span.length() == 2) {
                                out.add(new Segment(
                                    span.getDouble(0),
                                    span.getDouble(1),
                                    obj.optString("category", "sponsor")
                                ));
                            }
                        }
                    }
                } catch (Exception ignored) {
                } finally {
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
                cb.onSegments(videoId, out);
            }
        }).start();
    }
}
