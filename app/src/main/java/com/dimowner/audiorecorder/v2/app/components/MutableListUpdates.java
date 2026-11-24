package com.dimowner.audiorecorder.v2.app.components;

import androidx.recyclerview.widget.DiffUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;

/** Structural updates for legacy adapters whose rows contain mutable domain objects. */
public final class MutableListUpdates {
    private MutableListUpdates() {}

    public static <T> DiffUtil.DiffResult calculate(List<T> before, List<T> after,
                                                   BiPredicate<T, T> sameItem) {
        List<T> oldRows = new ArrayList<>(before);
        List<T> newRows = new ArrayList<>(after);
        return DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return oldRows.size(); }
            @Override public int getNewListSize() { return newRows.size(); }
            @Override public boolean areItemsTheSame(int oldPosition, int newPosition) {
                return sameItem.test(oldRows.get(oldPosition), newRows.get(newPosition));
            }
            @Override public boolean areContentsTheSame(int oldPosition, int newPosition) {
                // In-place mutations can already be visible through both shallow snapshots.
                // Rebind retained rows rather than accidentally preserving stale UI content.
                return false;
            }
        });
    }
}
