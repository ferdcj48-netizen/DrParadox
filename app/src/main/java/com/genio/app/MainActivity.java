package com.genio.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/** Casca Android: a tela fica em assets/index.html; aqui ficam microfone, voz, rede e chaves. */
public class MainActivity extends Activity {
    private static final int REQ_MIC = 1;
    private static final int REQ_FILE = 2;
    private static final String NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS";
    static volatile MainActivity current;
    private ValueCallback<Uri[]> fileCallback;
    private boolean wantsService;
    private boolean serviceOn;
    private String aiName = "";
    private Watcher watcher;
    private WebView web;
    private TextToSpeech tts;
    private boolean ttsReady;
    private SpeechRecognizer recognizer;
    private SharedPreferences keys;
    private SharedPreferences data;
    private final ConcurrentHashMap<String, HttpURLConnection> running = new ConcurrentHashMap<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        current = this;
        keys = getSharedPreferences("keys", Context.MODE_PRIVATE);
        data = getSharedPreferences("data", Context.MODE_PRIVATE);
        web = new WebView(this);
        web.setBackgroundColor(0xFF07070F);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setTextZoom(100);
        web.getSettings().setMediaPlaybackRequiresUserGesture(false);
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                try {
                    startActivityForResult(p.createIntent(), REQ_FILE);
                } catch (RuntimeException e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");

        tts = new TextToSpeech(this, status -> ttsReady = status == TextToSpeech.SUCCESS);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { emit("ttsDone", id); }
            @Override public void onError(String id) { emit("ttsDone", id); }
        });
    }

    @Override
    protected void onActivityResult(int req, int result, Intent d) {
        super.onActivityResult(req, result, d);
        if (req != REQ_FILE || fileCallback == null) return;
        fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, d));
        fileCallback = null;
    }

    void emit(String event, String data) {
        runOnUiThread(() -> {
            if (web != null) {
                web.evaluateJavascript("onNative(" + JSONObject.quote(event) + "," + JSONObject.quote(data) + ")", null);
            }
        });
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /** Escuta so o volume do microfone enquanto a IA fala; nada e gravado nem enviado. */
    private class Watcher extends Thread {
        volatile boolean on = true;
        volatile float margin;

        Watcher(float margin) { this.margin = margin; }

        @Override
        public void run() {
            AudioRecord rec = null;
            AcousticEchoCanceler aec = null;
            NoiseSuppressor ns = null;
            boolean spoke = false;
            try {
                int min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 6400));
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) return;
                if (AcousticEchoCanceler.isAvailable()) aec = AcousticEchoCanceler.create(rec.getAudioSessionId());
                if (aec != null) aec.setEnabled(true);
                if (NoiseSuppressor.isAvailable()) ns = NoiseSuppressor.create(rec.getAudioSessionId());
                if (ns != null) ns.setEnabled(true);
                rec.startRecording();
                VoiceGate gate = new VoiceGate();
                short[] frame = new short[320];
                while (on) {
                    int n = rec.read(frame, 0, frame.length);
                    if (n <= 0) return;
                    if (gate.feed(frame, n, margin)) {
                        spoke = on;
                        return;
                    }
                }
            } catch (RuntimeException e) {
                // Sem acesso ao microfone agora: a fala segue sem interrupcao.
            } finally {
                if (aec != null) aec.release();
                if (ns != null) ns.release();
                if (rec != null) rec.release();
                if (spoke) emit("barge", "");
            }
        }
    }

    private void stopWatcher() {
        Watcher w = watcher;
        watcher = null;
        if (w == null) return;
        w.on = false;
        try {
            w.join(300);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void stopVoiceService() {
        wantsService = false;
        if (serviceOn) stopService(new Intent(this, VoiceService.class));
        serviceOn = false;
    }

    private void startListening() {
        boolean mic = granted(Manifest.permission.RECORD_AUDIO);
        boolean askNotice = Build.VERSION.SDK_INT >= 33 && wantsService
                && !granted(NOTIFICATIONS) && !data.getBoolean("askedNotice", false);
        if (!mic || askNotice) {
            ArrayList<String> ask = new ArrayList<>();
            if (!mic) ask.add(Manifest.permission.RECORD_AUDIO);
            if (askNotice) {
                ask.add(NOTIFICATIONS);
                data.edit().putBoolean("askedNotice", true).apply();
            }
            requestPermissions(ask.toArray(new String[0]), REQ_MIC);
            return;
        }
        // O servico precisa comecar com o app na tela; depois disso o microfone segue fora dele.
        if (wantsService && !serviceOn) {
            try {
                serviceOn = startService(new Intent(this, VoiceService.class).putExtra("name", aiName)) != null;
            } catch (RuntimeException e) {
                serviceOn = false;
            }
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            emit("sttError", "unavailable");
            return;
        }
        stopListening();
        stopWatcher();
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
        if (granted(Manifest.permission.RECORD_AUDIO)) startListening();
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
        if (serviceOn) return;
        stopWatcher();
        stopListening();
        if (tts != null) tts.stop();
        emit("paused", "");
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        stopVoiceService();
        stopWatcher();
        stopListening();
        if (tts != null) tts.shutdown();
        WebView w = web;
        web = null;
        if (w != null) w.destroy();
        super.onDestroy();
    }

    private static String read(InputStream in) throws java.io.IOException {
        return new String(readBytes(in), StandardCharsets.UTF_8);
    }

    private static byte[] readBytes(InputStream in) throws java.io.IOException {
        if (in == null) return new byte[0];
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private class Bridge {
        @JavascriptInterface public void listen() { runOnUiThread(() -> startListening()); }

        /** Liga ou desliga a conversa por voz; com background, ela continua fora do app. */
        @JavascriptInterface public void voice(boolean on, boolean background, String name) {
            runOnUiThread(() -> {
                aiName = name;
                if (on && background) wantsService = true;
                else stopVoiceService();
            });
        }

        @JavascriptInterface public void watch(boolean on, float margin) {
            runOnUiThread(() -> {
                if (!on) {
                    stopWatcher();
                } else if (watcher != null && watcher.isAlive()) {
                    watcher.margin = margin;
                } else if (granted(Manifest.permission.RECORD_AUDIO)) {
                    watcher = new Watcher(margin);
                    watcher.start();
                }
            });
        }

        @JavascriptInterface public void status(String text) {
            runOnUiThread(() -> { if (serviceOn) VoiceService.update(text); });
        }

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
            tts.stop();
        }

        /** Poe uma frase na fila de voz do celular; avisa "ttsDone" com o mesmo id no fim. */
        @JavascriptInterface public void say(String id, String text, float pitch, float rate, String voice) {
            if (!ttsReady || tts.setLanguage(new Locale("pt", "BR")) < 0) {
                emit("ttsError", "");
                return;
            }
            for (Voice v : ptVoices()) if (v.getName().equals(voice)) tts.setVoice(v);
            tts.setPitch(pitch);
            tts.setSpeechRate(rate);
            String t = text.length() > 3500 ? text.substring(0, 3500) : text;
            if (tts.speak(t, TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) emit("ttsError", "");
        }

        @JavascriptInterface public void cancel(String id) {
            HttpURLConnection c = running.remove(id);
            if (c != null) new Thread(c::disconnect).start();
        }

        /**
         * Envia o POST; "{{KEY}}" nos cabecalhos vira a chave guardada, que nunca passa pela tela.
         * Com stream, cada linha "data:" vira um evento "chunk" assim que chega.
         */
        @JavascriptInterface public void request(String id, String provider, String url, String headers, String body, boolean stream) {
            new Thread(() -> {
                int status = 0;
                String result;
                try {
                    if (!url.startsWith("https://")) throw new java.io.IOException("Use um endereço https://");
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    running.put(id, c);
                    c.setInstanceFollowRedirects(false);
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(60000);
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
                    if (code >= 400) result = read(c.getErrorStream());
                    else if (stream) result = readEvents(id, c.getInputStream());
                    else if (String.valueOf(c.getContentType()).startsWith("audio/")) {
                        result = "{\"audio\":\"" + java.util.Base64.getEncoder().encodeToString(readBytes(c.getInputStream())) + "\"}";
                    } else result = read(c.getInputStream());
                    status = code;
                } catch (Exception e) {
                    result = String.valueOf(e.getMessage());
                }
                running.remove(id);
                send("http", id, status, result);
            }).start();
        }

        private String readEvents(String id, InputStream in) throws java.io.IOException {
            StringBuilder other = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.startsWith("data:")) send("chunk", id, 200, line.substring(5).trim());
                    else if (!line.startsWith("event:") && !line.startsWith(":")) other.append(line).append('\n');
                }
            }
            return other.toString();
        }

        private void send(String event, String id, int status, String body) {
            try {
                emit(event, new JSONObject().put("id", id).put("status", status).put("body", body).toString());
            } catch (org.json.JSONException e) {
                // Nao ocorre com textos e numeros inteiros.
            }
        }
    }
}
