package id.terjun.agent;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Tombol "Kembali ke XC27" di halaman login. Hanya membuka aplikasi; tidak membaca data apa pun dari browser. */
public class ReturnActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }
}
