package com.nic.lgpower.devices.smarthome

import android.content.Context
import android.content.SharedPreferences
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.nic.lgpower.core.AppPrefs
import com.nic.lgpower.core.network.AppHttp
import com.nic.lgpower.core.network.LanHostValidator
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Local Home Assistant REST API [SmartDeviceDriver] implementation.
 *
 * - Authenticates with a user-created Long-Lived Access Token stored in [AppPrefs] per hub
 *   (`ha_token_<host>_<port>`), never duplicating bearer secrets inside each `SmartDevice.extra`.
 * - Enforces private LAN/VPN routing via [LanHostValidator] and [AppHttp.lanClientFor] (including
 *   local self-signed HTTPS support when the user enters `https://...`).
 * - Supports mDNS hub discovery (`_home-assistant._tcp.`) and single-request batch state refresh
 *   (`GET /api/states`) so dozens of HA lights refresh in one round-trip.
 */
object HomeAssistantDriver : SmartDeviceDriver {

    override val driverId: String = HomeAssistantProto.DRIVER_ID
    override val displayName: String = "Home Assistant"
    override val defaultPort: Int = HomeAssistantProto.DEFAULT_PORT
    override val supportedKinds: Set<SmartDeviceKind> = setOf(
        SmartDeviceKind.LIGHT,
        SmartDeviceKind.SWITCH,
        SmartDeviceKind.PLUG,
        SmartDeviceKind.BLIND,
        SmartDeviceKind.FAN,
        SmartDeviceKind.CLIMATE,
        SmartDeviceKind.SCENE,
        SmartDeviceKind.OTHER,
    )
    override val setupHint: String =
        "Connect your local Home Assistant server (port 8123) using a Long-Lived Access Token."

    internal const val PREF_LAST_URL = "ha_last_server_url"
    private const val CONNECT_TIMEOUT_MS = 2500L
    private const val READ_TIMEOUT_MS = 4500L
    private const val MAX_STATES_BYTES = 2 * 1024 * 1024 // 2 MB cap for large HA instances
    private const val MAX_SINGLE_BYTES = 128 * 1024
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    @Volatile private var appContext: Context? = null

    data class DiscoveredHub(
        val endpoint: HomeAssistantProto.Endpoint,
        val name: String,
    )

    override fun bindContext(context: Context) {
        appContext = context.applicationContext
    }

    // ── Credential Storage ───────────────────────────────────────────────────

    fun saveServerCredentials(
        prefs: SharedPreferences,
        endpoint: HomeAssistantProto.Endpoint,
        token: String,
    ) {
        val cleanToken = token.trim()
        val ed = prefs.edit().putString(PREF_LAST_URL, endpoint.baseUrl)
        if (cleanToken.isNotEmpty()) {
            ed.putString(endpoint.tokenPrefKey, cleanToken)
        }
        ed.apply()
    }

