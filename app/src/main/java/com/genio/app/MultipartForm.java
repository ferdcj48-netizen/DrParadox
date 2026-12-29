package com.genio.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.json.JSONArray;

/** Monta o formulario do FLUX.2: texto, tamanho e ate quatro fotos de referencia. */
final class MultipartForm {
    private MultipartForm() { }

    static byte[] build(String mark, String prompt, int width, int height, JSONArray images) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        field(out, mark, "prompt", prompt);
        field(out, mark, "width", String.valueOf(width));
        field(out, mark, "height", String.valueOf(height));
        for (int i = 0; i < images.length() && i < 4; i++) {
            text(out, "--" + mark + "\r\nContent-Disposition: form-data; name=\"input_image_" + i
                    + "\"; filename=\"foto" + i + ".jpg\"\r\nContent-Type: image/jpeg\r\n\r\n");
            out.write(Base64.getDecoder().decode(images.optString(i)));
            text(out, "\r\n");
        }
        text(out, "--" + mark + "--\r\n");
        return out.toByteArray();
    }

    private static void field(ByteArrayOutputStream out, String mark, String name, String value) throws IOException {
        text(out, "--" + mark + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n");
    }

    private static void text(ByteArrayOutputStream out, String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.UTF_8));
    }
}
