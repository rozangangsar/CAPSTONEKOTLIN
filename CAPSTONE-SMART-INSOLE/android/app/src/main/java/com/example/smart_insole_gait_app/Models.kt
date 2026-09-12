package com.example.smart_insole_gait_app

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

private fun JSONObject.number(key: String) = when (val value = opt(key)) {
    is Number -> value.toDouble()
    is String -> value.toDoubleOrNull() ?: 0.0
    else -> 0.0
}

private fun Map<String, Double>.toJsonObject() = JSONObject().also { json ->
    forEach { (key, value) -> json.put(key, value) }
}

data class FootPressure(
    val sensors: Map<String, Double>,
    val heel: Double,
    val toe: Double,
) {
    val averagePressure get() = sensors.values.average().takeUnless(Double::isNaN) ?: 0.0
    val peakPressure get() = sensors.values.maxOrNull() ?: 0.0

    fun toJson() = sensors.toJsonObject().put("heel", heel).put("toe", toe)

    companion object {
        fun fromJson(json: JSONObject?) = FootPressure(
            sensors = (1..16).associate { "p$it" to (json?.number("p$it") ?: 0.0) },
            heel = json?.number("heel") ?: 0.0,
            toe = json?.number("toe") ?: 0.0,
        )
    }
}

data class GaitClassification(
    val result: String,
    val condition: String?,
    val confidence: Double,
) {
    val isNormal get() = result.equals("normal", ignoreCase = true)
    fun toJson() = JSONObject()
        .put("result", result)
        .put("condition", condition ?: JSONObject.NULL)
        .put("confidence", confidence)

    companion object {
        fun fromJson(json: JSONObject?) = GaitClassification(
            result = json?.optString("result", "unknown")?.lowercase() ?: "unknown",
            condition = json?.opt("condition")?.takeUnless { it == JSONObject.NULL }?.toString(),
            confidence = json?.number("confidence") ?: 0.0,
        )
    }
}

data class GaitFeatures(
    val stancePhase: Double,
    val gaitVelocity: Double,
    val stepLength: Double,
    val doubleSupportTime: Double,
    val strideLength: Double,
    val stepFrequency: Double,
    val symmetryIndex: Double,
) {
    fun asMap() = linkedMapOf(
        "stance_phase" to stancePhase,
        "gait_velocity" to gaitVelocity,
        "step_length" to stepLength,
        "double_support_time" to doubleSupportTime,
        "stride_length" to strideLength,
        "step_frequency" to stepFrequency,
        "symmetry_index" to symmetryIndex,
    )

    fun toJson() = asMap().toJsonObject()

    companion object {
        fun fromJson(json: JSONObject?) = GaitFeatures(
            json?.number("stance_phase") ?: 0.0,
            json?.number("gait_velocity") ?: 0.0,
            json?.number("step_length") ?: 0.0,
            json?.number("double_support_time") ?: 0.0,
            json?.number("stride_length") ?: 0.0,
            json?.number("step_frequency") ?: 0.0,
            json?.number("symmetry_index") ?: 0.0,
        )
    }
}

data class GaitData(
    val timestamp: Long,
    val left: FootPressure,
    val right: FootPressure,
    val classification: GaitClassification,
    val features: GaitFeatures,
) {
    fun toJson() = JSONObject()
        .put("timestamp", timestamp)
        .put("left", left.toJson())
        .put("right", right.toJson())
        .put("classification", classification.toJson())
        .put("features", features.toJson())

    companion object {
        fun fromJson(json: JSONObject?) = GaitData(
            timestamp = json?.optLong("timestamp") ?: 0L,
            left = FootPressure.fromJson(json?.optJSONObject("left")),
            right = FootPressure.fromJson(json?.optJSONObject("right")),
            classification = GaitClassification.fromJson(json?.optJSONObject("classification")),
            features = GaitFeatures.fromJson(json?.optJSONObject("features")),
        )
    }
}

data class SessionRecord(
    val id: String,
    val patientName: String,
    val startedAt: Instant,
    val endedAt: Instant,
    val result: String,
    val condition: String?,
    val confidence: Double,
    val sampleCount: Int,
    val features: Map<String, Double>,
    val leftAveragePressure: Double,
    val rightAveragePressure: Double,
) {
    val isNormal get() = result.equals("normal", ignoreCase = true)
    val leftWeightRatio get() = (leftAveragePressure + rightAveragePressure).let {
        if (it == 0.0) 0.5 else leftAveragePressure / it
    }

    fun toJson() = JSONObject()
        .put("id", id)
        .put("patientName", patientName)
        .put("startedAt", startedAt.toString())
        .put("endedAt", endedAt.toString())
        .put("result", result)
        .put("condition", condition ?: JSONObject.NULL)
        .put("confidence", confidence)
        .put("sampleCount", sampleCount)
        .put("features", features.toJsonObject())
        .put("leftAveragePressure", leftAveragePressure)
        .put("rightAveragePressure", rightAveragePressure)

    companion object {
        fun fromJson(json: JSONObject): SessionRecord {
            val featuresJson = json.optJSONObject("features") ?: JSONObject()
            val features = featuresJson.keys().asSequence().associateWith { featuresJson.number(it) }
            return SessionRecord(
                json.optString("id"),
                json.optString("patientName", "Unknown Patient"),
                runCatching { Instant.parse(json.optString("startedAt")) }.getOrDefault(Instant.now()),
                runCatching { Instant.parse(json.optString("endedAt")) }.getOrDefault(Instant.now()),
                json.optString("result", "unknown"),
                json.opt("condition")?.takeUnless { it == JSONObject.NULL }?.toString(),
                json.number("confidence"),
                json.optInt("sampleCount"),
                features,
                json.number("leftAveragePressure"),
                json.number("rightAveragePressure"),
            )
        }

        fun fromLiveData(name: String, start: Instant, end: Instant, count: Int, data: GaitData?) = SessionRecord(
            id = "${start.toEpochMilli()}-${end.toEpochMilli()}",
            patientName = name,
            startedAt = start,
            endedAt = end,
            result = data?.classification?.result ?: "unknown",
            condition = data?.classification?.condition,
            confidence = data?.classification?.confidence ?: 0.0,
            sampleCount = count,
            features = data?.features?.asMap().orEmpty(),
            leftAveragePressure = data?.left?.averagePressure ?: 0.0,
            rightAveragePressure = data?.right?.averagePressure ?: 0.0,
        )

        fun listFromJson(raw: String): List<SessionRecord> = if (raw.isBlank()) emptyList() else {
            val array = JSONArray(raw)
            (0 until array.length()).map { fromJson(array.getJSONObject(it)) }
        }
    }
}
