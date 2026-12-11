package com.rupeex.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.rupeex.R;
import com.rupeex.core.cover.CoverArt;
import com.rupeex.core.importer.RupeeXImporter;

import java.util.ArrayList;
import java.util.List;

/** Adapter para items de contenido (Base/Actualización/DLC) en el diálogo Wii. */
public class ContentItemAdapter extends RecyclerView.Adapter<ContentItemAdapter.ViewHolder> {

    private final List<RupeeXImporter.Title> items = new ArrayList<>();

    public void setItems(List<RupeeXImporter.Title> items) {
        this.items.clear();
        if (items != null) this.items.addAll(items);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_content, parent, false);
        return new ViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        RupeeXImporter.Title t = items.get(position);
        holder.tvName.setText(t.name != null && !t.name.isEmpty() ? t.name : "—");
        holder.tvType.setText(kindToString(t.kind));
        holder.tvVersion.setText(versionToString(t.version));

        // Descargar miniatura según el Title ID del contenido
        String thumbId = t.titleId != null && t.titleId.length() == 16 ? t.titleId : null;
        CoverArt.loadInto(holder.ivThumb, thumbId, t.name);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private static String kindToString(int kind) {
        switch (kind) {
            case 0: return "Base";
            case 1: return "Actualización";
            case 2: return "DLC";
            default: return "—";
        }
    }

    private static String versionToString(long ver) {
        if (ver <= 0) return "—";
        // Convertir versión numérica a formato legible (ej: 589824 -> 1.5.0)
        int major = (int) (ver >> 16);
        int minor = (int) ((ver >> 8) & 0xFF);
        int patch = (int) (ver & 0xFF);
        return "v" + major + "." + minor + "." + patch;
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        ImageView ivThumb;
        TextView tvName;
        TextView tvType;
        TextView tvVersion;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            ivThumb = itemView.findViewById(R.id.iv_content_thumb);
            tvName = itemView.findViewById(R.id.tv_content_name);
            tvType = itemView.findViewById(R.id.tv_content_type);
            tvVersion = itemView.findViewById(R.id.tv_content_version);
        }
    }
}