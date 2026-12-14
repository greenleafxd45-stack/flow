package io.github.aedev.flow.ui.components.applock

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import io.github.aedev.flow.R
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import io.github.aedev.flow.applock.ProfileLock
import io.github.aedev.flow.data.profile.Profile
import io.github.aedev.flow.data.profile.displayName
import io.github.aedev.flow.data.profile.isLocked
import io.github.aedev.flow.ui.components.profiles.ProfileAvatar
import io.github.aedev.flow.ui.components.profiles.ProfilePinDialog
import io.github.aedev.flow.ui.components.profiles.ProfilePinField
import io.github.aedev.flow.ui.components.profiles.ProfileSwitchViewModel
import io.github.aedev.flow.ui.components.profiles.rememberAttemptText
import io.github.aedev.flow.ui.components.profiles.switchRefusalText
import kotlinx.coroutines.launch
import io.github.aedev.flow.applock.AppLock

private val BadgeSize = 72.dp
private val BadgeIconSize = 40.dp
private val ContentMaxWidth = 360.dp

/**
 * What Flow shows while locked, over everything else and blocking touches. The phone's prompt opens by
 * itself once per lock, when Flow is in front; the button opens it again after a cancel. Back leaves
 * Flow rather than reaching the screen underneath.
 */
@Composable
internal fun AppLockScreen(
    appLock: AppLock,
    modifier: Modifier = Modifier,
) {
    val profileLocked by appLock.profileLocked.collectAsStateWithLifecycle()
    if (profileLocked) {
        ProfileLockScreen(appLock, modifier)
    } else {
        DeviceLockScreen(appLock, modifier)
    }
}

@Composable
private fun DeviceLockScreen(
    appLock: AppLock,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focusManager = LocalFocusManager.current
    val unlock = rememberAppUnlock(appLock)
    var prompted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        focusManager.clearFocus(force = true)
        appLock.unlockIfDeviceInsecure()
        if (!prompted) {
            lifecycle.withResumed {
                prompted = true
                unlock()
            }
        }
    }
    BackHandler { (context as? Activity)?.moveTaskToBack(true) }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier.widthIn(max = ContentMaxWidth),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Surface(
                    modifier = Modifier.size(BadgeSize),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(BadgeIconSize))
                    }
                }
                Text(
                    text = stringResource(R.string.app_lock_screen_title),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.app_lock_screen_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Button(onClick = unlock, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                    Icon(
                        Icons.Outlined.Fingerprint,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize),
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.app_lock_unlock))
                }
            }
        }
    }
}

private val ProfileBadgeSize = 88.dp

/**
 * What Flow shows while the running profile's own PIN is needed. The PIN opens this profile; the way out is another
 * profile, which asks for its own PIN when it has one. The phone's unlock is the way back in for someone who forgot
 * the PIN: it opens Flow and takes this profile's PIN off.
 */
@Composable
private fun ProfileLockScreen(
    appLock: AppLock,
    modifier: Modifier = Modifier,
    viewModel: ProfileSwitchViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val attemptText = rememberAttemptText()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val refused by viewModel.refused.collectAsStateWithLifecycle()
    val profiles = state?.profiles.orEmpty()
    val running = profiles.firstOrNull { it.id == viewModel.runningId }
    var pin by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var switchOpen by rememberSaveable { mutableStateOf(false) }
    var pinFor by remember { mutableStateOf<Profile?>(null) }
    val focus = remember { FocusRequester() }
    val forgot =
        rememberAppUnlock(appLock) { succeeded ->
            // The phone's unlock already opened Flow; this profile's PIN goes with it.
            if (succeeded) scope.launch { viewModel.lock.removeLock(viewModel.runningId) }
        }
    val submit: () -> Unit = {
        if (!checking && pin.length >= ProfileLock.MIN_PIN) {
            checking = true
            scope.launch {
                val attempt = viewModel.lock.verify(viewModel.runningId, pin)
                if (attempt == ProfileLock.Attempt.Unlocked) {
                    appLock.unlockWithProfilePin()
                } else {
                    error = attemptText(attempt)
                    pin = ""
                }
                checking = false
            }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BackHandler { (context as? Activity)?.moveTaskToBack(true) }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier.widthIn(max = ContentMaxWidth),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (running != null) ProfileAvatar(running, size = ProfileBadgeSize)
                Text(
                    text = stringResource(R.string.profile_lock_screen_title, running?.displayName(context).orEmpty()),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                ProfilePinField(
                    value = pin,
                    onValueChange = {
                        pin = it
                        error = null
                    },
                    label = stringResource(R.string.profile_lock_pin),
                    error = error,
                    onDone = submit,
                    modifier = Modifier.focusRequester(focus),
                )
                Button(onClick = submit, enabled = !checking && pin.length >= ProfileLock.MIN_PIN) {
                    Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.profile_lock_open))
                }
                if (profiles.size > 1) {
                    TextButton(onClick = { switchOpen = true }) { Text(stringResource(R.string.profile_lock_switch)) }
                }
                if (appLock.isDeviceSecure()) {
                    TextButton(onClick = forgot) { Text(stringResource(R.string.profile_lock_forgot)) }
                }
                refused?.let {
                    Text(
                        text = stringResource(switchRefusalText(it.reason)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    if (switchOpen) {
        AlertDialog(
            onDismissRequest = { switchOpen = false },
            title = { Text(stringResource(R.string.profile_lock_switch)) },
            text = {
                Column {
                    profiles.filterNot { it.id == viewModel.runningId }.forEach { profile ->
                        TextButton(
                            onClick = {
                                switchOpen = false
                                viewModel.consumeRefused()
                                if (profile.isLocked) pinFor = profile else viewModel.switchTo(profile.id)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            ProfileAvatar(profile, size = 32.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(profile.displayName(context), modifier = Modifier.weight(1f), maxLines = 1)
                            if (profile.isLocked) Icon(Icons.Outlined.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { switchOpen = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    pinFor?.let { target ->
        ProfilePinDialog(
            profile = target,
            verify = { viewModel.lock.verify(target.id, it) },
            onVerified = {
                pinFor = null
                viewModel.switchToUnlocked(target.id)
            },
            onDismiss = { pinFor = null },
        )
    }
}
