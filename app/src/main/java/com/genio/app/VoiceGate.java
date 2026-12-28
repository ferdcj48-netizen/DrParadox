package com.genio.app;

/**
 * Decide se alguem comecou a falar por cima da IA. Aprende o nivel do eco que sobra
 * e dispara quando o som fica bem acima dele por cerca de um quarto de segundo.
 */
final class VoiceGate {
    private static final int WARMUP = 30;
    private static final int WINDOW = 20;
    private static final int NEEDED = 9;
    private static final double MIN_DB = -48;
    private double echo = -70;
    private int frames;
    private int recent;

    /** Recebe 20 ms de audio; devolve true quando detecta voz. */
    boolean feed(short[] pcm, int n, float margin) {
        double sum = 0;
        for (int i = 0; i < n; i++) sum += (double) pcm[i] * pcm[i];
        double db = 10 * Math.log10(sum / n / (32768.0 * 32768.0) + 1e-10);
        if (frames++ < WARMUP) {
            echo = Math.max(echo, db);
            return false;
        }
        boolean loud = db > Math.max(echo + margin, MIN_DB);
        if (loud) echo += 0.04;
        else if (db > echo) echo += (db - echo) * 0.04;
        else echo -= 0.02;
        recent = ((recent << 1) | (loud ? 1 : 0)) & ((1 << WINDOW) - 1);
        return Integer.bitCount(recent) >= NEEDED;
    }
}
