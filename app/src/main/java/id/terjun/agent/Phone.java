package id.terjun.agent;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Process;

import java.util.Locale;

/** Kekhasan merek HP yang memengaruhi cara membuka aplikasi. */
final class Phone {
    private Phone() {}

    static boolean xiaomi() {
        String m = (Build.MANUFACTURER + " " + Build.BRAND).toLowerCase(Locale.ROOT);
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco");
    }

    /** Xiaomi punya izin sendiri (nomor 10021) untuk membuka layar dari latar belakang. Tanpa izin itu, perintah buka gagal diam-diam. */
    static boolean blocksOpening(Context c) {
        if (!xiaomi()) return false;
        try {
            Object mode = AppOpsManager.class.getMethod("checkOpNoThrow", int.class, int.class, String.class)
                    .invoke(c.getSystemService(AppOpsManager.class), 10021, Process.myUid(), c.getPackageName());
            return !Integer.valueOf(AppOpsManager.MODE_ALLOWED).equals(mode);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false; // tidak bisa diperiksa: jangan menuduh, hasilnya dilihat saat membuka aplikasi
        }
    }

    static Intent permissions(Context c) {
        return new Intent("miui.intent.action.APP_PERM_EDITOR")
                .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                .putExtra("extra_pkgname", c.getPackageName());
    }

    /** Paket browser bawaan, atau null bila pengguna belum memilih satu. */
    static String browser(Context c) {
        ResolveInfo r = c.getPackageManager().resolveActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE),
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        if (r == null || r.activityInfo.packageName.equals("android") || r.activityInfo.name.contains("Resolver")) return null;
        return r.activityInfo.packageName;
    }
}
