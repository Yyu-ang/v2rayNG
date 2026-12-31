package com.v2ray.ang.easytier

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.SettingsMenuItem
import com.v2ray.ang.ui.mobile.compose.SettingsSwitchItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun EasyTierSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<Pair<EasyTierConfig, Boolean>?>(null) }
    LaunchedEffect(context) {
        state = withContext(Dispatchers.IO) { EasyTierConfig.load(context) }
    }
    val (config, preset) = state ?: return
    var editing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    fun save(value: EasyTierConfig) {
        if (saving) return
        saving = true
        scope.launch {
            if (withContext(Dispatchers.IO) { value.save(preset) }) {
                state = value to preset
                editing = false
            } else {
                Toast.makeText(context, R.string.et_save_failed, Toast.LENGTH_LONG).show()
            }
            saving = false
        }
    }

    SettingsSwitchItem(
        title = stringResource(R.string.et_title),
        summary = stringResource(R.string.et_restart),
        checked = config.enabled,
        enabled = !saving,
        onCheckedChange = { enabled ->
            if (enabled && !config.valid()) editing = true
            else save(EasyTierConfig(enabled, config.device, config.network, config.secret, config.peers))
        }
    )
    if (config.enabled || preset) {
        SettingsMenuItem(
            title = stringResource(if (preset) R.string.et_device else R.string.et_edit),
            subtitle = config.device,
            onClick = { editing = true }
        )
    }
    if (editing) {
        val device = remember { TextFieldState(config.device) }
        val network = remember { TextFieldState(config.network) }
        val secret = remember { TextFieldState(if (preset) "" else config.secret) }
        val peers = remember { TextFieldState(config.peers.joinToString("\n")) }
        AlertDialog(
            title = { Text(stringResource(R.string.et_title)) },
            onDismissRequest = { editing = false },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(device, label = { Text(stringResource(R.string.et_device)) },
                        lineLimits = TextFieldLineLimits.SingleLine)
                    if (!preset) {
                        OutlinedTextField(network, label = { Text(stringResource(R.string.et_network)) },
                            lineLimits = TextFieldLineLimits.SingleLine)
                        OutlinedSecureTextField(secret, label = { Text(stringResource(R.string.et_secret)) })
                        OutlinedTextField(peers, label = { Text(stringResource(R.string.et_peers)) })
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    val value = EasyTierConfig(
                        !preset || config.enabled, device.text.toString().trim(), network.text.toString().trim(),
                        if (preset) config.secret else secret.text.toString(),
                        peers.text.toString().split(Regex("[,\\s]+")).filter(String::isNotEmpty)
                    )
                    if (value.valid()) save(value)
                    else Toast.makeText(context, R.string.et_invalid, Toast.LENGTH_LONG).show()
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }
}
