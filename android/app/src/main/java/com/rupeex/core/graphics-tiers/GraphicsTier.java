package com.rupeex.core.graphics.tiers;

import android.content.Context;

import com.rupeex.core.device.detector.DeviceDetector;
import com.rupeex.R;

/**
 * Niveles grÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos de RupeeX.
 * Por defecto usa BAJO para maximizar FPS y reducir latencia.
 * El usuario puede subir a MEDIO o ALTO si su dispositivo lo permite.
 */
public enum GraphicsTier {
    /** GrÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos bajos: 720p, sin AA, shaders simples. MÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ximo FPS, mÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â­nima latencia. */
    LOW("Bajo", 720, false, false, false, "30-60 FPS estables"),
    /** GrÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos medios: 1080p, AA bÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡sico, algunos efectos. */
    MEDIUM("Medio", 1080, true, false, false, "30-45 FPS"),
    /** GrÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos altos: 1440p/4K, AA completo, todos los efectos. Solo dispositivos potentes. */
    HIGH("Alto", 1440, true, true, true, "60 FPS (dispositivos gama alta)");

    public final String displayName;
    public final int targetResolutionHeight;
    public final boolean antiAliasing;
    public final boolean shadows;
    public final boolean postProcessing;
    public final String fpsDescription;

    GraphicsTier(String displayName, int targetResolutionHeight,
                 boolean antiAliasing, boolean shadows, boolean postProcessing,
                 String fpsDescription) {
        this.displayName = displayName;
        this.targetResolutionHeight = targetResolutionHeight;
        this.antiAliasing = antiAliasing;
        this.shadows = shadows;
        this.postProcessing = postProcessing;
        this.fpsDescription = fpsDescription;
    }

    /** Localized name for UI (falls back to the stored Spanish name without a context). */
    public String displayName(Context ctx) {
        if (ctx == null) return displayName;
        switch (this) {
            case MEDIUM: return ctx.getString(R.string.graphics_medium);
            case HIGH: return ctx.getString(R.string.graphics_high);
            case LOW:
            default: return ctx.getString(R.string.graphics_low);
        }
    }

    /**
     * Devuelve el tier recomendado para un dispositivo dado.
     * Por defecto RupeeX empieza en BAJO para asegurar FPS estables.
     */
    public static GraphicsTier forDevice(DeviceDetector.PerformanceTier tier) {
        switch (tier) {
            case HIGH:   return GraphicsTier.HIGH;
            case MEDIUM: return GraphicsTier.MEDIUM;
            case LOW:    return GraphicsTier.LOW;
            default:     return GraphicsTier.LOW;
        }
    }

    /**
     * Devuelve el tier por defecto de RupeeX (siempre BAJO para priorizar velocidad).
     * El usuario puede cambiarlo en ajustes.
     */
    public static GraphicsTier defaultTier() {
        return GraphicsTier.LOW;
    }
}





