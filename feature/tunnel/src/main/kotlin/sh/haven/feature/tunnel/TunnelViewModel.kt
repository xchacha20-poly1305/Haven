package sh.haven.feature.tunnel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import sh.haven.core.data.db.entities.ConnectionLog
import sh.haven.core.data.repository.ConnectionLogRepository
import sh.haven.core.data.repository.TunnelConfigRepository
import sh.haven.core.tunnel.CloudflareAccessTunnel
import sh.haven.core.tunnel.StunnelClientAuthMode
import sh.haven.core.tunnel.StunnelConfigBlob
import sh.haven.core.tunnel.StunnelTrustMode
import sh.haven.core.tunnel.StunnelTunnel
import sh.haven.core.tunnel.StunnelUpstreamMode
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltViewModel
class TunnelViewModel @Inject constructor(
    private val repository: TunnelConfigRepository,
    private val connectionLogRepository: ConnectionLogRepository,
    private val httpClient: OkHttpClient,
    @ApplicationContext private val appContext: Context? = null,
) : ViewModel() {

    /**
     * Result of a [testCloudflareAccess] call, surfaced inline next to
     * the "Test connection" button. Typealiased to the top-level
     * [CloudflareTunnelTestResult] so the same composable
     * ([CloudflareInlineFields]) renders results produced either here
     * or in another ViewModel (the SSH profile editor, GH #154).
     */
    @Deprecated(
        "Use CloudflareTunnelTestResult directly",
        ReplaceWith("CloudflareTunnelTestResult", "sh.haven.feature.tunnel.CloudflareTunnelTestResult"),
    )
    sealed class CloudflareAccessTestResult {
        data object Idle : CloudflareAccessTestResult()
        data object Running : CloudflareAccessTestResult()
        data class Success(val message: String) : CloudflareAccessTestResult()
        data class Failure(val message: String) : CloudflareAccessTestResult()
    }

    private val _cfTestResult = MutableStateFlow<CloudflareTunnelTestResult>(
        CloudflareTunnelTestResult.Idle,
    )
    val cfTestResult: StateFlow<CloudflareTunnelTestResult> = _cfTestResult.asStateFlow()

    fun resetCfTestResult() {
        _cfTestResult.value = CloudflareTunnelTestResult.Idle
    }

    sealed class StunnelProbeUiState {
        data object Idle : StunnelProbeUiState()
        data object Running : StunnelProbeUiState()
        data class Success(val message: String, val leafSha256: String) : StunnelProbeUiState()
        data class Failure(val message: String) : StunnelProbeUiState()
    }

    private val _stunnelProbeState = MutableStateFlow<StunnelProbeUiState>(StunnelProbeUiState.Idle)
    val stunnelProbeState: StateFlow<StunnelProbeUiState> = _stunnelProbeState.asStateFlow()

    fun resetStunnelProbe() {
        _stunnelProbeState.value = StunnelProbeUiState.Idle
    }

    /**
     * Probe the remote `stunnel` TLS listener (#937):
     * - When [verifyTrust] is true ("Test TLS"), validates the configured CA / pin,
     *   hostname, SNI, and TLS 1.2/1.3 session resumption.
     * - When [verifyTrust] is false ("Fetch & pin cert"), inspects the server's leaf
     *   certificate SHA-256 fingerprint and hands it back to [onPinFetched].
     */
    fun probeStunnel(
        form: StunnelForm,
        verifyTrust: Boolean,
        onPinFetched: ((String) -> Unit)? = null,
    ) {
        val parsedEndpoint = StunnelConfigBlob.parseEndpoint(form.server)
        if (parsedEndpoint == null) {
            _stunnelProbeState.value = StunnelProbeUiState.Failure(
                "Enter a valid stunnel server host or host:port (plain http:// is not supported)",
            )
            return
        }
        val blob = if (verifyTrust) {
            form.toValidatedBlob().getOrElse { err ->
                _stunnelProbeState.value = StunnelProbeUiState.Failure(err.message ?: "Invalid stunnel configuration")
                return
            }
        } else {
            val clientMode = when (form.clientAuthMode) {
                StunnelClientAuthMode.KEYCHAIN ->
                    if (form.clientKeyChainAlias.isNotBlank()) StunnelClientAuthMode.KEYCHAIN else StunnelClientAuthMode.NONE
                StunnelClientAuthMode.PKCS12 ->
                    if (form.clientP12Base64.isNotBlank()) StunnelClientAuthMode.PKCS12 else StunnelClientAuthMode.NONE
                StunnelClientAuthMode.NONE -> StunnelClientAuthMode.NONE
            }
            StunnelConfigBlob(
                host = parsedEndpoint.first,
                port = parsedEndpoint.second,
                sni = form.sni.trim(),
                verifyHost = form.verifyHost.trim().removeSurrounding("[", "]"),
                clientAuthMode = clientMode,
                clientKeyChainAlias = if (clientMode == StunnelClientAuthMode.KEYCHAIN) form.clientKeyChainAlias.trim() else "",
                clientP12Base64 = if (clientMode == StunnelClientAuthMode.PKCS12) form.clientP12Base64.trim() else "",
                clientP12Password = if (clientMode == StunnelClientAuthMode.PKCS12) form.clientP12Password else "",
            )
        }
        _stunnelProbeState.value = StunnelProbeUiState.Running
        viewModelScope.launch {
            val syntheticId = "stunnel-test:${blob.host}:${blob.port}"
            val started = System.currentTimeMillis()
            try {
                val result = withContext(Dispatchers.IO) {
                    StunnelTunnel.probeServer(
                        config = blob,
                        verifyTrust = verifyTrust,
                        checkResumption = verifyTrust,
                        timeoutMs = 8_000,
                        keyChainResolver = appContext?.let { StunnelTunnel.androidKeyChainResolver(it) },
                    )
                }
                if (!verifyTrust) {
                    onPinFetched?.invoke(result.leafSha256)
                }
                val resumeTag = if (verifyTrust) {
                    if (result.sessionResumed) " · session resumption OK" else " · new session (no ticket reuse)"
                } else {
                    " · SHA-256 pinned"
                }
                val clientCertTag = when {
                    result.clientCertSent -> " · mTLS client cert accepted"
                    result.clientCertRequested -> " · server requested client cert (none configured)"
                    blob.clientAuthMode != StunnelClientAuthMode.NONE -> " · client cert configured (server did not request)"
                    else -> ""
                }
                val sniTag = result.sniSent.takeIf { it.isNotEmpty() }?.let { " · SNI $it" }.orEmpty()
                val summary = "${result.protocol} (${result.cipherSuite})$sniTag$resumeTag$clientCertTag\n${result.leafSubject}\nSHA-256: ${result.leafSha256}"
                _stunnelProbeState.value = StunnelProbeUiState.Success(summary, result.leafSha256)
                connectionLogRepository.logEvent(
                    profileId = syntheticId,
                    status = ConnectionLog.Status.CONNECTED,
                    durationMs = System.currentTimeMillis() - started,
                    details = "stunnel TLS probe: ${result.protocol} ${result.cipherSuite}$resumeTag$clientCertTag",
                )
            } catch (e: Throwable) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                _stunnelProbeState.value = StunnelProbeUiState.Failure(msg)
                connectionLogRepository.logEvent(
                    profileId = syntheticId,
                    status = ConnectionLog.Status.FAILED,
                    durationMs = System.currentTimeMillis() - started,
                    details = "stunnel TLS probe failed: $msg",
                )
            }
        }
    }

    /**
     * Build a transient [CloudflareAccessTunnel] from the form's current
     * state and try a single dial+close against the Cloudflare Tunnel
     * endpoint.
     *
     * Success means the WebSocket upgrade completed. Failure carries the
     * diagnostic detail produced by `CloudflareAccessTunnel.mapFailure` —
     * typically status code + `cf-ray` + a body excerpt for Cloudflare
     * error pages. The 302→`/cdn-cgi/access/login` case is mapped to a
     * "this route needs Access auth, sign in" hint.
     *
     * JWT is optional — unprotected Tunnel routes need only a hostname.
     *
     * Writes a row to the Connection Log either way so the user has a
     * persistent record after the inline UI clears. The synthetic
     * profileId `cf-tunnel-test:<hostname>` keeps the row out of the
     * per-profile log lookups but visible in the global summary view.
     */
    fun testCloudflareAccess(hostname: String, jwt: String, jumpDestination: String = "") {
        val trimmedHost = hostname.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
        if (trimmedHost.isEmpty()) {
            _cfTestResult.value = CloudflareTunnelTestResult.Failure(
                "Hostname required to test the Cloudflare Tunnel connection",
            )
            return
        }
        _cfTestResult.value = CloudflareTunnelTestResult.Running
        viewModelScope.launch {
            val syntheticId = "cf-tunnel-test:$trimmedHost"
            val started = System.currentTimeMillis()
            try {
                withContext(Dispatchers.IO) {
                    val tunnel = CloudflareAccessTunnel.forTest(
                        hostname = trimmedHost,
                        jwt = jwt.trim(),
                        jumpDestination = jumpDestination.trim(),
                        httpClient = httpClient.newBuilder()
                            .callTimeout(8, TimeUnit.SECONDS)
                            .build(),
                    )
                    try {
                        tunnel.dial(trimmedHost, 22, 8_000).close()
                    } finally {
                        tunnel.close()
                    }
                }
                val msg = if (jwt.isBlank()) {
                    "Cloudflare Tunnel reachable; WebSocket upgrade succeeded (no Access auth)."
                } else {
                    "Cloudflare Tunnel reachable; WebSocket upgrade succeeded with Access JWT."
                }
                _cfTestResult.value = CloudflareTunnelTestResult.Success(msg)
                connectionLogRepository.logEvent(
                    profileId = syntheticId,
                    status = ConnectionLog.Status.CONNECTED,
                    durationMs = System.currentTimeMillis() - started,
                    details = "Cloudflare Tunnel test: $msg",
                )
            } catch (e: Throwable) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                _cfTestResult.value = CloudflareTunnelTestResult.Failure(msg)
                connectionLogRepository.logEvent(
                    profileId = syntheticId,
                    status = ConnectionLog.Status.FAILED,
                    durationMs = System.currentTimeMillis() - started,
                    details = "Cloudflare Tunnel test failed: $msg",
                )
            }
        }
    }

    /**
     * Standalone tunnels only — Cloudflare Tunnels embedded on an SSH
     * profile (GH #154) are hidden from this list; the user manages those
     * through the SSH profile editor.
     */

}

