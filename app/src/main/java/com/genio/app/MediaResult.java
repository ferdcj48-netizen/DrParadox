package com.genio.app;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Acha a imagem ou o video na resposta do Gemini, nos formatos generateContent e interactions. */
final class MediaResult {
    String data;
    String uri = "";
    String mime = "";
    String id;
    String text = "";

    MediaResult(JSONObject j) {
        id = j.optString("id");
        JSONArray cands = j.optJSONArray("candidates");
        for (int i = 0; cands != null && i < cands.length(); i++) {
            JSONObject content = cands.optJSONObject(i).optJSONObject("content");
            JSONArray parts = content == null ? null : content.optJSONArray("parts");
            for (int k = 0; parts != null && k < parts.length(); k++) {
                JSONObject p = parts.optJSONObject(k);
                if (p == null || p.optBoolean("thought")) continue;
                JSONObject in = p.optJSONObject("inlineData");
                if (in != null) take(in.optString("data"), "", in.optString("mimeType"));
                text += p.optString("text");
            }
        }
        JSONArray steps = j.optJSONArray("steps");
        for (int i = 0; steps != null && i < steps.length(); i++) {
            JSONObject s = steps.optJSONObject(i);
            if (s == null || !"model_output".equals(s.optString("type"))) continue;
            JSONArray content = s.optJSONArray("content");
            for (int k = 0; content != null && k < content.length(); k++) {
                JSONObject p = content.optJSONObject(k);
                if (p == null) continue;
                String type = p.optString("type");
                if ("video".equals(type) || "image".equals(type)) {
                    take(p.optString("data"), p.optString("uri"), p.optString("mime_type"));
                }
                text += p.optString("text");
            }
        }
    }

    private void take(String d, String u, String m) {
        if (!d.isEmpty()) data = d;
        uri = u;
        mime = m;
    }

    /** So o identificador: o download usa sempre o endereco fixo do Google. */
    String fileId() {
        Matcher m = Pattern.compile("files/([A-Za-z0-9_-]+)").matcher(uri);
        return m.find() ? m.group(1) : null;
    }
}
