package com.yukiorita.halfbrowser.ui.vnc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.yukiorita.halfbrowser.R
import com.yukiorita.halfbrowser.core.VncColorDepth
import com.yukiorita.halfbrowser.core.VncInputDefaults
import com.yukiorita.halfbrowser.core.VncProfile
import com.yukiorita.halfbrowser.core.VncSecurityMode
import com.yukiorita.halfbrowser.vnc.VncConnectionTester
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Add/edit dialog for a VNC profile. [initial] null means "new".
 * Saving is delegated to [onSave]; the dialog owns field state and the
 * connection test so both the Settings tab and the home screen share it.
 */
@Composable
fun VncEditorDialog(
    initial: VncProfile?,
    onDismiss: () -> Unit,
    onSave: (VncProfile) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var host by remember(initial?.id) { mutableStateOf(initial?.host.orEmpty()) }
    var portText by remember(initial?.id) {
        mutableStateOf((initial?.port ?: 5900).toString())
    }
    var password by remember(initial?.id) { mutableStateOf(initial?.password.orEmpty()) }
    var security by remember(initial?.id) {
        mutableStateOf(initial?.securityMode ?: VncSecurityMode.AUTO)
    }
    var colorDepth by remember(initial?.id) {
        mutableStateOf(initial?.colorDepth ?: VncColorDepth.COLOR32)
    }
    var touchpad by remember(initial?.id) {
        mutableStateOf(initial?.input?.touchpadMode ?: true)
    }
    var sensitivity by remember(initial?.id) {
        mutableIntStateOf(initial?.input?.sensitivityPercent ?: 100)
    }
    var autoReconnect by remember(initial?.id) {
        mutableStateOf(initial?.input?.autoReconnect ?: true)
    }
    var clipboardSync by remember(initial?.id) {
        mutableStateOf(initial?.input?.clipboardSync ?: true)
    }
    var showPassword by remember { mutableStateOf(false) }
    var hostError by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testFailed by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }

    fun buildProfile(): VncProfile {
        val now = System.currentTimeMillis()
        val port = portText.toIntOrNull()?.coerceIn(1, 65535) ?: 5900
        return VncProfile(
            id = initial?.id ?: UUID.randomUUID().toString(),
            name = name.trim(),
            host = host.trim(),
            port = port,
            password = password,
            securityMode = security,
            colorDepth = colorDepth,
            trustSelfSignedTls = initial?.trustSelfSignedTls ?: false,
            trustedTlsFingerprintSha256 = initial?.trustedTlsFingerprintSha256.orEmpty(),
            input = VncInputDefaults(
                touchpadMode = touchpad,
                sensitivityPercent = sensitivity,
                autoReconnect = autoReconnect,
                clipboardSync = clipboardSync,
            ),
            createdAt = initial?.createdAt ?: now,
            updatedAt = now,
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (initial == null) R.string.vnc_new_title else R.string.vnc_edit_title,
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.vnc_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it; hostError = false },
                    label = { Text(stringResource(R.string.vnc_host)) },
                    singleLine = true,
                    isError = hostError,
                    supportingText = {
                        if (hostError) Text(stringResource(R.string.vnc_host_required))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = portText,
                    onValueChange = { portText = it.filter { c -> c.isDigit() }.take(5) },
                    label = { Text(stringResource(R.string.vnc_port)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(stringResource(R.string.vnc_password)) },
                    singleLine = true,
                    visualTransformation = if (showPassword) {
                        androidx.compose.ui.text.input.VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        TextButton(onClick = { showPassword = !showPassword }) {
                            Text(
                                stringResource(
                                    if (showPassword) R.string.vnc_hide_password
                                    else R.string.vnc_show_password,
                                ),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = stringResource(R.string.vnc_security),
                    style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                )
                SecurityOption(
                    label = stringResource(R.string.vnc_security_auto),
                    selected = security == VncSecurityMode.AUTO,
                    onClick = { security = VncSecurityMode.AUTO },
                )
                SecurityOption(
                    label = stringResource(R.string.vnc_security_encrypted),
                    selected = security == VncSecurityMode.ENCRYPTED_ONLY,
                    onClick = { security = VncSecurityMode.ENCRYPTED_ONLY },
                )
                SecurityOption(
                    label = stringResource(R.string.vnc_security_vnc),
                    selected = security == VncSecurityMode.VNC_ONLY,
                    onClick = { security = VncSecurityMode.VNC_ONLY },
                )
                SecurityOption(
                    label = stringResource(R.string.vnc_security_none),
                    selected = security == VncSecurityMode.NONE,
                    onClick = { security = VncSecurityMode.NONE },
                )

                Text(
                    text = stringResource(R.string.vnc_color_depth),
                    style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                )
                SecurityOption(
                    label = stringResource(R.string.vnc_color_32),
                    selected = colorDepth == VncColorDepth.COLOR32,
                    onClick = { colorDepth = VncColorDepth.COLOR32 },
                )
                SecurityOption(
                    label = stringResource(R.string.vnc_color_16),
                    selected = colorDepth == VncColorDepth.COLOR16,
                    onClick = { colorDepth = VncColorDepth.COLOR16 },
                )

                Text(
                    text = stringResource(R.string.vnc_input_mode),
                    style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = touchpad, onCheckedChange = { touchpad = it })
                    Text(stringResource(R.string.vnc_input_touchpad_opt))
                    Spacer(Modifier.weight(1f))
                    Text(stringResource(R.string.vnc_input_direct_opt))
                    Checkbox(checked = !touchpad, onCheckedChange = { touchpad = !it })
                }
                Text(
                    text = stringResource(
                        R.string.vnc_sensitivity,
                        sensitivity,
                    ),
                    style = androidx.compose.material3.MaterialTheme.typography.titleSmall,
                )
                Slider(
                    value = sensitivity.toFloat(),
                    onValueChange = { sensitivity = it.toInt() },
                    valueRange = 25f..300f,
                    modifier = Modifier.fillMaxWidth(),
                )
                CheckRow(
                    label = stringResource(R.string.vnc_auto_reconnect),
                    checked = autoReconnect,
                    onCheckedChange = { autoReconnect = it },
                )
                CheckRow(
                    label = stringResource(R.string.vnc_clipboard_sync),
                    checked = clipboardSync,
                    onCheckedChange = { clipboardSync = it },
                )

                Spacer(Modifier.height(4.dp))
                OutlinedButton(
                    onClick = {
                        if (host.isBlank()) {
                            hostError = true
                            return@OutlinedButton
                        }
                        testing = true
                        testResult = null
                        scope.launch {
                            try {
                                val result = VncConnectionTester.test(buildProfile())
                                testFailed = false
                                testResult = result
                            } catch (throwable: Throwable) {
                                testFailed = true
                                testResult = throwable.message
                                    ?: throwable.javaClass.simpleName
                            } finally {
                                testing = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (testing) stringResource(R.string.vnc_testing)
                        else stringResource(R.string.vnc_test_connection),
                    )
                }
                testResult?.let { result ->
                    if (!testFailed) {
                        Text(
                            text = stringResource(R.string.vnc_test_ok, result),
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                        )
                    } else if (result.isNotBlank()) {
                        Text(
                            text = result,
                            style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                            color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (host.isBlank()) {
                        hostError = true
                    } else {
                        onSave(buildProfile())
                    }
                },
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun SecurityOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            text = label,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label)
    }
}
