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
import tv.plex.labs.plexamp.lyrics.PopularTracks;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.Locale;

/** "Popular Tracks" entry on Android Auto artist pages (answers shaped like Plexamp's JavaScript sends them). */
public class T7 {
    static void ok(boolean c, String m) { if (!c) throw new RuntimeException("FAIL " + m); System.out.println("ok " + m); }

    static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); }

    /** An album entry as computeData() builds it: URL-encoded whitelisted fields + container fields. */
    static String album(String id, String title, String src, String containerKey) throws Exception {
        String data = "source=" + enc(src) + "&key=" + enc("/library/metadata/" + id + "/children")
                + "&type=album&parentKey=" + enc("/library/metadata/4711")
                + "&containerSource=" + enc(src) + "&containerKey=" + enc(containerKey) + "&containerType=artist";
        return "{\"title\":\"" + title + "\",\"subtitle\":\"2001\",\"key\":\"/library/metadata/" + id
                + "/children\",\"source\":\"" + src + "\",\"thumb\":\"https://x/photo\",\"container\":true,"
                + "\"type\":\"album\",\"data\":\"" + data + "\"}";
    }

    public static void main(String[] a) throws Exception {
        Locale.setDefault(Locale.GERMANY);
        String src = "server://0123abcd/com.plexapp.plugins.library";
        String ck = "/library/sections/3/all?type=9&artist.id=4711&sort=originallyAvailableAt:desc";
        String page = "{\"key\":\"" + ck + "\",\"path\":\"source%3Dserver...\",\"items\":["
                + album("100", "Hybrid Theory", src, ck) + "," + album("101", "Meteora", src, ck) + "],\"totalSize\":2}";

        String out = PopularTracks.augment(page);
        ok(!out.equals(page), "artist page gets an extra entry");
        int first = out.indexOf("\"items\":[{") + 9;
        String entry = out.substring(first, out.indexOf('}', first) + 1);
        ok(entry.contains("\"title\":\"Beliebte Titel\""), "German title on a German phone");
        ok(entry.contains("\"container\":true") && entry.contains("\"playable\":false"), "entry is a browsable folder");
        ok(entry.contains("\"thumb\":\"Charts\""), "uses Plexamp's built-in charts icon");
        String expectedKey = "/library/sections/3/all?type=10&artist.id=4711&group=title&sort=ratingCount:desc&limit=50";
        ok(entry.contains("\"key\":\"" + expectedKey + "\""), "key = artist's tracks sorted by popularity");

        // the ID must decode to exactly source + key, like Plexamp's own IDs
        String data = entry.replaceAll("(?s).*\"data\":\"([^\"]*)\".*", "$1");
        String[] parts = data.split("&");
        ok(parts.length == 2, "ID has two fields: " + data);
        ok(URLDecoder.decode(parts[0].substring(7), "UTF-8").equals(src) && parts[0].startsWith("source="), "ID source = artist's server");
        ok(URLDecoder.decode(parts[1].substring(4), "UTF-8").equals(expectedKey) && parts[1].startsWith("key="), "ID key = popular tracks query");
        ok(!data.contains("/") && !data.contains("?") && !data.contains(":"), "ID is URL-encoded like encodeURIComponent");

        ok(out.contains("Hybrid Theory") && out.contains("Meteora") && out.indexOf("Beliebte Titel") < out.indexOf("Hybrid Theory"),
                "albums stay, new entry comes first");
        ok(PopularTracks.augment(out).equals(out), "not added twice");

        Locale.setDefault(Locale.US);
        ok(PopularTracks.augment(page).contains("\"title\":\"Popular Tracks\""), "English title elsewhere");

        // pages that are not artist pages stay untouched
        String albumPage = "{\"key\":\"/library/metadata/100/children\",\"items\":[{\"title\":\"Papercut\",\"data\":\"source="
                + enc(src) + "&key=" + enc("/library/metadata/200") + "&type=track&containerKey=" + enc("/library/metadata/100/children") + "\"}]}";
        ok(PopularTracks.augment(albumPage).equals(albumPage), "album page unchanged");
        String home = "{\"key\":\"home\",\"items\":[{\"title\":\"Recently Added\",\"data\":\"key=recent\"}]}";
        ok(PopularTracks.augment(home).equals(home), "home page unchanged");
        String allArtists = "{\"key\":\"/library/sections/3/all?type=8&sort=titleSort\",\"items\":[{\"title\":\"X\",\"data\":\"source="
                + enc(src) + "&key=" + enc("/library/metadata/4711") + "&type=artist&containerKey=" + enc("/library/sections/3/all?type=8&sort=titleSort") + "\"}]}";
        ok(PopularTracks.augment(allArtists).equals(allArtists), "artist list (type=8) unchanged");
        String offline = page.replace(enc(src), "offline").replace(src, "offline");
        ok(PopularTracks.augment(offline).equals(offline), "offline artist page unchanged (no server to ask)");
        String empty = "{\"key\":\"" + ck + "\",\"items\":[]}";
        ok(PopularTracks.augment(empty).equals(empty), "empty page unchanged");
        ok(PopularTracks.augment("not json { artist.id").equals("not json { artist.id"), "garbage passes through");
        ok(PopularTracks.augment(null) == null, "null passes through");

        // fallback: page key + source, when the entries carry no containerKey
        String bare = "{\"key\":\"" + ck + "\",\"items\":[{\"title\":\"Hybrid Theory\",\"source\":\"" + src + "\",\"data\":\"key=x\"}]}";
        ok(PopularTracks.augment(bare).contains("artist.id=4711&group=title"), "found via page key when entries lack containerKey");
    }
}
