package id.terjun.agent;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Setelan. API key dienkripsi dengan kunci di Android Keystore. */
final class Store {
    static final class Provider {
        final String id, name, base, keyUrl;
        Provider(String id, String name, String base, String keyUrl) { this.id = id; this.name = name; this.base = base; this.keyUrl = keyUrl; }
    }
    static final Provider[] PROVIDERS = {
            new Provider("chatgpt", "ChatGPT (login)", "chatgpt://plan", ""),
            new Provider("huggingface", "Hugging Face (login)", "https://router.huggingface.co/v1", ""),
            new Provider("deepseek", "DeepSeek via Hugging Face", "https://router.huggingface.co/v1", ""),
            new Provider("gemini", "Google Gemini (API key)", "https://generativelanguage.googleapis.com/v1beta/openai", "https://aistudio.google.com/apikey"),
            new Provider("openai", "OpenAI (API key)", "https://api.openai.com/v1", "https://platform.openai.com/api-keys"),
            new Provider("claude", "Anthropic Claude (API key)", "https://api.anthropic.com/v1", "https://platform.claude.com/keys/api-keys"),
            new Provider("grok", "xAI Grok (API key)", "https://api.x.ai/v1", "https://console.x.ai"),
            new Provider("deepseek_api", "DeepSeek (API key)", "https://api.deepseek.com", "https://platform.deepseek.com/api_keys"),
            new Provider("qwen", "Qwen (API key)", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1", "https://www.alibabacloud.com/help/en/model-studio/get-api-key"),
            new Provider("kimi", "Kimi (API key)", "https://api.moonshot.ai/v1", "https://platform.kimi.ai/console/api-keys"),
            new Provider("custom", "9Router atau alamat lain", "", ""),
    };
    private static final String ALIAS = "terjun";
    final SharedPreferences p;

    Store(Context c) {
        p = c.getSharedPreferences("config", Context.MODE_PRIVATE);
        if (!p.contains("provider")) migrate();
        if (p.contains("key_enc_openrouter") || text("provider").startsWith("or_") || text("provider").equals("openrouter")) dropRouter();
        // Model Live hanya untuk percakapan suara. Kosongkan, supaya XC27 memilih yang benar saat dibuka.
        for (String k : new String[]{"model_gemini", "backup_gemini"})
            if (text(k).toLowerCase(java.util.Locale.ROOT).matches(".*(^|[^a-z0-9])(live|tts)([^a-z0-9]|$).*")) p.edit().remove(k).commit();
    }

    /** OpenRouter sudah dihapus: buang key dan setelannya dari HP. */
    private void dropRouter() {
        SharedPreferences.Editor e = p.edit().remove("key_enc_openrouter");
        for (String k : p.getAll().keySet())
            if (k.equals("model_openrouter") || k.equals("backup_openrouter") || k.startsWith("model_or_") || k.startsWith("backup_or_")) e.remove(k);
        String now = text("provider");
        if (now.equals("openrouter") || now.startsWith("or_")) e.putString("provider", PROVIDERS[0].id);
        e.commit();
    }

    /** Versi 0.5 hanya punya satu alamat, key, dan model. */
    private void migrate() {
        String old = p.getString("base", PROVIDERS[0].base), id = "custom";
        if (old.contains("openrouter.ai")) {
            p.edit().putString("provider", PROVIDERS[0].id).remove("base").remove("model").remove("backup").remove("key_enc").remove("key").commit();
            return;
        }
        for (Provider x : PROVIDERS) if (x.base.equals(old)) id = x.id;
        SharedPreferences.Editor e = p.edit().putString("provider", id).putString("model_" + id, text("model"))
                .putString("backup_" + id, text("backup")).putString("key_enc_" + id, text("key_enc"))
                .remove("base").remove("model").remove("backup").remove("key_enc").remove("key");
        if (id.equals("custom")) e.putString("base_custom", old);
        e.apply();
    }

    Provider provider() {
        String id = text("provider");
        for (Provider x : PROVIDERS) if (x.id.equals(id)) return x;
        return PROVIDERS[0];
    }
    /** AI ini sudah punya sesi, key, atau alamat. */
    boolean has(String id) { return id.equals("custom") ? !text("base_custom").isEmpty() : !text("key_enc_" + login(id)).isEmpty(); }
    void disconnect(String id) {
        setKey(id, "");
        if (id.equals("custom")) p.edit().remove("base_custom").apply();
    }

    void select(String id) { p.edit().putString("provider", id).apply(); }

    /** Mode "Jangan bayar": bawaannya menyala. Hanya AI yang tidak menagih per pemakaian yang boleh dihubungi. */
    boolean free() { return on("free_only", true); }
    /** ChatGPT memakai jatah paketnya, Gemini punya tingkat gratis, 9Router diatur pengguna sendiri. Hugging Face hanya memakai kredit akun, dan tidak bisa menagih tanpa kartu. Yang lain memotong saldo. */
    static boolean costs(String id) { return !id.equals("chatgpt") && !id.equals("gemini") && !id.equals("custom") && !login(id).equals("huggingface"); }
    boolean allowed(String id) { return !free() || !costs(id) || on("pay_ok_" + id, false); }
    /** Keterangan biaya yang tampil di daftar AI. */
    static String price(String id) {
        switch (id) {
            case "chatgpt": return "Jatah paket ChatGPT-mu";
            case "gemini": return "Gratis untuk model Flash dan Live";
            case "huggingface": case "deepseek": return "Kredit akun, tanpa kartu tidak ditagih";
            case "custom": return "Gratis atau berbayar, tergantung isinya";
            default: return "Berbayar, memotong saldo";
        }
    }
    /** Keterangan untuk satu model, menurut daftar harga Google (Desember 2026) untuk Gemini. */
    static String price(String id, String model) {
        if (!id.equals("gemini")) return price(id);
        String m = model.toLowerCase(java.util.Locale.ROOT);
        if (m.matches(".*(image|tts|veo|imagen|omni|transcri|genie).*")) return "Cek harganya dulu";
        if (m.matches(".*(flash|-live|helium|hydrogen).*")) return "Gratis";
        return m.matches(".*(pro|carbon|neon).*") ? "Berbayar" : "Cek harganya dulu";
    }

    static final String[] TIERS = {"Langganan", "Murah", "Gratis"};

    /** Tingkat 0 sampai 2: yang sudah dibayar dulu, lalu yang murah, lalu yang gratis. Bisa diubah pengguna. */
    int tier(String id) {
        int def = id.equals("chatgpt") ? 0 : id.equals("gemini") ? 2 : 1;
        return Math.max(0, Math.min(2, p.getInt("tier_" + id, def)));
    }

    /** Kedalaman berpikir Live lewat Gemini: "" berarti paling cepat. */
    static final String[] LEVELS = {"", "MEDIUM", "HIGH"};
    int liveMind() { return Math.max(0, Math.min(2, p.getInt("live_mind", 0))); }

    boolean smart() { return on("switch", false); }

    /** Istirahatkan AI yang gagal, supaya tugas berikutnya tidak membuang waktu mencobanya lagi. */
    void rest(String id, String why) {
        long min = why.equals("quota") ? 60 : why.equals("auth") ? 24 * 60 : 5;
        SharedPreferences.Editor e = p.edit();
        // Kuota dan izin milik akun, jadi semua AI yang memakai login yang sama ikut istirahat.
        for (Provider x : PROVIDERS)
            if (x.id.equals(id) || !why.equals("temporary") && login(x.id).equals(login(id))) e.putLong("rest_" + x.id, System.currentTimeMillis() + min * 60000);
        e.apply();
    }
    boolean resting(String id) { return p.getLong("rest_" + id, 0) > System.currentTimeMillis(); }

    String modelOf(String id) { return text("model_" + id); }

    /** Urutan AI untuk satu tugas; yang pertama adalah yang utama. Jangan dipanggil dari thread utama. */
    List<JSONObject> chain() throws JSONException {
        List<String> ids = new ArrayList<>();
        String now = provider().id;
        if (!smart()) ids.add(now);
        else {
            for (int pass = 0; pass < 2 && ids.isEmpty(); pass++) // bila semua sedang istirahat, coba semuanya lagi
                for (int t = 0; t < 3; t++) {
                    if (usable(now) && tier(now) == t && (pass == 1 || !resting(now))) ids.add(now); // pilihanmu didahulukan di tingkatnya
                    for (Provider x : PROVIDERS)
                        if (!x.id.equals(now) && usable(x.id) && tier(x.id) == t && (pass == 1 || !resting(x.id))) ids.add(x.id);
                }
            if (ids.isEmpty()) ids.add(now);
        }
        if (free()) {
            ids.removeIf(id -> !allowed(id));
            // Pilihanmu berbayar: pakai yang gratis kalau sudah terpasang.
            if (ids.isEmpty()) for (String id : new String[]{"chatgpt", "gemini", "custom"}) if (usable(id)) ids.add(id);
            if (ids.isEmpty()) throw new JSONException("BLOCKED");
        }
        List<JSONObject> out = new ArrayList<>();
        for (String id : ids) {
            String b = baseOf(id), k = freshKey(id);
            out.add(route(id, b, k, modelOf(id)));
            String second = text("backup_" + id);
            if (!second.isEmpty() && !second.equals(modelOf(id))) out.add(route(id, b, k, second));
        }
        return out;
    }

    static final String[] MINDS2 = {"", "claude-fable-5-2", "claude-opus-5-6", "claude-sonnet-5-6"};
    /** Otak kedua: Claude dengan key milik pengguna, atau null bila tidak dipilih. */
    JSONObject advisor() throws JSONException {
        String m = text("advisor");
        return m.isEmpty() || !has("claude") || !allowed("claude") ? null : route("claude", baseOf("claude"), key("claude"), m);
    }

    private boolean usable(String id) { return has(id) && !modelOf(id).isEmpty(); }

    private String baseOf(String id) {
        if (id.equals("custom")) return text("base_custom");
        for (Provider x : PROVIDERS) if (x.id.equals(id)) return x.base;
        return "";
    }

    static String nameOf(String id) {
        for (Provider x : PROVIDERS) if (x.id.equals(id)) return x.name.replaceAll(" \\((login|API key)\\)", "");
        return id;
    }

    /** Key yang siap dipakai. Untuk ChatGPT token diperbarui dulu bila hampir habis; jangan dipanggil dari thread utama. */
    String freshKey(String id) {
        if (!managed(id)) return key(id);
        String s = session(id);
        if (id.equals("chatgpt") || s.isEmpty()) return s; // Rust mengambil tokennya sendiri dari catatan sesi ChatGPT
        try { return new JSONObject(s).optString("access_token"); } catch (JSONException e) { return ""; }
    }

    /** Penyedia yang loginnya berupa sesi, bukan API key yang ditempel. */
    static boolean managed(String id) { return id.equals("chatgpt") || login(id).equals("huggingface"); }

    /** Akun yang dipakai AI ini. DeepSeek memakai login Hugging Face yang sama, jadi cukup login sekali. */
    static String login(String id) { return id.equals("deepseek") ? "huggingface" : id; }

    private static final Object SESSION = new Object();

    /** Satu per satu, karena refresh token selalu berganti dan yang lama langsung tidak berlaku. */
    String session(String id) {
        synchronized (SESSION) {
            String now = key(id);
            if (now.isEmpty()) return "";
            try {
                JSONObject r = new JSONObject(Native.chatgptRefresh(now));
                if (r.optBoolean("dead")) { setKey(id, ""); return ""; }
                if (!r.has("session")) return now; // gangguan jaringan: jangan buang sesinya
                String fresh = r.getJSONObject("session").toString();
                if (!new JSONObject(now).optString("access_token").equals(r.getJSONObject("session").optString("access_token"))) setKey(id, fresh);
                return fresh;
            } catch (JSONException e) {
                return now;
            }
        }
    }

    boolean saveSession(String ai, JSONObject s) {
        String id = login(ai);
        synchronized (SESSION) {
            // Identitas pendaftaran bukan rahasia dan dipakai lagi saat login berikutnya.
            p.edit().putString(id + "_client", s.optString("client_id")).putString(id + "_sub", s.optString("sub"))
                    .putString(id + "_email", s.optString("email")).apply();
            return setKey(id, s.toString());
        }
    }

    String savedClient(String ai) {
        String id = login(ai);
        try {
            return text(id + "_client").isEmpty() ? "{}"
                    : new JSONObject().put("client_id", text(id + "_client")).put("sub", text(id + "_sub")).toString();
        } catch (JSONException e) { return "{}"; }
    }

    /** Identitas dari login yang belum selesai, supaya percobaan berikutnya tidak mendaftar ulang. */
    void keepClient(String ai, String client) { if (!client.isEmpty() && !client.equals("null")) p.edit().putString(login(ai) + "_client", client).apply(); }

    void forgetClient(String ai) { String id = login(ai); p.edit().remove(id + "_client").remove(id + "_sub").remove(id + "_email").apply(); }

    /** true bila ChatGPT mengonfirmasi izinnya dicabut. */
    boolean logout(String id) {
        synchronized (SESSION) {
            String now = key(id);
            boolean ok = !now.isEmpty() && Native.chatgptRevoke(now);
            setKey(id, "");
            return ok;
        }
    }

    /** Penanda pemasangan ini, dibuat sekali. */
    String host() {
        String h = text("host");
        if (h.isEmpty()) { h = "urn:uuid:" + java.util.UUID.randomUUID(); p.edit().putString("host", h).commit(); }
        return h;
    }

    private static JSONObject route(String id, String base, String key, String model) throws JSONException {
        return new JSONObject().put("id", id).put("base", base).put("key", key).put("model", model);
    }

    private static boolean watching;

    /** Simpan jejak error terakhir di HP, supaya bisa disalin saat aplikasi dibuka lagi. */
    static synchronized void watchCrashes(Context c) {
        if (watching) return;
        watching = true;
        SharedPreferences p = c.getApplicationContext().getSharedPreferences("crash", Context.MODE_PRIVATE);
        Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            String s = android.util.Log.getStackTraceString(e);
            p.edit().putString("last", s.substring(0, Math.min(6000, s.length()))).commit();
            if (old != null) old.uncaughtException(t, e);
        });
    }

    // Alamat, model, dan key disimpan terpisah per penyedia, jadi key tidak pernah terkirim ke penyedia lain.
    String base() { Provider x = provider(); return x.id.equals("custom") ? text("base_custom") : x.base; }
    String model() { return text("model_" + provider().id); }
    String backup() { return text("backup_" + provider().id); }
    /** 0 santai, 1 cepat, 2 tercepat. */
    int speed() { return p.getInt("speed", on("fast", true) ? 1 : 0); }
    /** Lama gerak kursor dalam milidetik; 0 berarti kursor disembunyikan. */
    int cursorMs() { return new int[]{0, 550, 280, 130}[Math.max(0, Math.min(3, p.getInt("cursor", 2)))]; }

    String text(String k) { return p.getString(k, ""); }
    boolean on(String k, boolean def) { return p.getBoolean(k, def); }
    boolean ready() {
        if (smart()) for (Provider x : PROVIDERS) if (usable(x.id)) return true;
        return !base().isEmpty() && !model().isEmpty() && (!managed() || connected(provider().id)); }

    /** Memakai paket ChatGPT lewat login resmi; "key"-nya berisi catatan sesi, bukan untuk ditampilkan. */
    boolean plan() { return provider().id.equals("chatgpt"); }
    boolean managed() { return managed(provider().id); }
    boolean connected(String id) { return !text("key_enc_" + login(id)).isEmpty(); }

    String key() { return key(provider().id); }
    /** Live lewat Gemini hanya bila key-nya ada dan dipilih; selain itu lewat pengenal suara HP. */
    boolean geminiLive() { return on("live_gemini", true) && !geminiKey().isEmpty(); }
    String geminiKey() { return key("gemini"); }

    private String key(String id) {
        String s = text("key_enc_" + login(id));
        if (s.isEmpty()) return "";
        try {
            byte[] b = Base64.decode(s, Base64.NO_WRAP);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, b, 0, 12));
            return new String(c.doFinal(b, 12, b.length - 12), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return ""; // kunci Keystore hilang: pengguna login lagi
        }
    }

    /** false bila Keystore gagal; key lalu tidak disimpan sama sekali. */
    boolean setKey(String key) { return setKey(provider().id, key); }

    private boolean setKey(String id, String key) {
        String name = "key_enc_" + login(id);
        SharedPreferences.Editor e = p.edit();
        for (Provider x : PROVIDERS) if (login(x.id).equals(login(id))) e.remove("rest_" + x.id);
        boolean ok = true;
        if (key.isEmpty()) e.remove(name);
        else try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, secret());
            byte[] iv = c.getIV(), body = c.doFinal(key.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + body.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(body, 0, all, iv.length, body.length);
            e.putString(name, Base64.encodeToString(all, Base64.NO_WRAP));
        } catch (Exception x) {
            e.remove(name);
            ok = false;
        }
        e.commit(); // langsung ditulis: refresh token lama sudah tidak berlaku
        return ok;
    }

    private static SecretKey secret() throws GeneralSecurityException, java.io.IOException {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
        if (k != null) return k;
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }

    List<String> recent() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(p.getString("recent", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (JSONException ignored) {}
        return out;
    }

    /** null menghapus semuanya. */
    void forget(String task) {
        List<String> l = recent();
        if (task == null) l.clear(); else l.remove(task);
        p.edit().putString("recent", new JSONArray(l).toString()).apply();
    }

    void remember(String task) {
        List<String> l = recent();
        l.remove(task);
        l.add(0, task);
        p.edit().putString("recent", new JSONArray(l.subList(0, Math.min(12, l.size()))).toString()).apply();
    }
}
