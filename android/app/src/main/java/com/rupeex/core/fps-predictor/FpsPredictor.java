package com.rupeex.core.fps.predictor;

import android.content.Context;

import com.rupeex.core.device.detector.DeviceDetector;
import com.rupeex.core.graphics.tiers.GraphicsTier;
import com.rupeex.R;

/**
 * Predice si un juego correra bien, regular o difícil en el dispositivo actual.
 * RupeeX muestra este indicador junto a cada juego en la biblioteca.
 */
public class FpsPredictor {

    /** Resultado de la predicción de rendimiento para un juego */
    public static final class Prediction {
        public final String gameTitle;
        public final String titleId;
        public final GraphicsTier recommendedTier;
        public final PerformanceLevel level;
        public final int estimatedMinFps;
        public final int estimatedMaxFps;
        public String description;
        /** Ruta real en disco del juego escaneado (null en juegos de ejemplo). */
        public String gamePath;
        /** Tipo de fuente escaneada: "xci", "nsp", "folder" o "nup". */
        public String sourceType = "";
        /** Ruta del pack ya creado y listo (null si falta crearlo). */
        public String packPath;
        /** URI (SAF) tal cual la dio el escáner, para leer el archivo aunque
         *  la app no tenga acceso directo por ruta al almacenamiento. */
        public String sourceUri;
        /** Categorias del juego segun su ficha publica (p. ej. "Accion, Aventura"),
         *  cargadas en segundo plano para el filtro por categoria. "" si aun no. */
        public String genre = "";

        /** True si la fuente es un archivo .xci/.nsp sin convertir aun. */
        public boolean isArchive() {
            return "xci".equals(sourceType) || "nsp".equals(sourceType);
        }

        public Prediction(String gameTitle, String titleId, GraphicsTier recommendedTier,
                          PerformanceLevel level, int estimatedMinFps, int estimatedMaxFps,
                          String description) {
            this.gameTitle = gameTitle;
            this.titleId = titleId;
            this.recommendedTier = recommendedTier;
            this.level = level;
            this.estimatedMinFps = estimatedMinFps;
            this.estimatedMaxFps = estimatedMaxFps;
            this.description = description;
        }
    }

    /** Nivel de rendimiento predicho */
    public enum PerformanceLevel {
        WILL_RUN_WELL,      // Correra bien (30-60 FPS estables)
        WILL_RUN_FAIR,      // Regular (FPS variables, 20-30)
        MAY_STRUGGLE        // Difícil (<20 FPS o puede no correr)
    }

    private final DeviceDetector.DeviceInfo deviceInfo;

    public FpsPredictor(DeviceDetector.DeviceInfo deviceInfo) {
        this.deviceInfo = deviceInfo;
    }

    /**
     * Predice el rendimiento de un juego basado en sus requisitos y el dispositivo.
     * Los requisitos del juego vienen del perfil (dm/games/<id>/game.tsv o similar).
     */
    public Prediction predict(String gameTitle, String titleId,
                              int gameMinCpuCores, int gameMinRamMb,
                              boolean gameIsDemanding) {
        return predict(null, gameTitle, titleId, gameMinCpuCores, gameMinRamMb, gameIsDemanding);
    }

