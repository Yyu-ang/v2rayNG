package com.v2ray.ang.easytier

import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.enums.PermissionType
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.ui.mobile.base.HelperBaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.SettingsMenuItem
import com.v2ray.ang.ui.mobile.compose.SettingsSwitchItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.resume

@Composable
internal fun EasyTierSettings() {
    val context = LocalContext.current
    SettingsMenuItem(title = stringResource(R.string.et_title), subtitle = stringResource(R.string.et_devices),
        onClick = { context.startActivity(Intent(context, EasyTierActivity::class.java)) })
}

class EasyTierActivity : HelperBaseComponentActivity() {
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) startVpn() else notify(R.string.toast_permission_denied)
    }

    private fun notify(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun startVpn() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            checkAndRequestPermission(PermissionType.ACCESS_LOCAL_NETWORK) {}
        }
        LauncherManager.startEasyTier(this)
    }

    private fun applyVpn(start: Boolean) {
        if (!SettingsManager.isVpnMode() || SettingsManager.isRootMode()) {
            if (start) notify(R.string.et_mode)
            return
        }
        if (!start) return LauncherManager.restartService(this)
        LauncherManager.restartServiceOrStart(this) {
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@restartServiceOrStart
            val request = VpnService.prepare(this)
            if (request == null) startVpn() else permission.launch(request)
        }
    }

    @Composable
    override fun ScreenContent() {
        var state by remember { mutableStateOf<EasyTierProfiles?>(null) }
        var status by remember { mutableStateOf<EasyTierStatus?>(null) }
        var ready by remember { mutableStateOf(false) }
        var events by remember { mutableStateOf<List<String>>(emptyList()) }
        var editing by remember { mutableStateOf<EasyTierConfig?>(null) }
        var deleting by remember { mutableStateOf<EasyTierConfig?>(null) }
        var saving by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(Unit) {
            state = withContext(Dispatchers.IO) {
                runCatching { EasyTierProfiles.load(this@EasyTierActivity) }
                    .onFailure { logEasyTierFailure("load", it) }.getOrNull()
            }
            if (state == null) notify(R.string.toast_config_file_invalid)
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val result = withTimeoutOrNull(2000) {
                        suspendCancellableCoroutine<android.os.Bundle?> { continuation ->
                            MessageHelper.queryEasyTier(this@EasyTierActivity) { continuation.resume(it) }
                        }
                    }
                    ready = result?.getBoolean("ready") == true
                    status = result?.getString("status")?.let {
                        withContext(Dispatchers.Default) { EasyTierStatus.gson.fromJson(it, EasyTierStatus::class.java) }
                    }
                    result?.getStringArrayList("events")?.let { events = it }
                    delay(1500)
                }
            }
        }
        fun save(next: EasyTierProfiles, connect: Boolean = false) {
            if (saving) return
            saving = true
            scope.launch {
                val success = withContext(Dispatchers.IO) {
                    runCatching { next.save(this@EasyTierActivity) }.onFailure { logEasyTierFailure("save", it) }.getOrDefault(false)
                }
                if (success) {
                    val previous = state
                    state = next
                    editing = null
                    deleting = null
                    if (connect || previous?.enabled == true && (previous.active != next.active || !next.enabled)) {
                        status = null
                        applyVpn(connect)
                    }
                } else notify(R.string.et_save_failed)
                saving = false
            }
        }
        Scaffold(topBar = { AppTopBar(stringResource(R.string.et_title), { finish() }, saving) }) { padding ->
            val profiles = state ?: return@Scaffold
            val active = profiles.active
            val live = status?.takeIf { profiles.enabled && it.id == profiles.activeId }
            val connection = when {
                live == null || live.failure != null -> R.string.connection_not_connected
                ready && live.connected -> R.string.connection_connected_tv
                else -> R.string.et_connecting
            }
            val devices = live?.devices.orEmpty()
            LazyColumn(Modifier.padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        SettingsSwitchItem(title = stringResource(connection),
                            summary = "${stringResource(R.string.et_local)}: ${live?.ip ?: stringResource(R.string.et_no_ip)}",
                            checked = profiles.enabled, enabled = !saving && active != null,
                            onCheckedChange = { save(profiles.copy(enabled = it), it) })
                        if (active != null) Text("${active.network} · ${active.device}", Modifier.padding(horizontal = 16.dp))
                        if (active != null) Text(
                            when {
                                active.autoIp -> stringResource(R.string.et_ip_current_auto)
                                active.fixedIp.isNotEmpty() -> stringResource(R.string.et_ip_current_fixed, active.fixedIp)
                                else -> stringResource(R.string.et_ip_unassigned)
                            },
                            Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (active != null && live?.conflict != null) {
                            Text(
                                stringResource(R.string.et_ip_conflict, live.ip.orEmpty(), live.conflict.orEmpty()),
                                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Button(
                                onClick = {
                                    val taken = (devices.mapNotNull { it.ip } +
                                        profiles.profiles.map { it.fixedIp } + listOfNotNull(live.ip)).toSet()
                                    val free = runCatching {
                                        EasyTierIp.generate(active.subnet, taken)
                                    }.getOrNull()
                                    if (free == null) notify(R.string.et_ip_none_free)
                                    else save(profiles.put(active.copy(autoIp = false, fixedIp = free)))
                                },
                                enabled = !saving,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                            ) { Text(stringResource(R.string.et_ip_change_free)) }
                        }
                        if (profiles.enabled) TextButton(onClick = { applyVpn(true) }, enabled = !saving,
                            modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.et_apply)) }
                    }
                }
                if (active != null) item {
                    Card(Modifier.fillMaxWidth()) {
                        SettingsSwitchItem(title = stringResource(R.string.et_fallback),
                            summary = stringResource(if (active.relayFallback) R.string.et_fallback_on else R.string.et_fallback_off),
                            checked = active.relayFallback, enabled = !saving,
                            onCheckedChange = { save(profiles.put(active.copy(relayFallback = it))) })
                        SettingsSwitchItem(title = stringResource(R.string.et_local_relay),
                            summary = stringResource(if (active.allowLocalRelay) R.string.et_local_relay_on else R.string.et_local_relay_off),
                            checked = active.allowLocalRelay, enabled = !saving,
                            onCheckedChange = { save(profiles.put(active.copy(allowLocalRelay = it))) })
                        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                            if (active.relayFallback) {
                                Text(stringResource(R.string.et_priority), style = MaterialTheme.typography.titleSmall)
                                Row(Modifier.fillMaxWidth()) {
                                    listOf(false, true).forEach { public ->
                                        val selected = active.publicFirst == public
                                        Row(Modifier.weight(1f).selectable(selected, enabled = !saving, role = Role.RadioButton,
                                            onClick = { if (!selected) save(profiles.put(active.copy(publicFirst = public))) })
                                            .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            RadioButton(selected, null)
                                            Text(stringResource(if (public) R.string.et_public_first else R.string.et_jump_first),
                                                style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                }
                            }
                            Text(stringResource(R.string.et_reconnect), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.et_network), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Button(onClick = { editing = EasyTierConfig(device = Build.MODEL, id = UUID.randomUUID().toString()) }, enabled = !saving) {
                            Text(stringResource(R.string.et_add))
                        }
                    }
                }
                items(profiles.profiles, key = { it.id }) { profile ->
                    val selected = profile.id == profiles.activeId
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).selectable(selected, enabled = !saving, role = Role.RadioButton,
                            onClick = { save(profiles.copy(activeId = profile.id)) }).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RadioButton(selected, null)
                            Column {
                                Text(profile.network)
                                Text(if (selected) stringResource(R.string.et_current) else profile.device,
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        TextButton(onClick = { editing = profile }, enabled = !saving) { Text(stringResource(R.string.action_edit)) }
                        TextButton(onClick = { deleting = profile }, enabled = !saving) { Text(stringResource(R.string.action_delete)) }
                    }
                }
                item {
                    HorizontalDivider()
                    Text("${stringResource(R.string.et_devices)} (${devices.size})", Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.titleMedium)
                    if (devices.isEmpty()) Text(stringResource(R.string.toast_none_data))
                }
                items(devices) { device ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(if (device.publicServer) stringResource(R.string.et_server, device.name) else device.name, style = MaterialTheme.typography.titleSmall)
                            Text(device.ip ?: stringResource(R.string.et_no_ip), style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(device.ms?.let { "$it ms" } ?: "—")
                        val blocked = !device.direct && live?.relayFallback == false
                        val path = when {
                            device.direct -> stringResource(R.string.et_direct)
                            blocked -> stringResource(R.string.et_relay_off)
                            device.via != null -> stringResource(R.string.et_via, device.via)
                            else -> stringResource(R.string.et_relay)
                        }
                        Text(path, Modifier.weight(1f, fill = false),
                            color = if (blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                    }
                }
                item {
                    HorizontalDivider()
                    Text(stringResource(R.string.et_log), Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
                    Text((events + live?.diagnostics.orEmpty()).joinToString("\n").ifEmpty { stringResource(R.string.toast_none_data) }, Modifier.padding(bottom = 24.dp),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            editing?.let { profile ->
                val taken = (devices.mapNotNull { it.ip } +
                    profiles.profiles.filter { it.id != profile.id }.map { it.fixedIp }).toSet()
                ProfileEditor(
                    profile, saving,
                    liveIp = live?.takeIf { profile.id == profiles.activeId }?.ip,
                    taken = taken,
                    dismiss = { editing = null }
                ) { save(profiles.put(it)) }
            }
            deleting?.let { profile ->
                AlertDialog(onDismissRequest = { deleting = null }, title = { Text(profile.network) },
                    text = { Text(stringResource(R.string.confirm_delete_profile)) },
                    confirmButton = { TextButton({ save(profiles.remove(profile.id)) }, enabled = !saving) { Text(stringResource(R.string.action_delete)) } },
                    dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.action_cancel)) } })
            }
        }
    }
}

@Composable
private fun ProfileEditor(
    profile: EasyTierConfig,
    saving: Boolean,
    liveIp: String?,
    taken: Set<String>,
    dismiss: () -> Unit,
    save: (EasyTierConfig) -> Unit
) {
    val device = remember { TextFieldState(profile.device) }
    val network = remember { TextFieldState(profile.network) }
    val secret = remember { TextFieldState(profile.secret) }
    val peers = remember { TextFieldState(profile.peers.joinToString("\n")) }
    val subnet = remember { TextFieldState(profile.subnet) }
    val servers = remember { TextFieldState(profile.publicNodes.joinToString("\n")) }
    var autoIp by remember { mutableStateOf(profile.autoIp) }
    val fixedIp = remember {
        val last = EasyTierProfiles.lastIp(profile.id)?.takeIf { EasyTierIp.isHost(it, profile.subnet) }
        TextFieldState(
            profile.fixedIp.ifEmpty {
                liveIp?.takeIf { EasyTierIp.isHost(it, profile.subnet) } ?: last
                ?: runCatching {
                    EasyTierIp.generate(profile.subnet, taken)
                }.getOrDefault("")
            }
        )
    }
    var ipError by remember { mutableStateOf<Int?>(null) }
    var invalid by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(if (profile.network.isEmpty()) R.string.et_add else R.string.et_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(network, label = { Text(stringResource(R.string.et_network)) }, lineLimits = TextFieldLineLimits.SingleLine)
                OutlinedSecureTextField(secret, label = { Text(stringResource(R.string.et_secret)) }, textObfuscationMode = TextObfuscationMode.Hidden)
                OutlinedTextField(device, label = { Text(stringResource(R.string.et_device)) }, lineLimits = TextFieldLineLimits.SingleLine)
                OutlinedTextField(subnet, label = { Text(stringResource(R.string.et_subnet)) }, lineLimits = TextFieldLineLimits.SingleLine)
                Text(stringResource(R.string.et_fixed_ip), style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth()) {
                    listOf(false, true).forEach { auto ->
                        val selected = autoIp == auto
                        Row(Modifier.weight(1f).selectable(selected, enabled = !saving, role = Role.RadioButton,
                            onClick = { autoIp = auto; ipError = null })
                            .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            RadioButton(selected, null)
                            Text(stringResource(if (auto) R.string.et_ip_mode_auto else R.string.et_ip_mode_fixed),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (autoIp) {
                    Text(stringResource(R.string.et_ip_auto_desc), style = MaterialTheme.typography.bodySmall)
                } else {
                    OutlinedTextField(
                        fixedIp,
                        label = { Text(stringResource(R.string.et_fixed_ip)) },
                        lineLimits = TextFieldLineLimits.SingleLine,
                        isError = ipError != null,
                        supportingText = {
                            Text(
                                ipError?.let {
                                    if (it == R.string.et_ip_out_of_subnet) {
                                        stringResource(it, subnet.text.toString().trim())
                                    } else stringResource(it)
                                } ?: stringResource(R.string.et_ip_fixed_desc)
                            )
                        }
                    )
                }
                OutlinedTextField(peers, label = { Text(stringResource(R.string.et_peers)) })
                OutlinedTextField(servers, label = { Text(stringResource(R.string.et_servers)) })
                if (invalid) Text(stringResource(R.string.et_invalid), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = {
                val subnetText = subnet.text.toString().trim()
                val ipText = fixedIp.text.toString().trim()
                ipError = when {
                    autoIp || ipText.isEmpty() -> null
                    EasyTierIp.parse(ipText) == null -> R.string.et_ip_invalid_format
                    !EasyTierIp.isHost(ipText, subnetText) -> R.string.et_ip_out_of_subnet
                    else -> null
                }
                if (ipError != null) {
                    invalid = false
                    return@TextButton
                }
                val lease = when {
                    !autoIp && ipText.isNotEmpty() -> ipText
                    !autoIp -> runCatching {
                        EasyTierIp.generate(subnetText, taken)
                    }.getOrDefault("")
                    // Keep the stored lease for switching back, unless the subnet moved.
                    EasyTierIp.isHost(profile.fixedIp, subnetText) -> profile.fixedIp
                    else -> ""
                }
                val config = profile.copy(network = network.text.toString().trim(), secret = secret.text.toString(),
                    subnet = subnetText, autoIp = autoIp, fixedIp = lease,
                    publicNodes = servers.text.lines().map(String::trim).filter(String::isNotEmpty),
                    device = device.text.toString().trim(), peers = peers.text.toString().split(Regex("[,\\s]+")).filter(String::isNotEmpty))
                if (config.valid()) save(config) else invalid = true
            }) { Text(stringResource(R.string.acc_save)) }
        },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.action_cancel)) } })
}

