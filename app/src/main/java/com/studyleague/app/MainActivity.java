package com.studyleague.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.content.Intent;
import android.content.SharedPreferences;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Locale;

public class MainActivity extends Activity {

    static final int REQ_MIC = 101;
    static final int REQ_NOTIF = 102;

    private WebView web;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private Runnable pendingSpeech = null;

    private SpeechRecognizer recognizer = null;
    private int pendingListenId = -1;
    private String pendingLang = "en-US";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        web = new WebView(this);
        setContentView(web);

        WebSettings st = web.getSettings();
        st.setJavaScriptEnabled(true);
        st.setDomStorageEnabled(true);
        st.setAllowFileAccess(true);
        st.setMediaPlaybackRequiresUserGesture(false);

        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "Android");

        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true;
                if (pendingSpeech != null) {
                    pendingSpeech.run();
                    pendingSpeech = null;
                }
            }
        });
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {}
            @Override public void onDone(String id) { js("if(window.__tts)window.__tts();"); }
            @Override public void onError(String id) { js("if(window.__tts)window.__tts();"); }
        });

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }

        web.loadUrl("file:///android_asset/index.html");
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQ_MIC && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED
                && pendingListenId >= 0) {
            int id = pendingListenId;
            String lang = pendingLang;
            pendingListenId = -1;
            startListen(id, lang);
        }
    }

    @Override
    protected void onDestroy() {
        stopListen();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }

    // Gọi JavaScript trên giao diện chính
    private void js(final String code) {
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    // Gửi kết quả nhận dạng giọng nói về trang web
    private void deliver(int id, String type, String data) {
        js("if(window.__rec)window.__rec(" + id + ",'" + type + "'," + JSONObject.quote(data) + ");");
    }

    private void doSpeak(final String text, final float rate, final String lang,
                         final String want, final float pitch) {
        if (!ttsReady) {
            pendingSpeech = () -> doSpeak(text, rate, lang, want, pitch);
            return;
        }
        String[] parts = lang.split("-");
        Locale loc = parts.length > 1 ? new Locale(parts[0], parts[1]) : new Locale(lang);
        tts.setLanguage(loc);
        tts.setSpeechRate(rate);
        tts.setPitch(pitch);
        if (want != null && !want.isEmpty() && tts.getVoices() != null) {
            for (Voice v : tts.getVoices()) {
                if (v.getName().equals(want)) {
                    tts.setVoice(v);
                    break;
                }
            }
        }
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u" + System.nanoTime());
    }

    private void startListen(final int id, final String lang) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingListenId = id;
            pendingLang = lang;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            deliver(id, "error", "not-allowed");
            deliver(id, "end", "");
            return;
        }
        stopListen();
        recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle b) {}
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float rms) {}
            @Override public void onBufferReceived(byte[] buffer) {}
            @Override public void onEndOfSpeech() {}
            @Override public void onPartialResults(Bundle partial) {}
            @Override public void onEvent(int eventType, Bundle params) {}

            @Override
            public void onResults(Bundle results) {
                ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                String said = (list != null && !list.isEmpty()) ? list.get(0) : "";
                deliver(id, "result", said);
                deliver(id, "end", "");
            }

            @Override
            public void onError(int error) {
                deliver(id, "error", errorName(error));
                deliver(id, "end", "");
            }
        });

        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        recognizer.startListening(i);
    }

    private void stopListen() {
        if (recognizer != null) {
            recognizer.cancel();
            recognizer.destroy();
            recognizer = null;
        }
    }

    private String errorName(int error) {
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                return "no-speech";
            case SpeechRecognizer.ERROR_CLIENT:
                return "aborted";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                return "not-allowed";
            default:
                return "network";
        }
    }

    // Cầu nối: trang web gọi window.Android.<tên hàm>(...)
    class Bridge {

        @JavascriptInterface
        public void speak(final String text, final double rate, final String lang,
                          final String want, final double pitch) {
            runOnUiThread(() -> doSpeak(text, (float) rate, lang, want, (float) pitch));
        }

        @JavascriptInterface
        public void cancel() {
            runOnUiThread(() -> {
                if (tts != null) tts.stop();
                pendingSpeech = null;
            });
        }

        @JavascriptInterface
        public void listen(final int id, final String lang) {
            runOnUiThread(() -> startListen(id, lang));
        }

        @JavascriptInterface
        public void abort() {
            runOnUiThread(() -> stopListen());
        }

        // Trả về "bật,giờ,phút", ví dụ "1,20,0"
        @JavascriptInterface
        public String getReminder() {
            SharedPreferences p = getSharedPreferences("reminder", Context.MODE_PRIVATE);
            return (p.getBoolean("on", false) ? 1 : 0) + "," + p.getInt("h", 20) + "," + p.getInt("m", 0);
        }

        @JavascriptInterface
        public void setReminder(final boolean on, final int h, final int m) {
            runOnUiThread(() -> ReminderHelper.set(MainActivity.this, on, h, m));
        }
    }
}
