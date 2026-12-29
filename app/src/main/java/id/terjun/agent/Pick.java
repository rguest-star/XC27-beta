package id.terjun.agent;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Memilih model bawaan yang cepat dan bisa membaca gambar untuk tiap AI. */
final class Pick {
    private Pick() {}
    private static final Pattern VERSION = Pattern.compile("(?<!\\d)(\\d{1,2})(?:[.-](\\d{1,2}))?(?!\\d)");
    private static final Pattern SPECIAL = Pattern.compile("(?i)live|tts|image|imagine|audio|embed|transcrib|translate|robotics|computer|code|coder|customtools|search|realtime|video|omni|exp");

    /** null bila tidak yakin; saat itu pengguna memilih sendiri. */
    static String best(String id, String[] names) {
        if (id.equals("chatgpt")) return names.length > 0 ? names[0] : null; // urutan dari server: yang disarankan di depan
        Pattern want;
        switch (id) {
            case "gemini": want = Pattern.compile("(?i)^gemini-[\\d.]+-flash(-preview.*)?$"); break;
            case "openai": want = Pattern.compile("(?i)^gpt-[\\d.]+-mini$"); break;
            case "claude": want = Pattern.compile("(?i)haiku"); break;
            case "grok": want = Pattern.compile("(?i)^grok-[\\d.]+(-fast.*)?$"); break;
            case "qwen": want = Pattern.compile("(?i)^qwen[\\d.]*-vl-(plus|flash)$"); break;
            case "kimi": want = Pattern.compile("(?i)^kimi-k[\\d.]+$"); break;
            case "huggingface": want = Pattern.compile("(?i)qwen[\\d.]*-vl"); break;
            case "deepseek": want = Pattern.compile("(?i)/deepseek-v[\\d.]+-flash$"); break;
            case "deepseek_api": want = Pattern.compile("(?i)^deepseek-flash$"); break;
            default: return null;
        }
        String best = null;
        double top = -1;
        for (String n : names) {
            if (!want.matcher(n).find() || SPECIAL.matcher(n).find()) continue;
            double v = version(n);
            if (v > top || v == top && n.length() < best.length()) { top = v; best = n; }
        }
        return best;
    }

    private static double version(String n) {
        Matcher m = VERSION.matcher(n);
        if (!m.find()) return 0;
        return Integer.parseInt(m.group(1)) + (m.group(2) == null ? 0 : Integer.parseInt(m.group(2)) / 100.0);
    }
}
