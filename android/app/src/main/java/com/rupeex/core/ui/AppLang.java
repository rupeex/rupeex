package com.rupeex.core.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import java.util.Locale;

/**
 * Idioma de la app elegido en Ajustes (PREF_LANGUAGE en rupeex_settings):
 * "system" (defecto), "es" o "en". Las actividades lo aplican al crearse
 * (BaseActivity.attachBaseContext) para que los recursos @string de los
 * layouts salgan en ese idioma; GameMeta tambien lo consulta para traducir
 * genero/jugadores/valoracion y la descripcion de la ficha del juego.
 */
public final class AppLang {

    public static final String PREFS_NAME = "rupeex_settings";
    public static final String PREF_LANGUAGE = "app_language";

    private static final String SYSTEM_LANG = Locale.getDefault().getLanguage();

    private AppLang() {}

    /** Valor guardado: "system", "es" u "en". */
    public static String selected(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            String v = p.getString(PREF_LANGUAGE, "system");
            if ("es".equals(v) || "en".equals(v)) return v;
        } catch (Exception ignored) {}
        return "system";
    }

    /** Idioma efectivo de dos letras ("es"/"en"): el elegido, o el del sistema. */
    public static String effective(Context ctx) {
        String sel = selected(ctx);
        if (!"system".equals(sel)) return sel;
        return "en".equals(SYSTEM_LANG) ? "en" : "es";
    }

    public static Locale locale(Context ctx) {
        return new Locale(effective(ctx));
    }

    /** Fija el idioma por defecto de Java para formatos y textos dinamicos. */
    public static void applyDefault(Context ctx) {
        try {
            Locale.setDefault(locale(ctx));
        } catch (Exception ignored) {}
    }

    /** Envuelve el contexto base con el idioma elegido (para attachBaseContext). */
    public static Context wrap(Context base) {
        Locale loc = locale(base);
        applyDefault(base);
        Configuration cfg = new Configuration(base.getResources().getConfiguration());
        cfg.setLocale(loc);
        return base.createConfigurationContext(cfg);
    }

    public static boolean isSpanish(Context ctx) {
        return "es".equals(effective(ctx));
    }
}
