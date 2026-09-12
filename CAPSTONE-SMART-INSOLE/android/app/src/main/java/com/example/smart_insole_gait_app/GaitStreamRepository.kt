package com.example.smart_insole_gait_app

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class GaitStreamRepository(private val endpoint: String = DEFAULT_ENDPOINT) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    fun connect(): Flow<GaitData> = if (endpoint.contains("YOUR_AWS_ENDPOINT")) demoStream() else socketStream()

    fun dispose() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private fun socketStream() = callbackFlow {
        val socket = client.newWebSocket(Request.Builder().url(endpoint).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { GaitData.fromJson(JSONObject(text)) }
                    .onSuccess { trySend(it) }
                    .onFailure { close(it) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                close(t)
            }
        })
        awaitClose { socket.close(1000, "dispose") }
    }

    private fun demoStream() = flow {
        while (true) {
            delay(850)
            val abnormal = Random.nextDouble() > 0.72
            val json = JSONObject()
                .put("timestamp", System.currentTimeMillis())
                .put("left", demoFoot(24 + Random.nextDouble() * 10))
                .put("right", demoFoot(22 + Random.nextDouble() * 10))
                .put("classification", JSONObject()
                    .put("result", if (abnormal) "abnormal" else "normal")
                    .put("condition", if (abnormal) listOf("Parkinson", "Stroke", "Diabetes", "Elderly").random() else JSONObject.NULL)
                    .put("confidence", if (abnormal) random(0.71, 0.95, 2) else random(0.78, 0.96, 2)))
                .put("features", JSONObject()
                    .put("stance_phase", random(58.0, 66.0, 1))
                    .put("gait_velocity", random(0.82, 1.20, 2))
                    .put("step_length", random(0.48, 0.66, 2))
                    .put("double_support_time", random(0.18, 0.33, 2))
                    .put("stride_length", random(1.02, 1.28, 2))
                    .put("step_frequency", random(69.0, 81.0, 1))
                    .put("symmetry_index", random(4.0, 20.0, 1)))
            emit(GaitData.fromJson(json))
        }
    }

    private fun demoFoot(base: Double) = JSONObject().apply {
        (1..16).forEach { put("p$it", random(base, base + 18 + if (it > 13) 6 else 0, 1)) }
        put("heel", random(base + 8, base + 14, 1))
        put("toe", random(base + 4, base + 12, 1))
    }

    private fun random(min: Double, max: Double, decimals: Int): Double =
        "%1.${decimals}f".format(java.util.Locale.ROOT, Random.nextDouble(min, max)).toDouble()

    companion object { const val DEFAULT_ENDPOINT = "ws://YOUR_AWS_ENDPOINT/ws" }
}
