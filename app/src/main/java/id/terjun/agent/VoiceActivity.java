package id.terjun.agent;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.widget.Toast;

import java.util.ArrayList;

/** Layar transparan yang memanggil pengenal suara HP, lalu mengembalikan teksnya ke AgentService. */
public class VoiceActivity extends Activity {
    private boolean sent;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (b != null) return;
        try {
            startActivityForResult(intent(AgentService.words()), 1);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "HP ini tidak punya layanan pengenal suara.", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    /** words: nama aplikasi dan kata panggilan, supaya lebih sering tertangkap benar (Android 13 ke atas). */
    static Intent intent(ArrayList<String> words) {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
        if (Build.VERSION.SDK_INT >= 33 && !words.isEmpty()) i.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, words);
        return i;
    }

    static String read(int result, Intent data) {
        ArrayList<String> r = all(result, data);
        return r.isEmpty() ? null : r.get(0);
    }

    static ArrayList<String> all(int result, Intent data) {
        ArrayList<String> r = result != RESULT_OK || data == null ? null
                : data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        return r == null ? new ArrayList<>() : r;
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        finish();
        deliver(all(res, data)); // jangan menunggu onDestroy, Android bisa menundanya beberapa detik
    }

    private void deliver(ArrayList<String> text) {
        if (sent) return;
        sent = true;
        AgentService s = AgentService.instance;
        if (s != null) s.onVoice(text);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (isFinishing()) deliver(new ArrayList<>());
    }
}
