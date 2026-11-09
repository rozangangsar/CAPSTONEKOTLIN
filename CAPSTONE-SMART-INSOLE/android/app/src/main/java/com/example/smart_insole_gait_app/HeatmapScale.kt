package com.example.smart_insole_gait_app

internal fun heatmapMaximum(values: List<Double?>): Double =
    values.filterNotNull().filter { it.isFinite() && it > 0.0 }.maxOrNull() ?: 0.0

internal fun heatmapStrength(value: Double?, maximum: Double): Float =
    if (value == null || !value.isFinite() || !maximum.isFinite() || maximum <= 0.0) 0f
    else (value / maximum).coerceIn(0.0, 1.0).toFloat()