/**
 * Form state for the client-mode `stunnel` TLS tunnel add/edit dialog (#937).
 */
data class StunnelForm(
    val server: String = "",
    val sni: String = "",
    val verifyHost: String = "",
    val upstreamMode: StunnelUpstreamMode = StunnelUpstreamMode.SOCKS5,
    val localPort: String = "",
    val trustMode: StunnelTrustMode = StunnelTrustMode.SYSTEM_CA,
    val caPem: String = "",
    val pinnedSha256: String = "",
    val verifyHostname: Boolean = true,
    val proxyUsername: String = "",
    val proxyPassword: String = "",
    val underlayTunnelId: String = "",
    val underlayNetwork: String = "",
    val clientAuthMode: StunnelClientAuthMode = StunnelClientAuthMode.NONE,
    val clientKeyChainAlias: String = "",
    val clientP12Base64: String = "",
    val clientP12Password: String = "",
) {
    companion object {
        fun from(blob: StunnelConfigBlob?): StunnelForm {
            if (blob == null) return StunnelForm()
            val formattedServer = if (blob.host.contains(':')) {
                "[${blob.host}]:${blob.port}"
            } else {
                "${blob.host}:${blob.port}"
            }
            return StunnelForm(
                server = formattedServer,
                sni = blob.sni,
                verifyHost = blob.verifyHost,
                upstreamMode = blob.upstreamMode,
                localPort = blob.localPort.takeIf { it > 0 }?.toString().orEmpty(),
                trustMode = blob.trustMode,
                caPem = blob.caPem,
                pinnedSha256 = blob.pinnedSha256,
                verifyHostname = blob.verifyHostname,
                proxyUsername = blob.proxyUsername,
                proxyPassword = blob.proxyPassword,
                underlayTunnelId = blob.underlayTunnelId,
                underlayNetwork = blob.underlayNetwork,
                clientAuthMode = blob.clientAuthMode,
                clientKeyChainAlias = blob.clientKeyChainAlias,
                clientP12Base64 = blob.clientP12Base64,
                clientP12Password = blob.clientP12Password,
            )
        }
    }

    fun toValidatedBlob(editingTunnelId: String? = null): Result<StunnelConfigBlob> {
        val endpoint = StunnelConfigBlob.parseEndpoint(server)
            ?: return Result.failure(IllegalArgumentException("Enter a valid stunnel server host or host:port (plain http:// is not supported)"))
        val localPortText = localPort.trim()
        val parsedLocalPort = if (localPortText.isEmpty()) {
            0
        } else {
            val p = localPortText.toIntOrNull()
            if (p == null || p !in 0..65535) {
                return Result.failure(IllegalArgumentException("Local listen port must be between 0 and 65535"))
            }
            p
        }
        val trimmedCa = caPem.trim()
        if (trustMode == StunnelTrustMode.CUSTOM_CA && trimmedCa.isEmpty()) {
            return Result.failure(IllegalArgumentException("Custom CA mode requires at least one PEM certificate"))
        }
        if (trustMode == StunnelTrustMode.CUSTOM_CA) {
            val parsedCerts = runCatching { StunnelTunnel.parsePemCertificates(trimmedCa) }.getOrNull()
            if (parsedCerts.isNullOrEmpty()) {
                return Result.failure(IllegalArgumentException("Could not parse any X.509 PEM certificate from the Custom CA field"))
            }
        }
        val rawPin = pinnedSha256.trim()
        val normalizedPin = if (rawPin.isEmpty()) {
            ""
        } else {
            StunnelConfigBlob.normalizePin(rawPin)
                ?: return Result.failure(IllegalArgumentException("Certificate pin must be a 64-character SHA-256 hex fingerprint or pin-sha256:<base64>"))
        }
        if (trustMode == StunnelTrustMode.PINNED_CERT && normalizedPin.isEmpty()) {
            return Result.failure(IllegalArgumentException("SHA-256 certificate pin mode requires a certificate fingerprint"))
        }
        val trimmedUnderlay = underlayTunnelId.trim()
        if (editingTunnelId != null && trimmedUnderlay.isNotEmpty() && trimmedUnderlay == editingTunnelId) {
            return Result.failure(IllegalArgumentException("A tunnel cannot route its underlay through itself"))
        }

        val trimmedAlias = clientKeyChainAlias.trim()
        val trimmedP12 = clientP12Base64.trim()
        when (clientAuthMode) {
            StunnelClientAuthMode.KEYCHAIN -> {
                if (trimmedAlias.isEmpty()) {
                    return Result.failure(IllegalArgumentException("Choose a client certificate from Android KeyChain"))
                }
            }
            StunnelClientAuthMode.PKCS12 -> {
                if (trimmedP12.isEmpty()) {
                    return Result.failure(IllegalArgumentException("Import a .p12 or .pfx client certificate file"))
                }
                val p12Err = runCatching {
                    StunnelTunnel.validatePkcs12(trimmedP12, clientP12Password)
                }.exceptionOrNull()
                if (p12Err != null) {
                    return Result.failure(IllegalArgumentException(p12Err.message ?: "Could not open PKCS#12 client certificate"))
                }
            }
            StunnelClientAuthMode.NONE -> Unit
        }

        return Result.success(
            StunnelConfigBlob(
                host = endpoint.first,
                port = endpoint.second,
                sni = sni.trim(),
                verifyHost = verifyHost.trim().removeSurrounding("[", "]"),
                upstreamMode = upstreamMode,
                localPort = parsedLocalPort,
                trustMode = trustMode,
                caPem = if (trustMode == StunnelTrustMode.CUSTOM_CA) trimmedCa else "",
                pinnedSha256 = normalizedPin,
                verifyHostname = verifyHostname,
                proxyUsername = proxyUsername.trim(),
                proxyPassword = proxyPassword,
                underlayTunnelId = trimmedUnderlay,
                underlayNetwork = "",
                clientAuthMode = clientAuthMode,
                clientKeyChainAlias = if (clientAuthMode == StunnelClientAuthMode.KEYCHAIN) trimmedAlias else "",
                clientP12Base64 = if (clientAuthMode == StunnelClientAuthMode.PKCS12) trimmedP12 else "",
                clientP12Password = if (clientAuthMode == StunnelClientAuthMode.PKCS12) clientP12Password else "",
            ),
        )
    }
}
