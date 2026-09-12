package com.example.smart_insole_gait_app

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

private val Context.dataStore by preferencesDataStore("smart_insole_cache")

class LocalCacheStore(private val context: Context) {
    suspend fun loadSessions(): List<SessionRecord> =
        runCatching { SessionRecord.listFromJson(context.dataStore.data.first()[SESSIONS].orEmpty()) }
            .getOrDefault(emptyList())
            .sortedByDescending { it.endedAt }

    suspend fun saveSession(session: SessionRecord) {
        val updated = listOf(session) + loadSessions()
        context.dataStore.edit { prefs ->
            prefs[SESSIONS] = JSONArray().apply { updated.forEach { put(it.toJson()) } }.toString()
        }
    }

    suspend fun loadBaseline(): Map<String, Double> {
        val raw = context.dataStore.data.first()[BASELINE].orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val json = JSONObject(raw)
            json.keys().asSequence().associateWith { json.optDouble(it) }
        }.getOrDefault(emptyMap())
    }

    suspend fun saveBaseline(baseline: Map<String, Double>) {
        context.dataStore.edit {
            it[BASELINE] = JSONObject().apply { baseline.forEach { (key, value) -> put(key, value) } }.toString()
            it[BASELINE_UPDATED] = Instant.now().toString()
        }
    }

    suspend fun loadBaselineUpdatedAt(): Instant? = context.dataStore.data.first()[BASELINE_UPDATED]
        ?.let { runCatching { Instant.parse(it) }.getOrNull() }

    private companion object {
        val SESSIONS = stringPreferencesKey("smart_insole_sessions")
        val BASELINE = stringPreferencesKey("smart_insole_calibration_baseline")
        val BASELINE_UPDATED = stringPreferencesKey("smart_insole_calibration_updated_at")
    }
}
