// SPDX-License-Identifier: GPL-3.0-or-later

package dev.idroid.panel;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Persistent storage for VM profiles ({@code files/vm/profiles.json}) and their disk images
 * ({@code files/vm/<id>/}).
 */
final class VmStore {
    private static final String TAG = "iDroidVm";

    private VmStore() { }

    static File baseDir(Context c) {
        File d = new File(c.getFilesDir(), "vm");
        d.mkdirs();
        return d;
    }

    static File vmDir(Context c, String id) {
        File d = new File(baseDir(c), id);
        d.mkdirs();
        return d;
    }

    private static File indexFile(Context c) {
        return new File(baseDir(c), "profiles.json");
    }

    static String newId() {
        return "vm-" + UUID.randomUUID().toString().substring(0, 8).toLowerCase(Locale.ROOT);
    }

    static synchronized List<VmProfile> loadAll(Context c) {
        List<VmProfile> list = new ArrayList<>();
        File f = indexFile(c);
        if (!f.isFile()) return list;
        try {
            String raw = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) list.add(VmProfile.fromJson(o));
            }
        } catch (IOException | JSONException e) {
            Log.w(TAG, "Cannot read VM profiles", e);
        }
        return list;
    }

    static synchronized List<VmProfile> loadByCategory(Context c, VmProfile.Category category) {
        List<VmProfile> out = new ArrayList<>();
        for (VmProfile p : loadAll(c)) {
            if (p.category == category) out.add(p);
        }
        return out;
    }

    static synchronized VmProfile find(Context c, String id) {
        if (id == null) return null;
        for (VmProfile p : loadAll(c)) {
            if (id.equals(p.id)) return p;
        }
        return null;
    }

    static synchronized void save(Context c, VmProfile profile) {
        List<VmProfile> all = loadAll(c);
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(profile.id)) {
                all.set(i, profile);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(profile);
        writeAll(c, all);
    }

    static synchronized void delete(Context c, String id) {
        List<VmProfile> all = loadAll(c);
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i).id.equals(id)) all.remove(i);
        }
        writeAll(c, all);
        deleteTree(new File(baseDir(c), id));
    }

    static long diskUsageBytes(Context c, VmProfile p) {
        return treeSize(new File(baseDir(c), p.id));
    }

    private static void writeAll(Context c, List<VmProfile> all) {
        JSONArray arr = new JSONArray();
        for (VmProfile p : all) {
            try { arr.put(p.toJson()); } catch (JSONException ignored) { }
        }
        File dst = indexFile(c);
        File tmp = new File(dst.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
            out.flush();
            if (!tmp.renameTo(dst)) {
                try (FileOutputStream direct = new FileOutputStream(dst)) {
                    direct.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
        } catch (IOException | JSONException e) {
            Log.e(TAG, "Cannot save VM profiles", e);
        }
    }

    private static long treeSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        File[] children = f.listFiles();
        if (children == null) return 0;
        long total = 0;
        for (File ch : children) total += treeSize(ch);
        return total;
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File ch : children) deleteTree(ch);
            }
        }
        f.delete();
    }
}
