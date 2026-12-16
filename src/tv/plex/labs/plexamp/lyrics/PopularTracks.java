/*
 * Plexamp AA Lyrics – synced lyrics for Plexamp on Android Auto
 * Copyright (C) 2026 yzfsoldier
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of
 * the GNU General Public License as published by the Free Software Foundation, either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with this program.
 * If not, see <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package tv.plex.labs.plexamp.lyrics;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adds a "Popular Tracks" entry to artist pages in Android Auto.
 *
 * Plexamp's JavaScript builds every Android Auto page and hands it to the Java side as JSON
 * (AndroidCarBridge.completeScreen). An artist page lists the artist's albums, loaded with
 * {@code <section>/all?type=9&artist.id=<id>}; that query is visible in the answer (as
 * {@code containerKey} inside each album entry's ID, and as the page's key). From it we build the
 * query for the artist's tracks sorted by popularity – what Plex shows as "Popular tracks" – and
 * put a browsable entry for it at the top of the page.
 *
 * The entry's ID only carries {@code source} and {@code key}, exactly like Plexamp's own entries,
 * so opening it goes through Plexamp's generic loader and tapping a track uses Plexamp's normal
 * playback path. Nothing here talks to the server.
 *
 * Works on the JSON text directly (no JSON library), so it is cheap and testable on a desktop JVM.
 */
public final class PopularTracks {

    private PopularTracks() {}

    static final int LIMIT = 50;

    /** {@code /library/sections/3/all?type=9&artist.id=123&sort=...} */
    private static final Pattern ARTIST_ALBUMS = Pattern.compile("^(/library/sections/[^/?]+)/all\\?(.*)$");
    private static final Pattern DATA = Pattern.compile("\"data\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern PAGE_KEY = Pattern.compile("\"key\"\\s*:\\s*\"(/library/sections/[^\"]*)\"");
    private static final Pattern SERVER_SOURCE = Pattern.compile("\"source\"\\s*:\\s*\"((?:server|provider)://[^\"]*)\"");
    private static final Pattern ITEMS = Pattern.compile("\"items\"\\s*:\\s*\\[");

    /** Shown in the car; German on German phones, English otherwise. */
    static String title() {
        return I18n.t("Beliebte Titel", "Popular Tracks");
    }

    /** The Plex query for an artist's tracks, most popular first. */
    static String popularKey(String sectionKey, String artistId) {
        return sectionKey + "/all?type=10&artist.id=" + artistId
                + "&group=title&sort=ratingCount:desc&limit=" + LIMIT;
    }

    /**
     * Hook at the start of AndroidCarBridge.completeScreenOnWorker. Returns the answer unchanged
     * unless it is an artist page; never throws.
     */
    public static String augment(String json) {
        try {
            if (json == null || json.indexOf("artist.id") < 0) return json;   // cheap pre-check

            Matcher items = ITEMS.matcher(json);
            if (!items.find()) return json;
            int insertAt = items.end();
            int next = insertAt;
            while (next < json.length() && Character.isWhitespace(json.charAt(next))) next++;
            if (next >= json.length() || json.charAt(next) == ']') return json;   // empty page

            Artist a = findArtist(json);
            if (a == null) return json;

            String key = popularKey(a.sectionKey, a.artistId);
            if (json.contains(jsonString(key))) return json;                     // already added

            String data = "source=" + enc(a.source) + "&key=" + enc(key);
            String entry = "{"
                    + "\"key\":" + jsonString(key) + ","
                    + "\"data\":" + jsonString(data) + ","
                    + "\"title\":" + jsonString(title()) + ","
                    + "\"subtitle\":\"\","
                    + "\"thumb\":\"Charts\","          // Plexamp's built-in "charts" car icon
                    + "\"type\":\"playlist\","         // list style in Android Auto
                    + "\"container\":true,"
                    + "\"playable\":false"
                    + "},";

            // shows up in logcat as "System.out: PlexampLyricsMod: ..."
            System.out.println("PlexampLyricsMod: added popular tracks for artist " + a.artistId + " (" + key + ")");
            return json.substring(0, insertAt) + entry + json.substring(insertAt);
        } catch (Throwable t) {
            return json;
        }
    }

    static final class Artist {
        final String sectionKey, artistId, source;

        Artist(String sectionKey, String artistId, String source) {
            this.sectionKey = sectionKey;
            this.artistId = artistId;
            this.source = source;
        }
    }

    /** Finds section + artist + server source of an artist page, or null if this is not one. */
    static Artist findArtist(String json) {
        // 1) containerKey + containerSource inside the album entries' IDs (most reliable)
        Matcher m = DATA.matcher(json);
        while (m.find()) {
            Map<String, String> q = parseQuery(m.group(1));
            String src = q.containsKey("containerSource") ? q.get("containerSource") : q.get("source");
            Artist a = fromKey(q.get("containerKey"), src);
            if (a != null) return a;
        }
        // 2) the page's own key, with the first server source on the page
        Matcher k = PAGE_KEY.matcher(json);
        Matcher s = SERVER_SOURCE.matcher(json);
        if (k.find() && s.find()) return fromKey(k.group(1), s.group(1));
        return null;
    }

    static Artist fromKey(String key, String source) {
        if (key == null || source == null || source.length() == 0) return null;
        if (source.equals("offline")) return null;
        Matcher m = ARTIST_ALBUMS.matcher(key);
        if (!m.find()) return null;
        Map<String, String> q = parseQuery(m.group(2));
        if (!"9".equals(q.get("type"))) return null;            // albums of ...
        String artist = q.get("artist.id");                       // ... one artist
        if (artist == null || !artist.matches("\\d+")) return null;
        return new Artist(m.group(1), artist, source);
    }

    /** Parses {@code a=1&b=x%2Fy} (encodeURIComponent-style) into a map. */
    static Map<String, String> parseQuery(String s) {
        Map<String, String> out = new HashMap<String, String>();
        if (s == null || s.length() == 0) return out;
        for (String part : s.split("&")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String k = dec(part.substring(0, eq));
            String v = dec(part.substring(eq + 1));
            if (!out.containsKey(k)) out.put(k, v);
        }
        return out;
    }

    private static String dec(String s) {
        try {
            return URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** Like JavaScript's encodeURIComponent for the characters that occur in Plex keys. */
    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("%7E", "~")
                    .replace("%21", "!").replace("%27", "'").replace("%28", "(").replace("%29", ")");
        } catch (Exception e) {
            return s;
        }
    }

    /** A JSON string literal. */
    static String jsonString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"').toString();
    }
}
