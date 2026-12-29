package id.terjun.agent;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Catatan tugas di HP ini: riwayat langkah untuk diperiksa, dan cara yang pernah berhasil untuk tugas serupa. */
final class Diary {
    private static final int LOGS = 12, WAYS = 40;
    private final SharedPreferences p;

    Diary(Context c) { p = c.getSharedPreferences("diary", Context.MODE_PRIVATE); }

    // ---------- Riwayat langkah ----------

    synchronized void save(String task, String steps, String end) {
        try {
            JSONArray old = list("logs"), now = new JSONArray();
            now.put(new JSONObject().put("at", System.currentTimeMillis()).put("task", cut(task, 200)).put("steps", cut(steps, 7000)).put("end", cut(end, 600)));
            for (int i = 0; i < old.length() && i < LOGS - 1; i++) now.put(old.get(i));
            p.edit().putString("logs", now.toString()).apply();
        } catch (JSONException ignored) {} // catatan tidak boleh mengganggu tugas
    }

    JSONArray logs() { return list("logs"); }

    /** Satu tindakan dalam kalimat pendek. Isi ketikan tidak dicatat, hanya panjangnya. */
    static String brief(JSONObject a) {
        String t = a.optString("type"), what = "";
        switch (t) {
            case "type": what = "(" + a.optString("text").length() + " huruf)"; break;
            case "tool": case "open_app": what = a.optString("name"); break;
            case "search": what = a.optString("where") + ": " + a.optString("query"); break;
            case "seek": case "split": what = a.optString("time") + " s"; break;
            case "watch": case "cut": what = (a.optString("from") + " - " + a.optString("to")); break;
            case "slide": what = a.optString("name") + " " + a.optString("value"); break;
            case "find": what = a.optString("text"); break;
            case "scroll": what = a.optString("dir"); break;
            case "player": what = (a.optString("do") + " " + a.optString("value")).trim(); break;
            case "wait": case "read": case "look": case "back": case "home": case "recents": case "done": case "ask": break;
            default:
                what = a.optString("target");
                if (what.isEmpty() && a.has("x")) what = a.optString("x") + "," + a.optString("y");
        }
        return (t + " " + cut(what, 80)).trim();
    }

    // ---------- Cara yang pernah berhasil ----------

    synchronized void learn(String task, String way) {
        if (way.isEmpty() || words(task).size() < 2) return;
        try {
            JSONArray old = list("ways"), now = new JSONArray();
            now.put(new JSONObject().put("task", cut(task, 200)).put("way", cut(way, 900)));
            for (int i = 0; i < old.length() && now.length() < WAYS; i++)
                if (alike(old.getJSONObject(i).optString("task"), task) < .95) now.put(old.get(i)); // yang sama persis diganti yang terbaru
            p.edit().putString("ways", now.toString()).apply();
        } catch (JSONException ignored) {}
    }

    /** Langkah dari tugas paling mirip yang pernah berhasil, atau "". */
    synchronized String recall(String task) {
        JSONArray l = list("ways");
        String best = "";
        double top = .5;
        for (int i = 0; i < l.length(); i++) {
            JSONObject o = l.optJSONObject(i);
            if (o == null) continue;
            double v = alike(o.optString("task"), task);
            if (v > top) { top = v; best = "\"" + o.optString("task") + "\" was finished with: " + o.optString("way"); }
        }
        return best;
    }

    // ---------- Cara cepat: langkah persis dari tugas yang sama ----------

    private static String same(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{Nd}]+", " ").trim(); }

    synchronized void learnFast(String task, JSONArray steps, String end, String app, JSONArray marks) {
        dropFast(task);
        try {
            JSONArray old = list("fast"), now = new JSONArray();
            now.put(new JSONObject().put("task", cut(task, 200)).put("steps", steps).put("end", cut(end, 300)).put("app", app).put("marks", marks));
            for (int i = 0; i < old.length() && now.length() < WAYS; i++) now.put(old.get(i));
            p.edit().putString("fast", now.toString()).apply();
        } catch (JSONException ignored) {}
    }

    synchronized JSONObject fast(String task) {
        JSONArray l = list("fast");
        for (int i = 0; i < l.length(); i++) { JSONObject o = l.optJSONObject(i); if (o != null && same(o.optString("task")).equals(same(task))) return o; }
        return null;
    }

    synchronized void dropFast(String task) {
        JSONArray old = list("fast"), now = new JSONArray();
        for (int i = 0; i < old.length(); i++) { JSONObject o = old.optJSONObject(i); if (o != null && !same(o.optString("task")).equals(same(task))) now.put(o); }
        p.edit().putString("fast", now.toString()).apply();
    }

    /** Hapus catatan satu tugas, termasuk cara yang dipelajari darinya. */
    synchronized void forget(String task) {
        SharedPreferences.Editor e = p.edit();
        for (String k : new String[]{"logs", "ways", "fast"}) {
            JSONArray old = list(k), now = new JSONArray();
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.optJSONObject(i);
                if (o != null && !o.optString("task").equals(cut(task, 200))) now.put(o);
            }
            e.putString(k, now.toString());
        }
        e.apply();
    }

    void clear() { p.edit().clear().apply(); }
    int known() { return list("ways").length(); }

    private JSONArray list(String k) {
        try { return new JSONArray(p.getString(k, "[]")); } catch (JSONException e) { return new JSONArray(); }
    }

    private static Set<String> words(String s) {
        Set<String> out = new HashSet<>();
        for (String w : s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{Nd}]+"))
            if (w.length() > 1 && !w.matches("tolong|coba|dan|lalu|yang|di|ke|dari|ya|dong|aku|saya|the|a|to")) out.add(w);
        return out;
    }

    /** Bagian kata yang sama, 0 sampai 1. */
    static double alike(String a, String b) {
        Set<String> x = words(a), y = words(b), both = new HashSet<>(x), all = new HashSet<>(x);
        both.retainAll(y);
        all.addAll(y);
        return all.isEmpty() ? 0 : (double) both.size() / all.size();
    }

    static String cut(String s, int n) { return s.length() <= n ? s : s.substring(0, n) + "…"; }
}
