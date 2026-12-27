/*
 * This is the source code of Telegram for Android v. 5.x.x.
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 * Copyright Nikolai Kudashov, 2013-2018.
 *
 * Loom restoration of original DrawerLayoutAdapter (DrKLO/Telegram
 * fb2e545101f41303f1e2712de2e7611a9335f1c3). Same RecyclerListView
 * selection adapter, original row types, header/spacer layout and opaque
 * item ID routing. Only supported actions supplied by the actual Loom host.
 */
package org.telegram.ui.Adapters;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import androidx.recyclerview.widget.RecyclerView;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.ui.Cells.DividerCell;
import org.telegram.ui.Cells.DrawerActionCell;
import org.telegram.ui.Cells.DrawerProfileCell;
import org.telegram.ui.Cells.EmptyCell;
import org.telegram.ui.Components.RecyclerListView;
import java.util.ArrayList;
import java.util.List;

public final class DrawerLayoutAdapter extends RecyclerListView.SelectionAdapter {
    private final Context mContext;
    private final ArrayList<Item> items = new ArrayList<>();
    private String displayName;
    private String address;

    public DrawerLayoutAdapter(Context context, String displayName, String address, List<Item> items) {
        this.mContext = context;
        this.displayName = displayName;
        this.address = address;
        if (items == null) throw new IllegalArgumentException("Drawer actions missing");
        this.items.addAll(items);
    }

    public void setProfile(String displayName, String address) {
        this.displayName = displayName;
        this.address = address;
        notifyItemChanged(0);
    }

    @Override
    public int getItemCount() { return items.size() + 2; }

    @Override
    public boolean isEnabled(RecyclerView.ViewHolder holder) { return holder.getItemViewType() == 3; }

    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        View view;
        switch (viewType) {
            case 0: view = new DrawerProfileCell(mContext); break;
            case 2: view = new DividerCell(mContext); break;
            case 3: view = new DrawerActionCell(mContext); break;
            case 1:
            default: view = new EmptyCell(mContext, AndroidUtilities.dp(8)); break;
        }
        view.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new RecyclerListView.Holder(view);
    }

    @Override
    public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        switch (holder.getItemViewType()) {
            case 0:
                ((DrawerProfileCell) holder.itemView).setProfile(displayName, address);
                break;
            case 3:
                items.get(position - 2).bind((DrawerActionCell) holder.itemView);
                holder.itemView.setPadding(0, 0, 0, 0);
                break;
        }
    }

    @Override
    public int getItemViewType(int i) {
        if (i == 0) return 0;
        if (i == 1) return 1;
        return items.get(i - 2) == null ? 2 : 3;
    }

    /** Header, separator and spacer never generate an action. */
    public int getId(int position) {
        int index = position - 2;
        return index >= 0 && index < items.size() && items.get(index) != null ? items.get(index).id : -1;
    }

    public static final class Item {
        final int id;
        final CharSequence text;
        final int icon;
        public Item(int id, CharSequence text, int icon) {
            if (id < 0 || text == null) throw new IllegalArgumentException("Invalid supported drawer action");
            this.id = id;
            this.text = text;
            this.icon = icon;
        }
        void bind(DrawerActionCell actionCell) { actionCell.setTextAndIcon(id, text, icon); }
    }
}
