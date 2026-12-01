package com.fireframe.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

// Wallpapers added without a rebuild. The repo's wallpapers/list.tsv (same format as the bundled
// app/assets/wallpapers/list.tsv: "id<TAB>Name", plus an optional third column, a version to bump
// when an image is replaced) names JPEGs that sit next to it as <id>.jpg. Every six hours, or on
// "Check for new wallpapers" in Settings, FireFrame reads the list, downloads what it doesn't have
// into its own storage and drops what's gone from the list. They join the picture button's cycle
// after the bundled ones, as "r:<id>". Offline, the last downloaded set stays.
class RemoteWallpapers {
    static final String BASE = "https://raw.githubusercontent.com/ssandeep104/FireFrame/main/wallpapers/";
    static final String PREFIX = "r:";
    static final long EVERY = 6 * 60 * 60 * 1000L;
    static final int MAX_COUNT = 40;
    static final long MAX_BYTES = 6L * 1024 * 1024; // per image; a 1080p JPEG is well under this
    static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,47}");

    interface Done { void done(int added, boolean failed); }

    static volatile boolean busy;
    // id -> {name, version}, in list order. Read and replaced on the main thread only.
    static Map<String, String[]> known;

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "remote-wallpapers");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static File file(Context c, String id) {
        return new File(dir(c), id + ".jpg");
    }

    // The downloaded wallpapers, id -> name, in list order. Only ones whose file is on disk.
    static Map<String, String> list(Context c) {
        if (known == null) known = parse(readLocal(c), true);
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> e : known.entrySet())
            if (file(c, e.getKey()).exists()) out.put(e.getKey(), e.getValue()[0]);
        return out;
    }

    static String readLocal(Context c) {
        File f = new File(dir(c), "list.tsv");
        if (!f.exists()) return "";
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 64 * 1024)];
            int n = 0;
            for (int r; n < b.length && (r = in.read(b, n, b.length - n)) > 0; ) n += r;
            return new String(b, 0, n, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    // "id<TAB>Name[<TAB>version]" rows; blank lines and lines starting with # are skipped, and so are
    // ids that aren't lowercase letters, digits and dashes (they become file names).
    static Map<String, String[]> parse(String text, boolean all) {
        Map<String, String[]> out = new LinkedHashMap<>();
        try (BufferedReader r = new BufferedReader(new StringReader(text))) {
            for (String row; (row = r.readLine()) != null && (all || out.size() < MAX_COUNT); ) {
                if (row.trim().isEmpty() || row.startsWith("#")) continue;
                String[] p = row.split("\t");
                if (p.length < 2 || !ID.matcher(p[0].trim()).matches() || p[1].trim().isEmpty()) continue;
                out.put(p[0].trim(), new String[] {p[1].trim(), p.length > 2 ? p[2].trim() : ""});
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    // At most every six hours unless forced. done (may be null) runs on the main thread.
    static void refresh(final Context c, boolean force, final Done done) {
        final SharedPreferences prefs = c.getSharedPreferences("fireframe", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (busy || (!force && now - prefs.getLong("remote_walls_checked", 0) < EVERY)) return;
        busy = true;
        prefs.edit().putLong("remote_walls_checked", now).apply();
        final Map<String, String[]> before = new HashMap<>(parse(readLocal(c), true));
        new Thread(() -> {
            int added = 0;
            boolean failed = false, replaced = false;
            Map<String, String[]> wanted = null;
            try {
                String text = Updater.read(BASE + "list.tsv");
                wanted = parse(text, false);
                for (Map.Entry<String, String[]> e : wanted.entrySet()) {
                    String id = e.getKey();
                    String[] had = before.get(id);
                    File f = file(c, id);
                    if (f.exists() && had != null && had[1].equals(e.getValue()[1])) continue;
                    if (download(BASE + id + ".jpg", f)) {
                        if (had == null) added++;
                        else replaced = true;
                    } else failed = true;
                }
                // Forget what's gone from the list, and stray files.
                File[] files = dir(c).listFiles();
                if (files != null) for (File f : files) {
                    String n = f.getName();
                    if (n.equals("list.tsv")) continue;
                    if (!n.endsWith(".jpg") || !wanted.containsKey(n.substring(0, n.length() - 4))) f.delete();
                }
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String[]> e : wanted.entrySet())
                    sb.append(e.getKey()).append('\t').append(e.getValue()[0]).append('\t').append(e.getValue()[1]).append('\n');
                writeLocal(c, sb.toString());
            } catch (Exception e) {
                failed = true; // offline or GitHub is down: keep what's here, try again later
                wanted = null;
            }
            final int count = added;
            final boolean bad = failed, swapped = replaced;
            final Map<String, String[]> list = wanted;
            new Handler(Looper.getMainLooper()).post(() -> {
                busy = false;
                if (list != null) known = list;
                if (swapped) { HomeScreen.cachedKey = null; HomeScreen.photoVersion++; } // redraw a replaced image
                for (int i = 0; i < HomeScreen.alive.size(); i++) HomeScreen.alive.get(i).wallpapersChanged();
                if (done != null) done.done(count, bad);
            });
        }).start();
    }

    static void writeLocal(Context c, String text) throws Exception {
        File f = new File(dir(c), "list.tsv"), part = new File(dir(c), "list.tsv.part");
        try (OutputStream out = new FileOutputStream(part)) { out.write(text.getBytes("UTF-8")); }
        if (!part.renameTo(f)) throw new Exception("couldn't save the list");
    }

    // Into a .part file first, then checked to be an image at least 640px wide, then moved into place.
    static boolean download(String url, File to) {
        File part = new File(to.getPath() + ".part");
        try (InputStream in = Updater.open(url); OutputStream out = new FileOutputStream(part)) {
            byte[] buf = new byte[64 * 1024];
            long total = 0;
            for (int n; (n = in.read(buf)) > 0; ) {
                total += n;
                if (total > MAX_BYTES) throw new Exception("too big");
                out.write(buf, 0, n);
            }
        } catch (Exception e) {
            part.delete();
            return false;
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(part.getPath(), o);
        if (o.outWidth < 640 || o.outHeight < 360 || !part.renameTo(to)) {
            part.delete();
            return false;
        }
        return true;
    }

    static List<String> keys(Context c) {
        List<String> out = new ArrayList<>();
        for (String id : list(c).keySet()) out.add(PREFIX + id);
        return out;
    }
}
