package com.marwadi.smartaccidentdetection.data.pref

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.marwadi.smartaccidentdetection.data.model.TripSummary

/**
 * Stores completed trips as a JSON array in `SharedPreferences`.
 *
 * Uses Gson, which the project already depends on, instead of adding a Room
 * table — see the note on [TripSummary] for why the schema is left alone.
 *
 * Only the most recent [MAX_TRIPS] are kept so the preference file cannot grow
 * without bound.
 */
class TripHistoryStore(context: Context) {

    companion object {
        private const val KEY_TRIPS = "trip_history_json"
        const val MAX_TRIPS = 50
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences("smart_accident_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val listType = object : TypeToken<List<TripSummary>>() {}.type

    /** Newest first. Returns an empty list if the stored JSON is unreadable. */
    fun all(): List<TripSummary> {
        val json = prefs.getString(KEY_TRIPS, null) ?: return emptyList()
        return runCatching { gson.fromJson<List<TripSummary>>(json, listType) }
            .getOrNull()
            ?.filterNotNull()
            ?.sortedByDescending { it.endedAt }
            ?: emptyList()
    }

    fun mostRecent(): TripSummary? = all().firstOrNull()

    fun add(trip: TripSummary) {
        val updated = (listOf(trip) + all())
            .sortedByDescending { it.endedAt }
            .take(MAX_TRIPS)
        prefs.edit().putString(KEY_TRIPS, gson.toJson(updated, listType)).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_TRIPS).apply()
    }

    /**
     * Scores of recent trips, oldest first, for the dashboard sparkline.
     * Trips with no score are skipped rather than counted as zero.
     */
    fun recentScores(limit: Int = 12): List<Float> =
        all().take(limit).mapNotNull { it.score?.toFloat() }.reversed()

    /** Mean of the available scores, or null when nothing has been scored yet. */
    fun averageScore(): Int? {
        val scores = all().mapNotNull { it.score }
        if (scores.isEmpty()) return null
        return scores.average().toInt()
    }
}
