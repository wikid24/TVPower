package com.nic.lgpower.devices.webos

import com.nic.lgpower.core.TvStore
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Standalone one-shot HDMI input switch for a linked LG webOS TV without disturbing
 * the currently active device prefs or command session. Checks the TV's foreground app
 * first so it skips switching (no flicker/banner) if the TV is already on [inputId].
 * Returns `(result, alreadyOnTarget)`.
 */
internal fun WebOsClient.switchInputForLinkedTvImpl(ip: String, clientKey: String, inputId: String): Pair<WebOsClient.Result, Boolean> {
    if (ip.isBlank() || inputId.isBlank() || !WebOsClient.isPrivateLanHost(ip)) {
        return WebOsClient.Result.Error("Invalid linked TV address") to false
    }
    val req = runCatching { Request.Builder().url("wss://$ip:${WebOsClient.TV_PORT}").build() }.getOrNull()
        ?: return WebOsClient.Result.Error("Invalid TV URL") to false
    val http = buildClient(pingIntervalSecs = 0, targetHost = ip)
    val latch = CountDownLatch(1)
    val resultRef = AtomicReference<Pair<WebOsClient.Result, Boolean>>(WebOsClient.Result.Error("Timed out reaching TV") to false)
    val expectedAppId = "com.webos.app.${inputId.lowercase().replace("_", "")}"

    val ws = http.newWebSocket(req, object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(buildRegistration(clientKey.ifBlank { null }))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
            val id = msg.optString("id")
            val type = msg.optString("type")
            when {
                type == "registered" -> {
                    val fg = JSONObject()
                        .put("id", "fg_1")
                        .put("type", "request")
                        .put("uri", "ssap://com.webos.applicationManager/getForegroundAppInfo")
                    webSocket.send(fg.toString())
                }
                id == "reg_0" && (type == "response" || type == "error") -> {
                    resultRef.set(WebOsClient.Result.NeedsPairing to false)
                    latch.countDown()
                }
                id == "fg_1" -> {
                    val currentApp = msg.optJSONObject("payload")?.optString("appId").orEmpty()
                    if (type != "error" && currentApp.equals(expectedAppId, ignoreCase = true)) {
                        // Already on the target HDMI input — no need to switch or flash banner
                        resultRef.set(WebOsClient.Result.Success to true)
                        latch.countDown()
                    } else {
                        val sw = JSONObject()
                            .put("id", "sw_2")
                            .put("type", "request")
                            .put("uri", "ssap://tv/switchInput")
                            .put("payload", JSONObject().put("inputId", inputId))
                        webSocket.send(sw.toString())
                    }
                }
                id == "sw_2" -> {
                    val res = if (type == "error" || responseFailed(msg)) {
                        WebOsClient.Result.Error(frameErrorText(msg) ?: msg.optString("error", "Switch failed"))
                    } else {
                        WebOsClient.Result.Success
                    }
                    resultRef.set(res to false)
                    latch.countDown()
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            resultRef.set(WebOsClient.Result.Error(t.message ?: "Connection failed") to false)
            latch.countDown()
        }
    })

    latch.await(6000L, TimeUnit.MILLISECONDS)
    runCatching { ws.close(1000, "done") }
    return resultRef.get()
}

/**
 * Standalone one-shot quick action (`power`, `mute`, `vol_up`, `vol_down`, `play_pause`, `back`,
 * `home`, `ok`, `screen_off`, or `launch:<appId>`) for a pinned LG webOS TV without disturbing
 * the currently active device prefs or command session.
 * For `power`, turns the TV off if reachable over WSS, or sends Wake-on-LAN if unreachable.
 */
internal fun WebOsClient.sendQuickActionToTargetImpl(ip: String, clientKey: String, macStr: String, action: String): WebOsClient.Result {
    if (ip.isBlank() || !WebOsClient.isPrivateLanHost(ip)) {
        return WebOsClient.Result.Error("Invalid TV address")
    }
    val first = sendQuickActionOnceImpl(ip, clientKey, macStr, action)
    if (first is WebOsClient.Result.Success || first is WebOsClient.Result.NeedsPairing || action == "power") {
        return first
    }
    // Wi-Fi radio waking from sleep/Doze can drop the first handshake; retry once cleanly
    return sendQuickActionOnceImpl(ip, clientKey, macStr, action)
}

