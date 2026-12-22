package com.nexusia.standalone.poc

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import tsbridge.AndroidNetworkProvider
import tsbridge.Engine
import tsbridge.Tsbridge
import tsbridge.WsEventListener
import java.io.File

class PocMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registerConnectivityProvider(applicationContext)
        val store = PocSecureStore(applicationContext)
        val stateDir = File(filesDir, "tsnet_poc_state").absolutePath

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color(0xFF070B18),
                    surface = Color(0xFF10162B),
                    primary = Color(0xFF7C3AED),
                    secondary = Color(0xFF38BDF8),
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF070B18)) {
                    StandalonePocScreen(stateDir = stateDir, store = store)
                }
            }
        }
    }
}

@Composable
private fun StandalonePocScreen(stateDir: String, store: PocSecureStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine: Engine = remember { Tsbridge.newEngine(stateDir, "nexus-ia-poc-f6") }

    var tsState by remember { mutableStateOf("Stopped") }
    var authUrl by remember { mutableStateOf("") }
    var nodeName by remember { mutableStateOf("") }
    var tailscaleIp by remember { mutableStateOf("") }
    var connected by remember { mutableStateOf(false) }
    var lastError by remember { mutableStateOf("") }

    var bridgeUrl by remember { mutableStateOf(store.loadBridgeUrl()) }
    var tokenInput by remember { mutableStateOf("") }
    var hasStoredToken by remember { mutableStateOf(store.hasToken()) }

    var restResult by remember { mutableStateOf("Sin probar") }
    var restLatencyMs by remember { mutableStateOf<Long?>(null) }
    var wsState by remember { mutableStateOf("Desconectado") }
    val wsEvents = remember { mutableStateListOf<String>() }

    // Sondeo de estado real del motor tsnet cada 1.5s
    LaunchedEffect(engine) {
        while (true) {
            val raw = withContext(Dispatchers.IO) { engine.statusJSON }
            runCatching {
                val obj = JSONObject(raw)
                tsState = obj.optString("state", "Stopped")
                authUrl = obj.optString("auth_url", "")
                nodeName = obj.optString("node_name", "")
                tailscaleIp = obj.optString("tailscale_ip", "")
                connected = obj.optBoolean("connected", false)
                val err = obj.optString("last_error", "")
                if (err.isNotBlank()) lastError = err
            }
            delay(1500L)
        }
    }

    DisposableEffect(engine) {
        onDispose {
            runCatching { engine.close() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Nexus IA Standalone · PoC (Fase 11A)",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF38BDF8),
        )
        Text(
            "Prueba aislada de tsnet embebido en userspace (sin app Tailscale ni VpnService).",
            fontSize = 12.sp,
            color = Color(0xFF94A3B8),
        )

        // Estado del motor tsnet
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF10162B)),
            border = BorderStroke(1.dp, if (connected) Color(0xFF22C55E) else Color(0xFF334155)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Motor tsnet embebido", fontWeight = FontWeight.SemiBold, color = Color(0xFFC084FC))
                Text("Estado: $tsState (${if (connected) "Conectado" else "Sin conexión privada"})", fontSize = 13.sp)
                Text("Nodo: ${nodeName.ifBlank { "Sin autenticar" }}", fontSize = 12.sp, color = Color(0xFF94A3B8))
                Text("IP Tailscale privada: ${tailscaleIp.ifBlank { "—" }}", fontSize = 12.sp, color = Color(0xFF38BDF8))
                if (lastError.isNotBlank()) {
                    Text("Último error: $lastError", fontSize = 11.sp, color = Color(0xFFFCA5A5))
                }
                if (authUrl.isNotBlank()) {
                    Button(
                        onClick = {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Autenticar nodo en navegador (Tailscale oficial)", color = Color(0xFF070B18), fontWeight = FontWeight.Bold)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            lastError = ""
                            scope.launch(Dispatchers.IO) {
                                runCatching { engine.start() }.onFailure { lastError = it.message ?: "Error al iniciar" }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Conectar", fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) { runCatching { engine.reconnect() } }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Reconectar", fontSize = 12.sp) }
                    OutlinedButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) { runCatching { engine.close() } }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Detener", fontSize = 12.sp) }
                }
                OutlinedButton(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            runCatching { engine.resetIdentity() }
                        }
                        lastError = ""
                        wsState = "Desconectado"
                        wsEvents.clear()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Eliminar identidad local de prueba", color = Color(0xFFFCA5A5), fontSize = 12.sp) }
            }
        }

        // Configuración segura del Bridge + pruebas REST y WSS
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF10162B)),
            border = BorderStroke(1.dp, Color(0xFF334155)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Prueba Nexus IA Bridge (HTTPS + WSS)", fontWeight = FontWeight.SemiBold, color = Color(0xFFC084FC))
                OutlinedTextField(
                    value = bridgeUrl,
                    onValueChange = { bridgeUrl = it },
                    label = { Text("URL HTTPS Bridge (MagicDNS *.ts.net)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    label = { Text(if (hasStoredToken) "Token Bridge (guardado en Keystore)" else "Token Bridge / dispositivo") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            store.saveBridgeUrl(bridgeUrl)
                            if (tokenInput.isNotBlank()) {
                                store.saveToken(tokenInput)
                                tokenInput = ""
                                hasStoredToken = true
                            }
                            val tok = store.readToken()
                            val url = "${bridgeUrl.trim().trimEnd('/')}/api/v1/status"
                            restResult = "Consultando por tsnet…"
                            scope.launch(Dispatchers.IO) {
                                val raw = engine.httpGetBridge(url, tok)
                                val obj = runCatching { JSONObject(raw) }.getOrNull()
                                withContext(Dispatchers.Main) {
                                    if (obj != null) {
                                        restLatencyMs = obj.optLong("latency_ms", 0L)
                                        val ok = obj.optBoolean("ok", false)
                                        val code = obj.optInt("status_code", 0)
                                        val err = obj.optString("error", "")
                                        val body = obj.optString("body", "").take(220)
                                        restResult = if (ok) "OK (HTTP $code · ${restLatencyMs} ms)\n$body" else "Error: $err (HTTP $code)\n$body"
                                    } else {
                                        restResult = raw
                                    }
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Probar REST", fontSize = 12.sp) }

                    Button(
                        onClick = {
                            store.saveBridgeUrl(bridgeUrl)
                            if (tokenInput.isNotBlank()) {
                                store.saveToken(tokenInput)
                                tokenInput = ""
                                hasStoredToken = true
                            }
                            val tok = store.readToken()
                            val wssUrl = bridgeUrl.trim().trimEnd('/').replaceFirst("https://", "wss://") + "/api/v1/ws"
                            wsEvents.clear()
                            scope.launch(Dispatchers.IO) {
                                runCatching {
                                    engine.startWebSocket(
                                        wssUrl,
                                        tok,
                                        object : WsEventListener {
                                            override fun onState(state: String?, detail: String?) {
                                                scope.launch(Dispatchers.Main) {
                                                    wsState = "${state.orEmpty()}: ${detail.orEmpty()}"
                                                }
                                            }

                                            override fun onMessage(text: String?) {
                                                val safe = text.orEmpty().take(180)
                                                scope.launch(Dispatchers.Main) {
                                                    wsEvents.add(0, safe)
                                                    if (wsEvents.size > 15) wsEvents.removeAt(wsEvents.lastIndex)
                                                }
                                            }
                                        },
                                    )
                                }.onFailure {
                                    withContext(Dispatchers.Main) { wsState = "Error: ${it.message}" }
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Conectar WSS", fontSize = 12.sp) }
                }

                Text("REST: $restResult", fontSize = 11.5.sp, color = Color(0xFFE2E8F0))
                Text("WSS: $wsState (eventos: ${wsEvents.size})", fontSize = 11.5.sp, color = Color(0xFF38BDF8))
                wsEvents.take(5).forEach { ev ->
                    Text("• $ev", fontSize = 10.5.sp, color = Color(0xFF94A3B8))
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

private fun registerConnectivityProvider(context: Context) {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    Tsbridge.registerAndroidNetworkProvider(
        object : AndroidNetworkProvider {
            override fun getInterfacesJSON(): String {
                val arr = JSONArray()
                val activeNet = cm.activeNetwork
                var idx = 1

                // Añadir siempre loopback para netmon
                arr.put(
                    JSONObject().apply {
                        put("name", "lo")
                        put("index", idx++)
                        put("mtu", 65536)
                        put("up", true)
                        put("loopback", true)
                        put("is_default", false)
                        put("gateway", "")
                        put("addrs", JSONArray().put("127.0.0.1/8").put("::1/128"))
                    }
                )

                val nets = listOfNotNull(activeNet) + cm.allNetworks.filter { it != activeNet }
                val seenNames = mutableSetOf("lo")
                for (net in nets) {
                    val lp = cm.getLinkProperties(net) ?: continue
                    val ifName = lp.interfaceName?.takeIf { it.isNotBlank() } ?: continue
                    if (!seenNames.add(ifName)) continue

                    val addrs = JSONArray()
                    lp.linkAddresses.forEach { la ->
                        val host = la.address.hostAddress?.substringBefore('%')
                        if (!host.isNullOrBlank()) {
                            addrs.put("$host/${la.prefixLength}")
                        }
                    }
                    val gw = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway != null }
                        ?.gateway?.hostAddress?.substringBefore('%') ?: ""

                    arr.put(
                        JSONObject().apply {
                            put("name", ifName)
                            put("index", idx++)
                            put("mtu", if (lp.mtu > 0) lp.mtu else 1500)
                            put("up", true)
                            put("loopback", false)
                            put("is_default", net == activeNet)
                            put("gateway", gw)
                            put("addrs", addrs)
                        }
                    )
                }
                return arr.toString()
            }
        }
    )
}