    fun getToken(prefs: SharedPreferences, endpoint: HomeAssistantProto.Endpoint): String? =
        prefs.getString(endpoint.tokenPrefKey, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun getLastServerUrl(prefs: SharedPreferences): String? =
        prefs.getString(PREF_LAST_URL, null)?.trim()?.takeIf { it.isNotEmpty() }

    private fun resolveToken(endpoint: HomeAssistantProto.Endpoint, explicitToken: String? = null): String? {
        explicitToken?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val ctx = appContext ?: return null
        return getToken(AppPrefs.get(ctx), endpoint)
    }

    // ── mDNS Hub Discovery (`_home-assistant._tcp.`) ─────────────────────────

    /** Discovers local Home Assistant hubs via Android NsdManager mDNS. Blocking; call off main thread. */
    fun discoverHubs(context: Context, timeoutMs: Long = 2200L): List<DiscoveredHub> {
        bindContext(context)
        val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return emptyList()
        val found = ConcurrentHashMap<String, DiscoveredHub>()
        val started = CountDownLatch(1)

        @Suppress("DEPRECATION")
        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String?) { started.countDown() }
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) { started.countDown() }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                runCatching {
                    nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val host = (info.host as? Inet4Address)?.hostAddress
                                ?: info.host?.hostAddress
                                ?: return
                            if (!LanHostValidator.isPrivateLanHost(host)) return
                            val port = info.port.takeIf { it in 1..65535 } ?: HomeAssistantProto.DEFAULT_PORT
                            val scheme = if (port == 443) "https" else "http"
                            val ep = HomeAssistantProto.Endpoint(scheme, host, port)
                            val name = info.serviceName?.trim()?.takeIf { it.isNotEmpty() } ?: "Home Assistant"
                            found.putIfAbsent(ep.hostPort, DiscoveredHub(ep, name))
                        }
                    })
                }
            }
        }

        val registered = runCatching {
            nsd.discoverServices(HomeAssistantProto.MDNS_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            true
        }.getOrDefault(false)

        if (registered) {
            runCatching { started.await(400L, TimeUnit.MILLISECONDS) }
            val waitMs = timeoutMs.coerceIn(500L, 4000L)
            runCatching { Thread.sleep(waitMs) }
            runCatching { nsd.stopServiceDiscovery(discoveryListener) }
        }

        return found.values.sortedBy { it.name.lowercase() }
    }

    // ── REST API Operations ──────────────────────────────────────────────────

    private fun sanitizeBearerToken(raw: String?): String? =
        raw?.trim()?.takeIf { it.isNotEmpty() && it.all { ch -> ch.code in 0x21..0x7E } }

    /** Fetches all supported entities and their live initial states from a Home Assistant server. */
    fun fetchEntities(
        context: Context,
        endpoint: HomeAssistantProto.Endpoint,
        token: String,
    ): HomeAssistantProto.FetchResult {
        bindContext(context)
        val cleanToken = sanitizeBearerToken(token) ?: return HomeAssistantProto.FetchResult.Unauthorized
        val client = httpClientFor(context, endpoint)
        val req = Request.Builder()
            .url("${endpoint.baseUrl}/api/states")
            .header("Authorization", "Bearer $cleanToken")
            .header("Accept", "application/json")
            .get()
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                when (resp.code) {
                    200 -> {
                        val body = AppHttp.readBoundedUtf8(resp.body, MAX_STATES_BYTES)
                            ?: return HomeAssistantProto.FetchResult.Error("Response too large")
                        val items = HomeAssistantProto.parseStatesArray(body, endpoint)
                        HomeAssistantProto.FetchResult.Success(items)
                    }
                    401, 403 -> HomeAssistantProto.FetchResult.Unauthorized
                    else -> HomeAssistantProto.FetchResult.Error("HTTP ${resp.code}")
                }
            }
        } catch (e: Exception) {
            HomeAssistantProto.FetchResult.Error(e.message ?: "Connection failed")
        }
    }

    /** Optional hub info probe (`GET /api/config`) used to read the instance's location name & version. */
    fun fetchConfig(
        context: Context,
        endpoint: HomeAssistantProto.Endpoint,
        token: String,
    ): HomeAssistantProto.HubInfo? {
        bindContext(context)
        val cleanToken = sanitizeBearerToken(token) ?: return null
        val client = httpClientFor(context, endpoint)
        val req = Request.Builder()
            .url("${endpoint.baseUrl}/api/config")
            .header("Authorization", "Bearer $cleanToken")
            .header("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.code != 200) return@runCatching null
                val body = AppHttp.readBoundedUtf8(resp.body, MAX_SINGLE_BYTES) ?: return@runCatching null
                HomeAssistantProto.parseConfigInfo(body, endpoint)
            }
        }.getOrNull()
    }

    // ── SmartDeviceDriver Implementation ─────────────────────────────────────

    override fun discover(context: Context, timeoutMs: Long): List<SmartDiscoveredDevice> {
        bindContext(context)
        // If the user has already configured a Home Assistant server + token, surface any new entities
        // automatically during the standard Lights scan as well.
        val prefs = AppPrefs.get(context)
        val lastUrl = getLastServerUrl(prefs) ?: return emptyList()
        val ep = HomeAssistantProto.parseEndpoint(lastUrl) ?: return emptyList()
        val token = getToken(prefs, ep) ?: return emptyList()
        return when (val res = fetchEntities(context, ep, token)) {
            is HomeAssistantProto.FetchResult.Success -> res.devices
            else -> emptyList()
        }
    }

    override fun probeManual(host: String, port: Int): SmartDiscoveredDevice? {
        // Home Assistant is hub-based (requires a token + entity selection); handled via the HA connect flow.
        return null
    }

    override fun fetchState(device: SmartDevice): SmartDeviceState? {
        val ctx = appContext ?: return null
        val ep = HomeAssistantProto.endpointForDevice(device) ?: return null
        val entityId = HomeAssistantProto.entityIdForDevice(device) ?: return null
        val token = sanitizeBearerToken(resolveToken(ep)) ?: return null
        val client = httpClientFor(ctx, ep)
        val req = Request.Builder()
            .url("${ep.baseUrl}/api/states/$entityId")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .get()
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.code != 200) return@runCatching null
                val body = AppHttp.readBoundedUtf8(resp.body, MAX_SINGLE_BYTES) ?: return@runCatching null
                HomeAssistantProto.parseStateJson(body, device)
            }
        }.getOrNull()
    }

    /**
     * Refreshes all Home Assistant devices sharing a hub in a single `GET /api/states` round-trip
     * instead of firing one HTTP request per light/switch.
     */
    override fun fetchStatesBatch(devices: List<SmartDevice>): Map<String, SmartDeviceState>? {
        val ctx = appContext ?: return null
        if (devices.isEmpty()) return emptyMap()
        val grouped = LinkedHashMap<HomeAssistantProto.Endpoint, MutableList<SmartDevice>>()
        for (dev in devices) {
            val ep = HomeAssistantProto.endpointForDevice(dev) ?: continue
            grouped.getOrPut(ep) { ArrayList() }.add(dev)
        }
        val result = HashMap<String, SmartDeviceState>(devices.size)
        for ((ep, hubDevices) in grouped) {
            val token = resolveToken(ep) ?: continue
            val wantedById = hubDevices.associateBy { it.id }
            when (val res = fetchEntities(ctx, ep, token)) {
                is HomeAssistantProto.FetchResult.Success -> {
                    for (item in res.devices) {
                        if (item.device.id in wantedById) {
                            item.initialState?.let { result[item.device.id] = it }
                        }
                    }
                }
                else -> Unit
            }
        }
        return result
    }

    override fun sendCommand(device: SmartDevice, command: SmartCommand): Boolean {
        val ctx = appContext ?: return false
        val ep = HomeAssistantProto.endpointForDevice(device) ?: return false
        val token = sanitizeBearerToken(resolveToken(ep)) ?: return false
        val call = HomeAssistantProto.buildServiceCall(device, command)
            ?: return true // Intentional no-op (e.g. SetPower(false) on a stateless scene)
        val client = httpClientFor(ctx, ep)
        val req = Request.Builder()
            .url("${ep.baseUrl}/api/services/${call.domain}/${call.service}")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .post(call.bodyJson.toRequestBody(JSON_MEDIA))
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                resp.isSuccessful
            }
        }.getOrDefault(false)
    }

    private fun httpClientFor(context: Context, endpoint: HomeAssistantProto.Endpoint) =
        AppHttp.lanClientFor(
            context = context,
            targetIp = endpoint.host,
            trustAll = endpoint.scheme == "https",
            connectTimeoutMs = CONNECT_TIMEOUT_MS,
            readTimeoutMs = READ_TIMEOUT_MS,
        )
}
