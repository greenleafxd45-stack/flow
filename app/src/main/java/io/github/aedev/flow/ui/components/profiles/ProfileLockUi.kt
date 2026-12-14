package io.github.aedev.flow.ui.components.profiles

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.LockReset
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.aedev.flow.R
import io.github.aedev.flow.applock.ProfileLock
import io.github.aedev.flow.data.profile.Profile
import io.github.aedev.flow.data.profile.displayName
import io.github.aedev.flow.data.profile.isLocked
import io.github.aedev.flow.ui.components.shared.FlowNavRow
import io.github.aedev.flow.ui.components.shared.FlowRowGroup
import io.github.aedev.flow.ui.components.shared.flowRowGroupShape
import kotlinx.coroutines.launch

/** The digits field the profile PIN is typed in; it keeps only digits and no more than [ProfileLock.MAX_PIN]. */
@Composable
internal fun ProfilePinField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    imeAction: ImeAction = ImeAction.Done,
    onDone: () -> Unit = {},
) {
    OutlinedTextField(
        value = value,
        onValueChange = { typed -> onValueChange(typed.filter { it in '0'..'9' }.take(ProfileLock.MAX_PIN)) },
        label = { Text(label) },
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = imeAction),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = modifier.fillMaxWidth(),
    )
}

/** Turns a failed [ProfileLock.Attempt] into the line under the field. */
@Composable
internal fun rememberAttemptText(): (ProfileLock.Attempt) -> String? {
    val context = LocalContext.current
    return remember(context) {
        { attempt ->
            when (attempt) {
                ProfileLock.Attempt.Unlocked -> null
                is ProfileLock.Attempt.Wrong -> context.getString(R.string.profile_lock_wrong, attempt.triesLeft)
                is ProfileLock.Attempt.Wait -> context.getString(R.string.profile_lock_wait, attempt.seconds)
            }
        }
    }
}

/** Asks for [profile]'s own PIN, as a dialog, before something that opens it. [onVerified] runs once it is right. */
@Composable
fun ProfilePinDialog(
    profile: Profile,
    verify: suspend (String) -> ProfileLock.Attempt,
    onVerified: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val attemptText = rememberAttemptText()
    var pin by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val submit: () -> Unit = {
        if (!checking && pin.length >= ProfileLock.MIN_PIN) {
            checking = true
            scope.launch {
                val attempt = verify(pin)
                if (attempt == ProfileLock.Attempt.Unlocked) {
                    onVerified()
                } else {
                    error = attemptText(attempt)
                    pin = ""
                }
                checking = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { ProfileAvatar(profile) },
        title = { Text(stringResource(R.string.profile_lock_enter_title, profile.displayName(context))) },
        text = {
            ProfilePinField(
                value = pin,
                onValueChange = {
                    pin = it
                    error = null
                },
                label = stringResource(R.string.profile_lock_pin),
                error = error,
                onDone = submit,
            )
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = !checking && pin.length >= ProfileLock.MIN_PIN) {
                Text(stringResource(R.string.profile_lock_open))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Picks a new PIN: typed twice, [ProfileLock.MIN_PIN] to [ProfileLock.MAX_PIN] digits. */
@Composable
private fun ProfilePinSetupDialog(
    profile: Profile,
    onSet: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var pin by rememberSaveable { mutableStateOf("") }
    var again by rememberSaveable { mutableStateOf("") }
    val mismatch = again.isNotEmpty() && again != pin
    val valid = pin.length >= ProfileLock.MIN_PIN && pin == again
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.profile_lock_set_title, profile.displayName(context))) },
        text = {
            Column {
                Text(
                    stringResource(R.string.profile_lock_set_body, ProfileLock.MIN_PIN, ProfileLock.MAX_PIN),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                ProfilePinField(pin, { pin = it }, stringResource(R.string.profile_lock_pin), imeAction = ImeAction.Next)
                Spacer(Modifier.height(4.dp))
                ProfilePinField(
                    value = again,
                    onValueChange = { again = it },
                    label = stringResource(R.string.profile_lock_pin_again),
                    error = stringResource(R.string.profile_lock_mismatch).takeIf { mismatch },
                    onDone = { if (valid) onSet(pin) },
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSet(pin) }, enabled = valid) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * The profile editor's lock rows: give [profile] a PIN of its own, change it, or take it off. Changing or removing
 * a PIN asks for the current one first.
 */
@Composable
internal fun ProfileLockSection(
    profile: Profile,
    lock: ProfileLock,
) {
    val scope = rememberCoroutineScope()
    var dialog by rememberSaveable { mutableStateOf<LockDialog?>(null) }
    var pendingAfterVerify by rememberSaveable { mutableStateOf<LockDialog?>(null) }
    val locked = profile.isLocked

    FlowRowGroup {
        Column {
            FlowNavRow(
                title = stringResource(if (locked) R.string.profile_lock_change else R.string.profile_lock_set),
                supportingText = stringResource(if (locked) R.string.profile_lock_on_summary else R.string.profile_lock_off_summary),
                onClick = {
                    if (locked) {
                        pendingAfterVerify = LockDialog.SET
                        dialog = LockDialog.VERIFY
                    } else {
                        dialog = LockDialog.SET
                    }
                },
                showChevron = false,
                leadingIcon = if (locked) Icons.Outlined.LockReset else Icons.Outlined.Lock,
                shape = flowRowGroupShape(index = 0, count = if (locked) 2 else 1),
            )
            if (locked) {
                FlowNavRow(
                    title = stringResource(R.string.profile_lock_remove),
                    onClick = {
                        pendingAfterVerify = LockDialog.REMOVE
                        dialog = LockDialog.VERIFY
                    },
                    showChevron = false,
                    leadingIcon = Icons.Outlined.LockOpen,
                    destructive = true,
                    shape = flowRowGroupShape(index = 1, count = 2),
                )
            }
        }
    }

    when (dialog) {
        LockDialog.VERIFY ->
            ProfilePinDialog(
                profile = profile,
                verify = { pin -> lock.verify(profile.id, pin) },
                onVerified = {
                    dialog = pendingAfterVerify
                    if (pendingAfterVerify == LockDialog.REMOVE) {
                        scope.launch { lock.removeLock(profile.id) }
                        dialog = null
                    }
                    pendingAfterVerify = null
                },
                onDismiss = {
                    dialog = null
                    pendingAfterVerify = null
                },
            )
        LockDialog.SET ->
            ProfilePinSetupDialog(
                profile = profile,
                onSet = { pin ->
                    scope.launch { lock.setPin(profile.id, pin) }
                    dialog = null
                },
                onDismiss = { dialog = null },
            )
        else -> Unit
    }
}

private enum class LockDialog { VERIFY, SET, REMOVE }
