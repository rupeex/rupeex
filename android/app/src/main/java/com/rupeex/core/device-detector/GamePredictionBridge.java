package com.rupeex.core.device.detector;

import android.content.Context;
import android.content.SharedPreferences;
import com.rupeex.R;

import com.rupeex.core.fps.predictor.FpsPredictor;
import com.rupeex.core.graphics.tiers.GraphicsTier;

/**
 * Puente entre el motor de rendimiento de RupeeX y la lista de juegos
 * del emulador. Conecta DeviceDetector y FpsPredictor con la UI.
 */
public class GamePredictionBridge {

    private static final String PREFS_NAME = "rupeex_settings";
    private static final String KEY_GRAPHICS_TIER = "graphics_tier";

    private final Context context;
    private final DeviceDetector.DeviceInfo deviceInfo;
    private final FpsPredictor fpsPredictor;

    public GamePredictionBridge(Context context) {
        this.context = context;
        DeviceDetector detector = new DeviceDetector(context);
        this.deviceInfo = detector.detect();
        this.fpsPredictor = new FpsPredictor(deviceInfo);
    }

    /** Devuelve la informaciÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â³n del dispositivo detectado */
    public DeviceDetector.DeviceInfo getDeviceInfo() {
        return deviceInfo;
    }

    /** Predice el rendimiento de un juego */
    public FpsPredictor.Prediction predictGame(String gameTitle, String titleId,
                                                int minCpuCores, int minRamMb,
                                                boolean isDemanding) {
        return fpsPredictor.predict(context, gameTitle, titleId, minCpuCores, minRamMb, isDemanding);
    }

    /** Guarda el nivel grÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡fico elegido por el usuario */
    public void saveGraphicsTier(GraphicsTier tier) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString(KEY_GRAPHICS_TIER, tier.name()).apply();
    }

    /** Lee el nivel grÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡fico guardado (por defecto BAJO) */
    public GraphicsTier getSavedGraphicsTier() {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String tierName = prefs.getString(KEY_GRAPHICS_TIER, GraphicsTier.LOW.name());
        try {
            return GraphicsTier.valueOf(tierName);
        } catch (IllegalArgumentException e) {
            return GraphicsTier.LOW;
        }
    }

    /** Devuelve el nivel grÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡fico recomendado para este dispositivo */
    public GraphicsTier getRecommendedTier() {
        return GraphicsTier.forDevice(deviceInfo.tier);
    }

    /** Devuelve el nivel grÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡fico por defecto de RupeeX (siempre BAJO) */
    public GraphicsTier getDefaultTier() {
        return GraphicsTier.defaultTier();
    }

    /** Indica si el dispositivo puede manejar grÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos ALTO */
    public boolean canHandleHighGraphics() {
        return deviceInfo.tier == DeviceDetector.PerformanceTier.HIGH;
    }
}





