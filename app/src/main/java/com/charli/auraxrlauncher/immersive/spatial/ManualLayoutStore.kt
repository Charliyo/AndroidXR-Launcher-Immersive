package com.charli.auraxrlauncher.immersive.spatial

import android.content.Context
import com.charli.auraxrlauncher.immersive.data.AppStateRepository
import com.charli.auraxrlauncher.immersive.model.SortOrder

/**
 * SharedPreferences persistence for the launcher's active [SortOrder] and custom
 * 3D Manual orb layout ([ManualOrbTransform]).
 */
object ManualLayoutStore {
    private const val KEY_SORT_ORDER = "sort_order"
    private const val KEY_MANUAL_LAYOUT = "manual_layout_v1"

    fun loadSortOrder(context: Context): SortOrder {
        val prefs = context.getSharedPreferences(AppStateRepository.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SORT_ORDER, SortOrder.ALPHABETICAL.name)
        return runCatching { SortOrder.valueOf(raw ?: SortOrder.ALPHABETICAL.name) }
            .getOrDefault(SortOrder.ALPHABETICAL)
    }

    fun saveSortOrder(context: Context, order: SortOrder) {
        context.getSharedPreferences(AppStateRepository.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SORT_ORDER, order.name)
            .apply()
    }

    fun loadLayout(context: Context): Map<String, ManualOrbTransform> {
        val prefs = context.getSharedPreferences(AppStateRepository.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_MANUAL_LAYOUT, null)
        return ManualLayoutMath.deserialize(raw)
    }

    fun saveLayout(context: Context, map: Map<String, ManualOrbTransform>) {
        context.getSharedPreferences(AppStateRepository.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MANUAL_LAYOUT, ManualLayoutMath.serialize(map))
            .apply()
    }

    fun clearLayout(context: Context) {
        context.getSharedPreferences(AppStateRepository.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_MANUAL_LAYOUT)
            .apply()
    }
}
