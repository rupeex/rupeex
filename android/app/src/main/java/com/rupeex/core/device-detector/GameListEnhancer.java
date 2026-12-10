package com.rupeex.core.device.detector;

import android.content.Context;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import com.rupeex.R;

import com.rupeex.core.fps.predictor.FpsPredictor;
import com.rupeex.core.graphics.tiers.GraphicsTier;

/**
 * Mejora los items de la lista de juegos con indicadores de rendimiento de RupeeX.
 * Se llama desde el adaptador de juegos existente para agregar:
 * - Emoji de rendimiento (ÃƒÆ’Ã‚Â¢Ãƒâ€¦Ã¢â‚¬Å“ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â¦/ÃƒÆ’Ã‚Â¢Ãƒâ€¦Ã‚Â¡Ãƒâ€šÃ‚Â ÃƒÆ’Ã‚Â¯Ãƒâ€šÃ‚Â¸Ãƒâ€šÃ‚Â/ÃƒÆ’Ã‚Â¢Ãƒâ€šÃ‚ÂÃƒâ€¦Ã¢â‚¬â„¢)
 * - Nivel grÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡fico recomendado
 * - Rango de FPS estimado
 */
public class GameListEnhancer {

    private final GamePredictionBridge bridge;

    public GameListEnhancer(Context context) {
        this.bridge = new GamePredictionBridge(context);
    }

    /** Aplica la predicciÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â³n de rendimiento a un item de juego de la lista */
    public void enhanceGameItem(View itemView,
                                 String gameTitle, String titleId,
                                 int minCpuCores, int minRamMb,
                                 boolean isDemanding) {

        FpsPredictor.Prediction p = bridge.predictGame(
                gameTitle, titleId, minCpuCores, minRamMb, isDemanding
        );

        // Indicador visual (emoji + descripciÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â³n)
        TextView tvPerformance = itemView.findViewById(com.rupeex.R.id.tv_performance);
        if (tvPerformance != null) {
            String indicator = FpsPredictor.getIndicator(p.level);
            int color = FpsPredictor.getColor(p.level);
            tvPerformance.setText(indicator);
            tvPerformance.setTextColor(color);
        }

        // GrÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos recomendados
        TextView tvTier = itemView.findViewById(com.rupeex.R.id.tv_recommended_tier);
        if (tvTier != null) {
            tvTier.setText("GrÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â¡ficos: " + p.recommendedTier.displayName);
        }

        // FPS estimado
        TextView tvFps = itemView.findViewById(com.rupeex.R.id.tv_fps_range);
        if (tvFps != null) {
            tvFps.setText("FPS: " + p.estimatedMinFps + " - " + p.estimatedMaxFps);
        }

        // Fondo segÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Âºn nivel de rendimiento
        int bgRes;
        switch (p.level) {
            case WILL_RUN_WELL:
                bgRes = com.rupeex.R.drawable.bg_game_good;
                break;
            case WILL_RUN_FAIR:
                bgRes = com.rupeex.R.drawable.bg_game_fair;
                break;
            case MAY_STRUGGLE:
                bgRes = com.rupeex.R.drawable.bg_game_struggle;
                break;
            default:
                bgRes = com.rupeex.R.drawable.bg_game_unknown;
                break;
        }
        itemView.setBackgroundResource(bgRes);
    }

    /** Devuelve el bridge para acceder a configuraciÃƒÆ’Ã†â€™Ãƒâ€šÃ‚Â³n */
    public GamePredictionBridge getBridge() {
        return bridge;
    }
}






