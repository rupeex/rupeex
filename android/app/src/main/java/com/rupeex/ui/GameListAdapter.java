package com.rupeex.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.rupeex.R;
import com.rupeex.core.cover.CoverArt;
import com.rupeex.core.fps.predictor.FpsPredictor.Prediction;

import java.util.List;

/**
 * Adaptador para la lista de juegos de RupeeX.
 *
 * Cada item muestra:
 * - Nombre del juego
 * - Título ID
 * - Indicador de rendimiento (OK / ! / X)
 * - Gráficos recomendados
 * - FPS estimado
 */
public class GameListAdapter extends RecyclerView.Adapter<GameListAdapter.GameViewHolder> {

    private final Context context;
    private final List<Prediction> predictions;
    private final OnGameClickListener clickListener;
    private final int layoutRes;

    public interface OnGameClickListener {
        void onGameClick(Prediction prediction);

        /** Pulsacion larga sobre un juego (menu de contenido/acciones). true = consumido. */
        default boolean onGameLongClick(Prediction prediction) {
            return false;
        }
    }

    public GameListAdapter(Context context, List<Prediction> predictions, OnGameClickListener clickListener) {
        this(context, predictions, clickListener, R.layout.item_game);
    }

    public GameListAdapter(Context context, List<Prediction> predictions, OnGameClickListener clickListener, int layoutRes) {
        this.context = context;
        this.predictions = predictions;
        this.clickListener = clickListener;
        this.layoutRes = layoutRes;
    }

    @NonNull
    @Override
    public GameViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context)
                .inflate(layoutRes, parent, false);
        return new GameViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull GameViewHolder holder, int position) {
        Prediction p = predictions.get(position);

        holder.tvGameName.setText(p.gameTitle);
        holder.tvTitleId.setText(p.titleId);

        // Indicador visual de rendimiento (píldora con color según nivel)
        String indicator = com.rupeex.core.fps.predictor.FpsPredictor.getIndicator(context, p.level);

        holder.tvPerformance.setText(indicator);
        holder.tvPerformance.setTextColor(context.getColor(R.color.rupeex_white));

        // Fondo de la píldora según nivel
        int pillRes;
        switch (p.level) {
            case WILL_RUN_WELL:   pillRes = R.drawable.bg_perf_good;   break;
            case WILL_RUN_FAIR:   pillRes = R.drawable.bg_perf_fair;   break;
            case MAY_STRUGGLE:    pillRes = R.drawable.bg_perf_struggle; break;
            default:              pillRes = R.drawable.bg_perf_unknown; break;
        }
        holder.tvPerformance.setBackgroundResource(pillRes);

        holder.tvRecommendedTier.setText(context.getString(R.string.item_graphics_fmt,
                p.recommendedTier != null ? p.recommendedTier.displayName(context) : ""));
        holder.tvFpsRange.setText(context.getString(R.string.item_fps_fmt,
                p.estimatedMinFps, p.estimatedMaxFps));

        // El fondo de la tarjeta siempre es wii_channel (canal Wii uniforme)

        // Portada descargada de la tienda publica (o cacheada en el telefono)
        CoverArt.loadInto(holder.ivGameIcon, p.titleId, p.gameTitle);

        // Click en el juego
        holder.itemView.setOnClickListener(v -> {
            if (clickListener != null) {
                clickListener.onGameClick(p);
            }
        });

        // Pulsacion larga: menu con el contenido del juego (actualizaciones y DLC)
        holder.itemView.setOnLongClickListener(v -> {
            if (clickListener != null) {
                return clickListener.onGameLongClick(p);
            }
            return false;
        });
    }

    @Override
    public int getItemCount() {
        return predictions.size();
    }

    static class GameViewHolder extends RecyclerView.ViewHolder {
        TextView tvGameName;
        TextView tvTitleId;
        TextView tvPerformance;
        TextView tvRecommendedTier;
        TextView tvFpsRange;
        ImageView ivGameIcon;

        GameViewHolder(@NonNull View itemView) {
            super(itemView);
            tvGameName = itemView.findViewById(R.id.tv_game_name);
            tvTitleId = itemView.findViewById(R.id.tv_title_id);
            tvPerformance = itemView.findViewById(R.id.tv_performance);
            tvRecommendedTier = itemView.findViewById(R.id.tv_recommended_tier);
            tvFpsRange = itemView.findViewById(R.id.tv_fps_range);
            ivGameIcon = itemView.findViewById(R.id.iv_game_icon);
            // Esquinas redondeadas de la miniatura, como un canal mas.
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                ivGameIcon.setOutlineProvider(new android.view.ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, android.graphics.Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 28f);
                    }
                });
                ivGameIcon.setClipToOutline(true);
            }
        }
    }
}
