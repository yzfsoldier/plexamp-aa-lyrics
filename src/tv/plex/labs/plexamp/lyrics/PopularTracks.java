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
 * (AndroidCarBridge.completeScreen); the answer's {@code path} is the ID of the entry that was
 * opened. An artist page answers an ID like
 * {@code source=<server>&key=/library/metadata/<artist>/children&type=artist}. The query for the
 * artist's tracks sorted by popularity – what Plex shows as "Popular tracks" – also needs the
 * music library's section, which artist pages don't carry; it is remembered from the other pages
 * Plexamp sends (home, stations, "set-library", ...), which mention {@code /library/sections/<n>}.
 * The new entry is put at the top of the artist page.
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
    private static final Pattern PATH = Pattern.compile("\"(?:path|id)\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern ARTIST_CHILDREN = Pattern.compile("^/library/metadata/(\\d+)/children$");
    private static final Pattern SECTION = Pattern.compile("/library/sections/(\\d+)(?![\\d])");

    /** Music library section per server source, learned from the pages Plexamp sends. */
    private static final Map<String, String> SECTIONS = new HashMap<String, String>();
    private static volatile String lastSection;

    /** For tests. */
    static synchronized void reset() {
        SECTIONS.clear();
        lastSection = null;
    }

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
            if (json == null) return null;
            learnSections(json);
            if (json.indexOf("artist") < 0) return json;                      // cheap pre-check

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
                    + "\"type\":\"track\","            // drawn as a list row like "Shuffle Play" / "Artist Radio"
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
        // 1) the opened entry's ID: source=<server>&key=/library/metadata/<artist>/children&type=artist
        Matcher p = PATH.matcher(json);
        while (p.find()) {
            Map<String, String> q = parseQuery(p.group(1));
            if (!"artist".equals(q.get("type"))) continue;
            String src = q.get("source");
            if (src == null || src.length() == 0 || src.equals("offline")) return null;
            Matcher m = ARTIST_CHILDREN.matcher(q.containsKey("key") ? q.get("key") : "");
            if (!m.find()) continue;
            String section = sectionFor(src);
            if (section == null) {
                System.out.println("PlexampLyricsMod: artist page " + m.group(1) + " but no music library seen yet");
                return null;
            }
            return new Artist(section, m.group(1), src);
        }
        // 2) an album query (<section>/all?type=9&artist.id=<id>) inside the entries' IDs
        Matcher d = DATA.matcher(json);
        while (d.find()) {
            Map<String, String> q = parseQuery(d.group(1));
            String src = q.containsKey("containerSource") ? q.get("containerSource") : q.get("source");
            Artist a = fromKey(q.get("containerKey"), src);
            if (a != null) return a;
        }
        // 3) the page's own key, with the first server source on the page
        Matcher k = PAGE_KEY.matcher(json);
        Matcher s = SERVER_SOURCE.matcher(json);
        if (k.find() && s.find()) return fromKey(k.group(1), s.group(1));
        return null;
    }

    /** Remembers which music library section each server uses (from keys like /library/sections/3/...). */
    static void learnSections(String json) {
        if (json.indexOf("library/sections") < 0 && json.indexOf("library%2Fsections") < 0) return;
        Matcher d = DATA.matcher(json);
        learnFrom(d);
        learnFrom(PATH.matcher(json));
    }

    private static void learnFrom(Matcher m) {
        while (m.find()) {
            Map<String, String> q = parseQuery(m.group(1));
            String src = q.get("source");
            for (String field : new String[]{"key", "containerKey"}) {
                String v = q.get(field);
                if (v == null) continue;
                Matcher sm = SECTION.matcher(v);
                if (!sm.find()) continue;
                String section = "/library/sections/" + sm.group(1);
                String s = "containerKey".equals(field) && q.containsKey("containerSource") ? q.get("containerSource") : src;
                synchronized (PopularTracks.class) {
                    if (s != null && s.length() > 0 && !s.equals("offline") && !s.equals("x")) SECTIONS.put(s, section);
                    lastSection = section;
                }
            }
        }
    }

    static synchronized String sectionFor(String source) {
        String s = SECTIONS.get(source);
        return s != null ? s : lastSection;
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
