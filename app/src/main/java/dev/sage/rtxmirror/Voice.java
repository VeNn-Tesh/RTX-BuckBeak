package dev.sage.rtxmirror;

import android.content.Context;
import android.media.AudioAttributes;
import android.speech.tts.TextToSpeech;
import java.util.Locale;

/**
 * Spoken prompts (turns, arrival, warnings) through whatever audio the phone uses: a helmet headset when one is connected.
 * Off unless switched on in Settings.
 */
public final class Voice {
    private Voice() {}
    private static TextToSpeech tts;
    private static boolean ready;
    private static Context app;

    public static void init(Context c) { app = c.getApplicationContext(); }

    public static boolean on() { return app != null && app.getSharedPreferences("p", Context.MODE_PRIVATE).getBoolean("voice", false); }

    public static void say(String text) {
        if (!on() || text == null) return;
        if (tts == null) {
            tts = new TextToSpeech(app, st -> {
                ready = st == TextToSpeech.SUCCESS;
                if (ready) {
                    tts.setLanguage(new Locale("en", "IN"));
                    tts.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                    tts.speak(text, TextToSpeech.QUEUE_ADD, null, "rtx");
                } else L.i("Voice: text to speech is not available on this phone");
            });
            return;
        }
        if (ready) tts.speak(text, TextToSpeech.QUEUE_ADD, null, "rtx");
    }

    /** "In 200 metres, turn left" style distance. */
    public static String dist(int m) {
        if (m >= 1000) return String.format(Locale.US, "%.1f kilometres", m / 1000.0);
        return (m >= 100 ? (m / 50) * 50 : Math.max(10, (m / 10) * 10)) + " metres";
    }
}
