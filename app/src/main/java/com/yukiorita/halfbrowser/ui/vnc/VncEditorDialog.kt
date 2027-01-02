package com.yukiorita.halfbrowser.ui.vnc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.yukiorita.halfbrowser.R
import com.yukiorita.halfbrowser.core.VncColorDepth
import com.yukiorita.halfbrowser.core.VncInputDefaults
import com.yukiorita.halfbrowser.core.VncInputMode
import com.yukiorita.halfbrowser.core.VncProfile
import com.yukiorita.halfbrowser.core.VncScalingMode
import com.yukiorita.halfbrowser.core.VncSecurityMode
import com.yukiorita.halfbrowser.vnc.VncConnectionTester
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Add/edit dialog for a VNC profile. Full-screen so the soft keyboard can
 * never cover the Save action (the previous AlertDialog implementation had
 * exactly that defect on small screens). [initial] null means "new".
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
    var inputMode by remember(initial?.id) {
        mutableStateOf(initial?.input?.inputMode ?: VncInputMode.TOUCHPAD)
    }
    var scalingMode by remember(initial?.id) {
        mutableStateOf(initial?.input?.scalingMode ?: VncScalingMode.ZOOMABLE)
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
    var backAsEscape by remember(initial?.id) {
        mutableStateOf(initial?.input?.backAsEscape ?: true)
    }
    var viewOnly by remember(initial?.id) {
        mutableStateOf(initial?.input?.viewOnly ?: false)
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
                touchpadMode = inputMode == VncInputMode.TOUCHPAD,
                inputMode = inputMode,
                scalingMode = scalingMode,
                sensitivityPercent = sensitivity,
                autoReconnect = autoReconnect,
                clipboardSync = clipboardSync,
                backAsEscape = backAsEscape,
                viewOnly = viewOnly,
            ),
            createdAt = initial?.createdAt ?: now,
            updatedAt = now,
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(modifier = Modifier.fillMaxSize().imePadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_cancel))
                    }
                    Text(
                        text = stringResource(
                            if (initial == null) R.string.vnc_new_title else R.string.vnc_edit_title,
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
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
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp),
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

                    SectionTitle(stringResource(R.string.vnc_security))
                    RadioRow(stringResource(R.string.vnc_security_auto), security == VncSecurityMode.AUTO) {
                        security = VncSecurityMode.AUTO
                    }
                    RadioRow(stringResource(R.string.vnc_security_encrypted), security == VncSecurityMode.ENCRYPTED_ONLY) {
                        security = VncSecurityMode.ENCRYPTED_ONLY
                    }
                    RadioRow(stringResource(R.string.vnc_security_vnc), security == VncSecurityMode.VNC_ONLY) {
                        security = VncSecurityMode.VNC_ONLY
                    }
                    RadioRow(stringResource(R.string.vnc_security_none), security == VncSecurityMode.NONE) {
                        security = VncSecurityMode.NONE
                    }

                    SectionTitle(stringResource(R.string.vnc_color_depth))
                    RadioRow(stringResource(R.string.vnc_color_32), colorDepth == VncColorDepth.COLOR32) {
                        colorDepth = VncColorDepth.COLOR32
                    }
                    RadioRow(stringResource(R.string.vnc_color_16), colorDepth == VncColorDepth.COLOR16) {
                        colorDepth = VncColorDepth.COLOR16
                    }

                    SectionTitle(stringResource(R.string.vnc_input_mode))
                    RadioRow(stringResource(R.string.vnc_input_touchpad_opt), inputMode == VncInputMode.TOUCHPAD) {
                        inputMode = VncInputMode.TOUCHPAD
                    }
                    RadioRow(stringResource(R.string.vnc_input_direct_swipe), inputMode == VncInputMode.DIRECT_SWIPE_PAN) {
                        inputMode = VncInputMode.DIRECT_SWIPE_PAN
                    }
                    RadioRow(stringResource(R.string.vnc_input_direct_drag), inputMode == VncInputMode.DIRECT_DRAG_PAN) {
                        inputMode = VncInputMode.DIRECT_DRAG_PAN
                    }
                    RadioRow(stringResource(R.string.vnc_input_single), inputMode == VncInputMode.SINGLE_HANDED) {
                        inputMode = VncInputMode.SINGLE_HANDED
                    }
                    Text(
                        text = stringResource(R.string.vnc_sensitivity, sensitivity),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Slider(
                        value = sensitivity.toFloat(),
                        onValueChange = { sensitivity = it.toInt() },
                        valueRange = 25f..300f,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    SectionTitle(stringResource(R.string.vnc_scaling))
                    RadioRow(stringResource(R.string.vnc_scaling_zoomable), scalingMode == VncScalingMode.ZOOMABLE) {
                        scalingMode = VncScalingMode.ZOOMABLE
                    }
                    RadioRow(stringResource(R.string.vnc_scaling_fit), scalingMode == VncScalingMode.FIT_TO_SCREEN) {
                        scalingMode = VncScalingMode.FIT_TO_SCREEN
                    }
                    RadioRow(stringResource(R.string.vnc_scaling_one_to_one), scalingMode == VncScalingMode.ONE_TO_ONE) {
                        scalingMode = VncScalingMode.ONE_TO_ONE
                    }

                    CheckRow(stringResource(R.string.vnc_auto_reconnect), autoReconnect) {
                        autoReconnect = it
                    }
                    CheckRow(stringResource(R.string.vnc_clipboard_sync), clipboardSync) {
                        clipboardSync = it
                    }
                    CheckRow(stringResource(R.string.vnc_back_as_escape), backAsEscape) {
                        backAsEscape = it
                    }
                    CheckRow(stringResource(R.string.vnc_view_only), viewOnly) {
                        viewOnly = it
                    }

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
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else if (result.isNotBlank()) {
                            Text(
                                text = result,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(text = label, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label)
    }
}
