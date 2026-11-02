package sh.haven.feature.tunnel

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import sh.haven.core.data.db.entities.TunnelConfig
import sh.haven.core.data.db.entities.TunnelConfigType
import sh.haven.core.data.db.entities.typeEnum
import sh.haven.core.tunnel.StunnelConfigBlob
import sh.haven.core.tunnel.StunnelTrustMode
import sh.haven.core.tunnel.StunnelUpstreamMode
import sh.haven.core.tunnel.TunnelForwardProtocol
import sh.haven.core.tunnel.TunnelPortForwardRule
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lists tunnel configs the user has saved, with add + delete.
 * Referenced from [ConnectionsViewModel]'s profile edit flow via the
 * tunnel dropdown's "Manage tunnels..." link, and from Settings.
 *
 * WireGuard is the only backend wired at launch. Tailscale shares the
 * screen but its "Add" path is disabled until the tsnet bridge lands —
 * surfacing as a greyed option communicates the roadmap.
 */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StunnelFields(
    form: StunnelForm,
    carrierTunnels: List<TunnelConfig> = emptyList(),
    probeState: TunnelViewModel.StunnelProbeUiState = TunnelViewModel.StunnelProbeUiState.Idle,
    onLoadCaFile: () -> Unit,
    onProbe: (verifyTrust: Boolean) -> Unit,
    onChange: (StunnelForm) -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
    showLocalPortField: Boolean = true,
) {
    val mono = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
    var upstreamExpanded by remember { mutableStateOf(false) }
    var trustExpanded by remember { mutableStateOf(false) }

    val socksLabel = stringResource(R.string.tunnel_stunnel_upstream_socks5)
    val httpLabel = stringResource(R.string.tunnel_stunnel_upstream_http)
    val rawLabel = stringResource(R.string.tunnel_stunnel_upstream_raw)
    val currentUpstreamLabel = when (form.upstreamMode) {
        StunnelUpstreamMode.SOCKS5 -> socksLabel
        StunnelUpstreamMode.HTTP_PROXY -> httpLabel
        StunnelUpstreamMode.RAW_TCP -> rawLabel
    }

    val trustSystemLabel = stringResource(R.string.tunnel_stunnel_trust_system)
    val trustCustomCaLabel = stringResource(R.string.tunnel_stunnel_trust_custom_ca)
    val trustPinnedLabel = stringResource(R.string.tunnel_stunnel_trust_pinned)
    val currentTrustLabel = when (form.trustMode) {
        StunnelTrustMode.SYSTEM_CA -> trustSystemLabel
        StunnelTrustMode.CUSTOM_CA -> trustCustomCaLabel
        StunnelTrustMode.PINNED_CERT -> trustPinnedLabel
    }

    Column(
        modifier = if (scrollable) modifier.verticalScroll(rememberScrollState()) else modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.tunnel_stunnel_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = form.server,
            onValueChange = { onChange(form.copy(server = it)) },
            label = { Text(stringResource(R.string.tunnel_stunnel_server_label)) },
            placeholder = { Text("proxy.example.com:443", fontFamily = FontFamily.Monospace) },
            supportingText = { Text(stringResource(R.string.tunnel_stunnel_server_help)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
            textStyle = mono,
        )
        OutlinedTextField(
            value = form.sni,
            onValueChange = { onChange(form.copy(sni = it)) },
            label = { Text(stringResource(R.string.tunnel_stunnel_sni_label)) },
            placeholder = { Text("cdn.example.com", fontFamily = FontFamily.Monospace) },
            supportingText = { Text(stringResource(R.string.tunnel_stunnel_sni_help)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
            textStyle = mono,
        )
        OutlinedTextField(
            value = form.verifyHost,
            onValueChange = { onChange(form.copy(verifyHost = it)) },
            label = { Text(stringResource(R.string.tunnel_stunnel_check_host_label)) },
            placeholder = { Text("server.example.com", fontFamily = FontFamily.Monospace) },
            supportingText = { Text(stringResource(R.string.tunnel_stunnel_check_host_help)) },
            singleLine = true,
            enabled = form.trustMode == StunnelTrustMode.SYSTEM_CA ||
                (form.trustMode == StunnelTrustMode.CUSTOM_CA && form.verifyHostname),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
            textStyle = mono,
        )
        ExposedDropdownMenuBox(
            expanded = upstreamExpanded,
            onExpandedChange = { upstreamExpanded = it },
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = currentUpstreamLabel,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.tunnel_stunnel_upstream_label)) },
                supportingText = { Text(stringResource(R.string.tunnel_stunnel_upstream_help)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(upstreamExpanded) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            )
            ExposedDropdownMenu(
                expanded = upstreamExpanded,
                onDismissRequest = { upstreamExpanded = false },
            ) {
                listOf(
                    StunnelUpstreamMode.SOCKS5 to socksLabel,
                    StunnelUpstreamMode.HTTP_PROXY to httpLabel,
                    StunnelUpstreamMode.RAW_TCP to rawLabel,
                ).forEach { (mode, modeLabel) ->
                    DropdownMenuItem(
                        text = { Text(modeLabel) },
                        onClick = {
                            onChange(form.copy(upstreamMode = mode))
                            upstreamExpanded = false
                        },
                    )
                }
            }
        }
        if (showLocalPortField) {
            OutlinedTextField(
                value = form.localPort,
                onValueChange = { onChange(form.copy(localPort = it.filter(Char::isDigit))) },
                label = { Text(stringResource(R.string.tunnel_stunnel_local_port_label)) },
                placeholder = { Text("1080", fontFamily = FontFamily.Monospace) },
                supportingText = { Text(stringResource(R.string.tunnel_stunnel_local_port_help)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                textStyle = mono,
            )
        }
        ExposedDropdownMenuBox(
            expanded = trustExpanded,
            onExpandedChange = { trustExpanded = it },
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = currentTrustLabel,
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.tunnel_stunnel_trust_label)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(trustExpanded) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            )
            ExposedDropdownMenu(
                expanded = trustExpanded,
                onDismissRequest = { trustExpanded = false },
            ) {
                listOf(
                    StunnelTrustMode.SYSTEM_CA to trustSystemLabel,
                    StunnelTrustMode.CUSTOM_CA to trustCustomCaLabel,
                    StunnelTrustMode.PINNED_CERT to trustPinnedLabel,
                ).forEach { (mode, modeLabel) ->
                    DropdownMenuItem(
                        text = { Text(modeLabel) },
                        onClick = {
                            onChange(form.copy(trustMode = mode))
                            trustExpanded = false
                        },
                    )
                }
            }
        }
        if (form.trustMode == StunnelTrustMode.CUSTOM_CA) {
            OutlinedButton(
                onClick = onLoadCaFile,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.FileOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.tunnel_stunnel_load_ca_file))
            }
            sh.haven.core.ui.PrivateKeyboard {
                OutlinedTextField(
                    value = form.caPem,
                    onValueChange = { onChange(form.copy(caPem = it)) },
                    label = { Text(stringResource(R.string.tunnel_stunnel_ca_pem_label)) },
                    placeholder = {
                        Text(
                            "-----BEGIN CERTIFICATE-----\n…\n-----END CERTIFICATE-----",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                        )
                    },
                    singleLine = false,
                    minLines = 5,
                    keyboardOptions = KeyboardOptions(
                        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                    ),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.tunnel_stunnel_verify_host_label),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        stringResource(R.string.tunnel_stunnel_verify_host_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = form.verifyHostname,
                    onCheckedChange = { onChange(form.copy(verifyHostname = it)) },
                )
            }
        }
        OutlinedTextField(
            value = form.pinnedSha256,
            onValueChange = { onChange(form.copy(pinnedSha256 = it)) },
            label = {
                Text(
                    stringResource(
                        if (form.trustMode == StunnelTrustMode.PINNED_CERT) {
                            R.string.tunnel_stunnel_pin_label
                        } else {
                            R.string.tunnel_stunnel_pin_optional_label
                        },
                    ),
                )
            },
            placeholder = { Text("sha256:…", fontFamily = FontFamily.Monospace) },
            supportingText = { Text(stringResource(R.string.tunnel_stunnel_pin_help)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            textStyle = mono,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            val probeRunning = probeState is TunnelViewModel.StunnelProbeUiState.Running
            OutlinedButton(
                onClick = { onProbe(false) },
                enabled = form.server.isNotBlank() && !probeRunning,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.tunnel_stunnel_fetch_pin))
            }
            OutlinedButton(
                onClick = { onProbe(true) },
                enabled = form.server.isNotBlank() && !probeRunning,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    stringResource(
                        if (probeRunning) R.string.tunnel_stunnel_testing else R.string.tunnel_stunnel_test,
                    ),
                )
            }
        }
        when (probeState) {
            is TunnelViewModel.StunnelProbeUiState.Success -> {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = probeState.message,
                        modifier = Modifier.padding(10.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            is TunnelViewModel.StunnelProbeUiState.Failure -> {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = probeState.message,
                        modifier = Modifier.padding(10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
            else -> Unit
        }
        if (form.upstreamMode != StunnelUpstreamMode.RAW_TCP) {
            OutlinedTextField(
                value = form.proxyUsername,
                onValueChange = { onChange(form.copy(proxyUsername = it)) },
                label = { Text(stringResource(R.string.tunnel_stunnel_proxy_user_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            sh.haven.core.ui.PasswordField(
                value = form.proxyPassword,
                onValueChange = { onChange(form.copy(proxyPassword = it)) },
                label = stringResource(R.string.tunnel_stunnel_proxy_pass_label),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