/**
 * The two independent switches on the main screen: proxy VPN and EasyTier private network.
 * Either can run alone; both on means split routing. Toggling one never forces the other.
 */
@Composable
internal fun IndependentSwitchesRow(proxyRunning: Boolean, onToggleProxy: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var profiles by remember { mutableStateOf<EasyTierProfiles?>(null) }
    var busy by remember { mutableStateOf(false) }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { if (it.resultCode == android.app.Activity.RESULT_OK) LauncherManager.startEasyTier(context) }
    LaunchedEffect(Unit) {
        while (isActive) {
            profiles = withContext(Dispatchers.IO) {
                runCatching { EasyTierProfiles.load(context) }.getOrNull()
            }
            delay(2000)
        }
    }
    fun toggleNetwork(enabled: Boolean) {
        val current = profiles ?: return
        if (busy || current.active == null) return
        busy = true
        scope.launch {
            val next = current.copy(enabled = enabled)
            val saved = withContext(Dispatchers.IO) {
                runCatching { next.save(context) }.getOrDefault(false)
            }
            if (saved) {
                profiles = next
                if (!SettingsManager.isVpnMode() || SettingsManager.isRootMode()) {
                    if (enabled) Toast.makeText(context, R.string.et_mode, Toast.LENGTH_LONG).show()
                } else if (enabled) {
                    LauncherManager.restartServiceOrStart(context) {
                        val request = VpnService.prepare(context)
                        if (request == null) LauncherManager.startEasyTier(context) else permission.launch(request)
                    }
                } else {
                    LauncherManager.restartService(context)
                }
            }
            busy = false
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Card(Modifier.weight(1f)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.et_switch_proxy), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall)
                Switch(checked = proxyRunning, onCheckedChange = { onToggleProxy() })
            }
        }
        Card(Modifier.weight(1f).clickable(enabled = profiles?.active == null) {
            context.startActivity(Intent(context, EasyTierActivity::class.java))
        }) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.et_switch_network), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall)
                Switch(
                    checked = profiles?.enabled == true,
                    enabled = !busy && profiles?.active != null,
                    onCheckedChange = { toggleNetwork(it) }
                )
            }
        }
    }
}
