package com.v2ray.ang.easytier

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.InputDialog
import com.v2ray.ang.ui.mobile.compose.InputField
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
        var device by remember { mutableStateOf(config.device) }
        var network by remember { mutableStateOf(config.network) }
        var secret by remember { mutableStateOf(config.secret) }
        var peers by remember { mutableStateOf(config.peers.joinToString("\n")) }
        val fields = mutableListOf(InputField(stringResource(R.string.et_device), device))
        if (!preset) {
            fields.add(InputField(stringResource(R.string.et_network), network))
            fields.add(InputField(stringResource(R.string.et_secret), secret,
                visualTransformation = PasswordVisualTransformation()))
            fields.add(InputField(stringResource(R.string.et_peers), peers, singleLine = false))
        }
        InputDialog(
            title = stringResource(R.string.et_title),
            fields = fields,
            onFieldChange = { index, value ->
                when (index) {
                    0 -> device = value
                    1 -> network = value
                    2 -> secret = value
                    3 -> peers = value
                }
            },
            confirmText = stringResource(R.string.action_ok),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = {
                val value = EasyTierConfig(
                    !preset || config.enabled, device.trim(), network.trim(), secret,
                    peers.split(Regex("[,\\s]+")).filter(String::isNotEmpty)
                )
                if (value.valid()) save(value)
                else Toast.makeText(context, R.string.et_invalid, Toast.LENGTH_LONG).show()
            },
            onDismiss = { editing = false }
        )
    }
}