    /** Como predict pero con los textos de descripcion en el idioma de la app (ctx). */
    public Prediction predict(Context ctx, String gameTitle, String titleId,
                              int gameMinCpuCores, int gameMinRamMb,
                              boolean gameIsDemanding) {

        // Sin Vulkan 1.3 el host ni siquiera dibuja (vka_dev.c): el pack se crea perfecto en
        // el telefono, pero en este equipo el juego corre sin imagen. Nada de [OK] aqui.
        if (!deviceInfo.vulkan13) {
            String hint = deviceInfo.hasCustomDriver
                    ? txt(ctx, R.string.pred_no_vulkan_custom_hint,
                            "Tienes un driver importado (Turnip/PanVK): activalo en Ajustes > Driver GPU y pruébalo; si tampoco dibuja, este equipo no sirve por ahora.")
                    : txt(ctx, R.string.pred_no_vulkan_system_hint,
                            "Prueba en un equipo con Vulkan 1.3 o mas, o importa un driver PanVK/Turnip en Ajustes > Driver GPU.");
            return new Prediction(gameTitle, titleId, GraphicsTier.LOW,
                    PerformanceLevel.MAY_STRUGGLE, 0, 0,
                    txtFmt(ctx, R.string.pred_no_vulkan_fmt,
                            "Este equipo tiene Vulkan %1$s: el juego corre pero no dibuja. %2$s",
                            deviceInfo.vulkanVersion, hint));
        }

        GraphicsTier recommended = GraphicsTier.forDevice(deviceInfo.tier);

        // Ajustar tier según requerimientos del juego
        if (gameIsDemanding && deviceInfo.tier == DeviceDetector.PerformanceTier.LOW) {
            recommended = GraphicsTier.LOW;
        }

        PerformanceLevel level;
        int minFps, maxFps;
        String description;

        // Lógica de predicción basada en el tier del dispositivo y requisitos del juego
        if (deviceInfo.tier == DeviceDetector.PerformanceTier.HIGH) {
            if (gameIsDemanding) {
                level = PerformanceLevel.WILL_RUN_WELL;
                minFps = 45;
                maxFps = 60;
                description = txt(ctx, R.string.pred_high_demanding,
                        "Correra bien en graficos ALTO (60 FPS objetivo)");
            } else {
                level = PerformanceLevel.WILL_RUN_WELL;
                minFps = 55;
                maxFps = 60;
                description = txt(ctx, R.string.pred_high_easy,
                        "Correra muy bien en graficos ALTO (60 FPS estables)");
            }
        } else if (deviceInfo.tier == DeviceDetector.PerformanceTier.MEDIUM) {
            if (gameIsDemanding) {
                level = PerformanceLevel.WILL_RUN_FAIR;
                minFps = 25;
                maxFps = 40;
                description = txt(ctx, R.string.pred_fair_medium_demanding,
                        "Regular en graficos MEDIO (30 FPS objetivo)");
            } else {
                level = PerformanceLevel.WILL_RUN_WELL;
                minFps = 35;
                maxFps = 55;
                description = txt(ctx, R.string.pred_good_medium,
                        "Correra bien en graficos MEDIO (45-60 FPS)");
            }
        } else { // LOW
            if (gameIsDemanding) {
                level = PerformanceLevel.MAY_STRUGGLE;
                minFps = 15;
                maxFps = 25;
                description = txt(ctx, R.string.pred_hard_low,
                        "Dificil - Graficos BAJO obligatorio (20-30 FPS)");
            } else {
                level = PerformanceLevel.WILL_RUN_FAIR;
                minFps = 25;
                maxFps = 40;
                description = txt(ctx, R.string.pred_fair_low,
                        "Regular en graficos BAJO (30 FPS objetivo)");
            }
        }

        return new Prediction(gameTitle, titleId, recommended, level, minFps, maxFps, description);
    }

    /**
     * Devuelve un indicador de texto para el nivel de rendimiento.
     */
    public static String getIndicator(PerformanceLevel level) {
        return getIndicator(null, level);
    }

    /** Como getIndicator pero con el texto en el idioma de la app (ctx). */
    public static String getIndicator(Context ctx, PerformanceLevel level) {
        switch (level) {
            case WILL_RUN_WELL:  return txt(ctx, R.string.perf_indicator_good, "[OK] Correra bien");
            case WILL_RUN_FAIR:  return txt(ctx, R.string.perf_indicator_fair, "[!] Regular");
            case MAY_STRUGGLE:   return txt(ctx, R.string.perf_indicator_hard, "[X] Dificil");
            default:             return txt(ctx, R.string.perf_indicator_unknown, "[?] Desconocido");
        }
    }

    private static String txt(Context ctx, int resId, String fallback) {
        return ctx != null ? ctx.getString(resId) : fallback;
    }

    private static String txtFmt(Context ctx, int resId, String fallback, Object... args) {
        return ctx != null ? ctx.getString(resId, args)
                : String.format(java.util.Locale.ROOT, fallback, args);
    }

    /**
     * Devuelve el color asociado al nivel de rendimiento (para la UI).
     */
    public static int getColor(PerformanceLevel level) {
        switch (level) {
            case WILL_RUN_WELL:  return 0xFF00A651; // Verde Switch
            case WILL_RUN_FAIR:  return 0xFFFFB300; // Amarillo
            case MAY_STRUGGLE:   return 0xFFE60012; // Rojo
            default:             return 0xFF9E9E9E; // Gris
        }
    }
}
