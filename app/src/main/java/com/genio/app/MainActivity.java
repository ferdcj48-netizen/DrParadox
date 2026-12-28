package com.genio.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Casca Android: a tela fica em assets/index.html; aqui ficam microfone, voz, rede e chaves. */
public class MainActivity extends Activity {
    private static final int REQ_MIC = 1;
    private WebView web;
    private TextToSpeech tts;
    private boolean ttsReady;
    private SpeechRecognizer recognizer;
    private SharedPreferences keys;
    private SharedPreferences data;
    private volatile String lastUtterance = "";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        keys = getSharedPreferences("keys", Context.MODE_PRIVATE);
        data = getSharedPreferences("data", Context.MODE_PRIVATE);
        web = new WebView(this);
        web.setBackgroundColor(0xFF101B26);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setTextZoom(100);
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");

        tts = new TextToSpeech(this, status -> ttsReady = status == TextToSpeech.SUCCESS);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { if (id.equals(lastUtterance)) emit("ttsDone", ""); }
            @Override public void onError(String id) { if (id.equals(lastUtterance)) emit("ttsDone", ""); }
        });
    }

    private void emit(String event, String data) {
        runOnUiThread(() -> {
            if (web != null) {
                web.evaluateJavascript("onNative(" + JSONObject.quote(event) + "," + JSONObject.quote(data) + ")", null);
            }
        });
    }

    private void startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            emit("sttError", "unavailable");
            return;
        }
        stopListening();
        recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle b) { emit("sttReady", ""); }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float rms) { emit("sttLevel", String.valueOf(rms)); }
            @Override public void onBufferReceived(byte[] b) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onError(int code) { emit("sttError", String.valueOf(code)); }
            @Override public void onResults(Bundle b) { emit("sttFinal", first(b)); }
            @Override public void onPartialResults(Bundle b) { emit("sttPartial", first(b)); }
            @Override public void onEvent(int type, Bundle b) { }
        });
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        recognizer.startListening(i);
    }

    private static String first(Bundle b) {
        ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return r == null || r.isEmpty() ? "" : r.get(0);
    }

    private void stopListening() {
        if (recognizer != null) {
            recognizer.destroy();
            recognizer = null;
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_MIC) return;
        if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) startListening();
        else emit("sttError", "denied");
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("onBack()", handled -> {
            if (!"true".equals(handled)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopListening();
        if (tts != null) tts.stop();
        emit("paused", "");
    }

    @Override
    protected void onDestroy() {
        stopListening();
        if (tts != null) tts.shutdown();
        WebView w = web;
        web = null;
        if (w != null) w.destroy();
        super.onDestroy();
    }

    private static String read(InputStream in) throws java.io.IOException {
        if (in == null) return "";
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private class Bridge {
        @JavascriptInterface public void listen() { runOnUiThread(() -> startListening()); }

        @JavascriptInterface public void stopListen() { runOnUiThread(() -> stopListening()); }

        @JavascriptInterface public String load(String name) { return data.getString(name, "null"); }

        @JavascriptInterface public void store(String name, String json) {
            data.edit().putString(name, json).commit();
        }

        @JavascriptInterface public void saveKey(String provider, String key) {
            keys.edit().putString(provider, key.trim()).apply();
        }

        @JavascriptInterface public boolean hasKey(String provider) {
            return !keys.getString(provider, "").isEmpty();
        }

        private ArrayList<Voice> ptVoices() {
            ArrayList<Voice> out = new ArrayList<>();
            try {
                Set<Voice> all = ttsReady ? tts.getVoices() : null;
                if (all != null) for (Voice v : all) {
                    boolean missing = v.getFeatures() != null
                            && v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED);
                    if (!missing && "BR".equals(v.getLocale().getCountry())) out.add(v);
                }
            } catch (RuntimeException e) {
                // Alguns motores de voz falham ao listar; usa a voz padrao.
            }
            out.sort((a, b) -> a.getName().compareTo(b.getName()));
            return out;
        }

        @JavascriptInterface public String voices() {
            JSONArray a = new JSONArray();
            for (Voice v : ptVoices()) a.put(v.getName());
            return a.toString();
        }

        @JavascriptInterface public void stopSpeak() {
            lastUtterance = "";
            tts.stop();
        }

        @JavascriptInterface public void speak(String text, float pitch, float rate, String voice) {
            if (!ttsReady || tts.setLanguage(new Locale("pt", "BR")) < 0) {
                emit("ttsError", "");
                return;
            }
            for (Voice v : ptVoices()) if (v.getName().equals(voice)) tts.setVoice(v);
            tts.setPitch(pitch);
            tts.setSpeechRate(rate);
            ArrayList<String> parts = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            for (String s : text.split("(?<=[.!?\\n])\\s+")) {
                while (s.length() > 3000) { parts.add(s.substring(0, 3000)); s = s.substring(3000); }
                if (cur.length() + s.length() > 500 && cur.length() > 0) { parts.add(cur.toString()); cur.setLength(0); }
                cur.append(s).append(' ');
            }
            if (cur.length() > 0) parts.add(cur.toString());
            String base = "u" + System.nanoTime() + "-";
            lastUtterance = base + (parts.size() - 1);
            for (int i = 0; i < parts.size(); i++) {
                int mode = i == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
                if (tts.speak(parts.get(i), mode, null, base + i) != TextToSpeech.SUCCESS) {
                    emit("ttsError", "");
                    return;
                }
            }
        }

        /** Envia o POST; "{{KEY}}" nos cabecalhos vira a chave guardada, que nunca passa pela tela. */
        @JavascriptInterface public void post(String id, String provider, String url, String headers, String body) {
            new Thread(() -> {
                JSONObject out = new JSONObject();
                try {
                    out.put("id", id);
                    HttpURLConnection c = null;
                    try {
                        if (!url.startsWith("https://")) throw new java.io.IOException("Use um endereço https://");
                        c = (HttpURLConnection) new URL(url).openConnection();
                        c.setInstanceFollowRedirects(false);
                        c.setConnectTimeout(20000);
                        c.setReadTimeout(120000);
                        c.setRequestMethod("POST");
                        c.setDoOutput(true);
                        c.setRequestProperty("Content-Type", "application/json");
                        JSONObject h = new JSONObject(headers);
                        for (Iterator<String> it = h.keys(); it.hasNext(); ) {
                            String k = it.next();
                            c.setRequestProperty(k, h.getString(k).replace("{{KEY}}", keys.getString(provider, "")));
                        }
                        try (OutputStream o = c.getOutputStream()) {
                            o.write(body.getBytes(StandardCharsets.UTF_8));
                        }
                        int code = c.getResponseCode();
                        out.put("status", code);
                        out.put("body", read(code < 400 ? c.getInputStream() : c.getErrorStream()));
                    } catch (Exception e) {
                        out.put("status", 0);
                        out.put("body", String.valueOf(e.getMessage()));
                    } finally {
                        if (c != null) c.disconnect();
                    }
                } catch (org.json.JSONException e) {
                    return;
                }
                emit("http", out.toString());
            }).start();
        }
    }
}
