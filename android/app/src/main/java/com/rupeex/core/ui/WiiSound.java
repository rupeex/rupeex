package com.rupeex.core.ui;

import android.content.Context;
import android.media.MediaPlayer;

import com.rupeex.R;

/**
 * Sonidos cortos de la interfaz de RupeeX, en el espiritu de los menus de
 * consola clasica: un chispa al tocar y una campanita ascendente (original,
 * sintetica) cuando el pack queda listo. Sin respetar el modo silencio del
 * sistema seria intrusivo: si el volumen de multimedia esta a cero no suena.
 */
public final class WiiSound {

    private WiiSound() {}

    /** Campanita suave al terminar de crear el pack. */
    public static void playReady(Context ctx) {
        play(ctx, R.raw.rupeex_ready);
    }

    /** Blip corto al seleccionar un juego o boton de donacion. */
    public static void click(Context ctx) {
        play(ctx, R.raw.rupeex_click);
    }

    private static void play(Context ctx, int resId) {
        try {
            MediaPlayer mp = MediaPlayer.create(ctx.getApplicationContext(), resId);
            if (mp == null) return;
            mp.setOnCompletionListener(MediaPlayer::release);
            mp.setOnErrorListener((p, what, extra) -> {
                p.release();
                return true;
            });
            mp.start();
        } catch (Throwable ignored) {
            // El sonido es adorno: nunca debe romper la pantalla.
        }
    }
}