private fun WebOsClient.sendQuickActionOnceImpl(ip: String, clientKey: String, macStr: String, action: String): WebOsClient.Result {
    val req = runCatching { Request.Builder().url("wss://$ip:${WebOsClient.TV_PORT}").build() }.getOrNull()
        ?: return WebOsClient.Result.Error("Invalid TV URL")
    val http = buildClient(pingIntervalSecs = 0, targetHost = ip)
    val latch = CountDownLatch(1)
    val resultRef = AtomicReference<WebOsClient.Result>(WebOsClient.Result.Error("Could not reach TV"))
    var reachable = false

    val wsRef = AtomicReference<WebSocket?>(null)
    val ptrWsRef = AtomicReference<WebSocket?>(null)
    val ws = http.newWebSocket(req, object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            reachable = true
            webSocket.send(buildRegistration(clientKey.ifBlank { null }))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
            val id = msg.optString("id")
            val type = msg.optString("type")
            when {
                type == "registered" -> {
                    when (action) {
                        "power" -> {
                            webSocket.send(
                                JSONObject().put("id", "qa_1").put("type", "request")
                                    .put("uri", "ssap://system/turnOff").toString()
                            )
                        }
                        "play_pause" -> {
                            webSocket.send(
                                JSONObject().put("id", "qa_1").put("type", "request")
                                    .put("uri", "ssap://media.controls/play").toString()
                            )
                        }
                        "screen_off" -> {
                            webSocket.send(
                                JSONObject().put("id", "qa_1").put("type", "request")
                                    .put("uri", "ssap://com.webos.service.tvpower/power/turnOffScreen")
                                    .put("payload", JSONObject().put("standbyMode", "active")).toString()
                            )
                        }
                        "mute", "vol_up", "vol_down", "prev_track", "next_track",
                        "back", "home", "menu", "input", "ok", "up", "down", "left", "right" -> {
                            webSocket.send(
                                JSONObject().put("id", "qa_ptr").put("type", "request")
                                    .put("uri", "ssap://com.webos.service.networkinput/getPointerInputSocket")
                                    .toString()
                            )
                        }
                        else -> if (action.startsWith("launch:")) {
                            val appId = action.removePrefix("launch:")
                            webSocket.send(
                                JSONObject().put("id", "qa_1").put("type", "request")
                                    .put("uri", "ssap://system.launcher/launch")
                                    .put("payload", JSONObject().put("id", appId)).toString()
                            )
                        } else {
                            resultRef.set(WebOsClient.Result.Error("Unsupported action"))
                            latch.countDown()
                        }
                    }
                }
                id == "reg_0" && (type == "response" || type == "error") -> {
                    resultRef.set(WebOsClient.Result.NeedsPairing)
                    latch.countDown()
                }
                id == "qa_ptr" -> {
                    val sockPath = msg.optJSONObject("payload")?.optString("socketPath").orEmpty()
                    if (sockPath.isBlank()) {
                        resultRef.set(WebOsClient.Result.Error("Pointer socket unavailable"))
                        latch.countDown()
                    } else {
                        val ptrKey = when (action) {
                            "mute" -> "MUTE"
                            "vol_up" -> "VOLUMEUP"
                            "vol_down" -> "VOLUMEDOWN"
                            "prev_track" -> "REWIND"
                            "next_track" -> "FASTFORWARD"
                            "home", "input" -> "HOME"
                            "menu" -> "MENU"
                            "ok" -> "ENTER"
                            "up" -> "UP"
                            "down" -> "DOWN"
                            "left" -> "LEFT"
                            "right" -> "RIGHT"
                            else -> "BACK"
                        }
                        val ptrReq = runCatching { Request.Builder().url(sockPath).build() }.getOrNull()
                        if (ptrReq == null) {
                            resultRef.set(WebOsClient.Result.Error("Invalid pointer socket"))
                            latch.countDown()
                        } else {
                            val ptrWs = http.newWebSocket(ptrReq, object : WebSocketListener() {
                                override fun onOpen(webSocket: WebSocket, response: Response) {
                                    webSocket.send("type:button\nname:$ptrKey\n\n")
                                    resultRef.set(WebOsClient.Result.Success)
                                    latch.countDown()
                                }
                                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                                    resultRef.set(WebOsClient.Result.Error(t.message ?: "Pointer failed"))
                                    latch.countDown()
                                }
                            })
                            ptrWsRef.set(ptrWs)
                        }
                    }
                }
                id == "qa_1" -> {
                    val res = if (type == "error" || responseFailed(msg)) {
                        WebOsClient.Result.Error(frameErrorText(msg) ?: msg.optString("error", "Command failed"))
                    } else {
                        WebOsClient.Result.Success
                    }
                    resultRef.set(res)
                    latch.countDown()
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            resultRef.set(WebOsClient.Result.Error(t.message ?: "Connection failed"))
            latch.countDown()
        }
    })
    wsRef.set(ws)

    latch.await(3_000L, TimeUnit.MILLISECONDS)
    val ptrWs = ptrWsRef.get()
    if (ptrWs != null && resultRef.get() is WebOsClient.Result.Success) {
        // Brief drain before closing the pointer socket so webOS reads the button frame before FIN
        runCatching { Thread.sleep(120L) }
    }
    runCatching { ptrWs?.close(1000, "done") }
    runCatching { wsRef.get()?.close(1000, "done") }
    val res = resultRef.get()
    if (action == "power" && !reachable && res is WebOsClient.Result.Error && macList(macStr).isNotEmpty()) {
        sendWakeOnLanTo(ip, macStr)
        return WebOsClient.Result.Success
    }
    return res
}

