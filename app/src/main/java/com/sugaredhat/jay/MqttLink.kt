package com.sugaredhat.jay

import android.graphics.Color
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttException
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject

/**
 * The tablet's MQTT connection. It speaks the same protocol as the PC app (jaypc/link.py):
 * it joins as one more agent named [name], keeps a retained heartbeat on pc/status/<name>
 * with a retained "offline" last will, and takes actions on pc/command/<name>.
 *
 * Unlike the PC app it does NOT subscribe to the broadcast "pc/command", so commands
 * meant for "my PC" never land on the tablet.
 */
class MqttLink(
    private val host: String,
    private val port: Int,
    private val user: String,
    private val password: String,
    val name: String,
    private val onCommand: (JSONObject) -> Unit,
) {
    private var client: MqttAsyncClient? = null
    @Volatile private var stopped = false
    @Volatile private var lastRequest = 0L

    val isUp get() = client?.isConnected == true

    private val statusTopic get() = "pc/status/$name"
    private val commandTopic get() = "pc/command/$name"

    /** Blocks until the first connect succeeds or [stop] is called; later drops reconnect by themselves. */
    fun connectBlocking() {
        val c = MqttAsyncClient("tcp://$host:$port", "jay-android-$name", MemoryPersistence())
        client = c
        c.setCallback(callback)
        val opts = MqttConnectOptions().apply {
            userName = user
            password = this@MqttLink.password.toCharArray()
            isCleanSession = true
            isAutomaticReconnect = true
            keepAliveInterval = 30
            connectionTimeout = 10
            maxInflight = 64
            setWill(statusTopic, offlineJson().toByteArray(), 1, true)
        }
        var delayMs = 2_000L
        while (!stopped) {
            Jay.setConnection(false, "Connecting to $host:$port…")
            try {
                c.connect(opts).waitForCompletion(15_000)
                return
            } catch (e: MqttException) {
                val why = when (e.reasonCode.toShort()) {
                    MqttException.REASON_CODE_FAILED_AUTHENTICATION,
                    MqttException.REASON_CODE_NOT_AUTHORIZED -> "broker refused the login — check user/password"
                    else -> "can't reach $host:$port — is Tailscale on? (${e.message ?: e.reasonCode})"
                }
                Jay.setConnection(false, why)
            } catch (e: Exception) {
                Jay.setConnection(false, "connect failed: ${e.message}")
            }
            Thread.sleep(delayMs)
            delayMs = (delayMs * 2).coerceAtMost(30_000L)
        }
    }

    fun stop() {
        stopped = true
        val c = client ?: return
        try {
            if (c.isConnected) {
                c.publish(statusTopic, offlineJson().toByteArray(), 1, true).waitForCompletion(3_000)
                c.disconnect(2_000).waitForCompletion(3_000)
            }
        } catch (_: Exception) {
        }
        try { c.close(true) } catch (_: Exception) { }
        client = null
    }

    // ── publishing ────────────────────────────────────────────────────────────
    fun publish(topic: String, obj: JSONObject, retained: Boolean = false, qos: Int = 1): Boolean {
        val c = client ?: return false
        if (!c.isConnected) return false
        return try {
            c.publish(topic, obj.toString().toByteArray(), qos, retained); true
        } catch (e: Exception) {
            Jay.log("Publish to $topic failed: ${e.message}"); false
        }
    }

    /** Retained heartbeat; the dashboard's PCs card and the server's device routing read it. */
    fun presence(info: JSONObject) {
        info.put("name", name).put("status", "online").put("ts", now())
        publish(statusTopic, info, retained = true)
    }

    fun result(id: String, ok: Boolean, message: String) =
        publish("pc/result", JSONObject().put("id", id).put("name", name).put("ok", ok).put("message", message))

    /** What the tablet says to JAY (Phase 1 step 3 uses this for the talk button). */
    fun ask(text: String) {
        lastRequest = System.currentTimeMillis()
        publish("stt/text", JSONObject().put("text", text).put("source", "pc").put("name", name))
    }

    /** A reply is "ours" if we asked within ~60 s and nobody else has asked since. */
    fun replyIsOurs() = System.currentTimeMillis() - lastRequest < 60_000

    private fun offlineJson() = JSONObject().put("name", name).put("status", "offline").put("ts", now()).toString()
    private fun now() = System.currentTimeMillis() / 1000.0

    // ── incoming ──────────────────────────────────────────────────────────────
    private val callback = object : MqttCallbackExtended {
        override fun connectComplete(reconnect: Boolean, serverURI: String?) {
            val c = client ?: return
            val topics = arrayOf(
                commandTopic, "tts/request", "stt/text", "skill/persona/state",
                "pc/status/+", "conversation/arm",
            )
            try {
                c.subscribe(topics, IntArray(topics.size) { 1 })
            } catch (e: Exception) {
                Jay.log("Subscribe failed: ${e.message}")
            }
            publish("pc/status", JSONObject().put("client_id", "jay-android-$name").put("name", name).put("status", "online"))
            Jay.setConnection(true, "Connected to $host as '$name'")
        }

        override fun connectionLost(cause: Throwable?) {
            Jay.setConnection(false, "Connection lost — reconnecting… (${cause?.message ?: "no reason"})")
        }

        override fun messageArrived(topic: String, message: MqttMessage) {
            try {
                handle(topic, message.payload)
            } catch (e: Exception) {
                Jay.log("Bad message on $topic: ${e.message}")
            }
        }

        override fun deliveryComplete(token: IMqttDeliveryToken?) {}
    }

    private fun handle(topic: String, payload: ByteArray) {
        when {
            topic == commandTopic -> onCommand(JSONObject(String(payload)))
            topic == "stt/text" -> {
                val p = JSONObject(String(payload))
                if (!(p.optString("source") == "pc" && p.optString("name") == name)) lastRequest = 0L
            }
            topic == "skill/persona/state" -> {
                val p = JSONObject(String(payload))
                val active = p.optString("active")
                val persona = p.optJSONObject("personas")?.optJSONObject(active) ?: return
                val color = try { Color.parseColor(persona.optString("color", "#ff7a1a")) } catch (_: Exception) { Color.parseColor("#ff7a1a") }
                Jay.setPersona(persona.optString("name", active.replaceFirstChar { it.uppercase() }), color)
            }
            topic.startsWith("pc/status/") -> {
                val peer = topic.removePrefix("pc/status/")
                if (peer.equals(name, ignoreCase = true) || payload.isEmpty()) return
                val p = JSONObject(String(payload))
                Jay.setPeer(peer, p.optString("status") == "online")
            }
            topic == "tts/request" -> {
                val p = JSONObject(String(payload))
                val text = p.optString("text").trim()
                if (text.isNotEmpty() && p.optString("source") != "discord" && replyIsOurs()) Jay.log("$text")
            }
        }
    }
}