/**
 * Watches for pairing completion in a background thread loop.
 * - Calls [onPromptShown] the first time the TV displays its pairing prompt.
 * - Calls [onPaired] once the user accepts and the client key is saved.
 * - Retries silently on connection failure.
 * Returns a stop function; call it from onDestroy to cancel.
 */
internal fun WebOsClient.watchForPairingImpl(
    ip: String,
    onPromptShown: () -> Unit,
    onPaired: () -> Unit
): () -> Unit {
    val running = java.util.concurrent.atomic.AtomicBoolean(true)
    val promptShown = java.util.concurrent.atomic.AtomicBoolean(false)
    // Held while a key is stored and while stopping, so a pairing the user already backed
    // out of can't land its key afterwards
    val stopLock = Any()
    val current = AtomicReference<WebSocket?>()
    val currentLatch = AtomicReference<CountDownLatch?>()

    Thread({
        while (running.get()) {
            // Pairs against the candidate IP directly — it's only persisted once
            // pairing succeeds, so abandoning setup doesn't lock in a TV
            val req = runCatching { Request.Builder().url("wss://$ip:${WebOsClient.TV_PORT}").build() }.getOrNull()
                ?: break
            val savedKey = prefs.getString("client_key", null)
            val http = buildClient(targetHost = ip)
            val latch = CountDownLatch(1)
            currentLatch.set(latch)

            val ws = http.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    if (!running.get()) { ws.close(1000, null); latch.countDown(); return }
                    ws.send(buildRegistration(savedKey))
                }
                override fun onMessage(ws: WebSocket, text: String) {
                    if (!running.get()) { ws.close(1000, null); latch.countDown(); return }
                    val json = runCatching { JSONObject(text) }.getOrNull() ?: return
                    when {
                        json.optString("type") == "registered" -> {
                            val key = json.optJSONObject("payload")?.optString("client-key")
                            val stillWanted = synchronized(stopLock) {
                                running.get().also { wanted ->
                                    if (wanted) {
                                        if (!key.isNullOrEmpty()) prefs.edit().putString("client_key", key).apply()
                                        running.set(false)
                                    }
                                }
                            }
                            ws.close(1000, null)
                            latch.countDown()
                            if (stillWanted) onPaired()
                        }
                        json.optString("type") == "response" && json.optString("id") == "reg_0" -> {
                            if (promptShown.compareAndSet(false, true)) onPromptShown()
                            // Keep connection alive — WebOS sends "registered" on the same
                            // socket once the user taps Accept on the TV
                        }
                    }
                }
                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) { latch.countDown() }
                override fun onClosed(ws: WebSocket, code: Int, reason: String) { latch.countDown() }
            })

            val stoppedEarly = synchronized(stopLock) {
                if (!running.get()) {
                    true
                } else {
                    current.getAndSet(ws)?.cancel()
                    false
                }
            }
            if (stoppedEarly) {
                ws.cancel()
                break
            }

            // While the prompt is visible on TV, wait up to 120 s on the same socket instead of
            // churning every 30 s; before prompt appears, retry faster if initial connect stalls.
            val waitSecs = if (promptShown.get()) 120L else 30L
            latch.await(waitSecs, TimeUnit.SECONDS)
            // Always close/cancel the finished or timed-out socket before opening a new one
            if (current.compareAndSet(ws, null)) {
                runCatching { ws.cancel() }
            }
            if (running.get()) {
                runCatching { Thread.sleep(2000) }
            }
        }
    }, "webos-pair").start()

    return {
        val toCancel = synchronized(stopLock) {
            running.set(false)
            current.getAndSet(null)
        }
        // Closing the socket also takes the pairing prompt off the TV
        runCatching { toCancel?.cancel() }
        currentLatch.get()?.countDown()
    }
}
