package app.parley.onboarding

import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.READ_CALL_LOG
import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.READ_MEDIA_AUDIO
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.parley.R

val AllPermissions = listOf(READ_MEDIA_AUDIO, READ_CALL_LOG, READ_CONTACTS, POST_NOTIFICATIONS)

fun Context.isGranted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

fun Context.openAppSettings() =
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

/**
 * Asks for permissions, and opens Android's settings only when Android itself will not ask any more: it offers no
 * rationale both before the question and after a refusal.
 */
@Composable
fun rememberPermissionRequest(onResult: () -> Unit): (Collection<String>) -> Unit {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val done by rememberUpdatedState(onResult)
    var couldExplain by rememberSaveable { mutableStateOf(false) }
    fun explains(permissions: Collection<String>) = permissions.any { activity?.shouldShowRequestPermissionRationale(it) == true }
    val launcher = rememberLauncherForActivityResult(RequestMultiplePermissions()) { answers ->
        if (answers.isNotEmpty() && answers.values.none { it } && !couldExplain && !explains(answers.keys)) context.openAppSettings()
        done()
    }
    return { permissions ->
        couldExplain = explains(permissions)
        launcher.launch(permissions.toTypedArray())
    }
}

fun permissionName(permission: String): Int = when (permission) {
    READ_MEDIA_AUDIO -> R.string.permission_audio
    READ_CALL_LOG -> R.string.permission_call_log
    READ_CONTACTS -> R.string.permission_contacts
    else -> R.string.permission_notifications
}

/** What is granted. */
@Composable
fun rememberGranted(): Set<String> = rememberFromSystem { AllPermissions.filterTo(mutableSetOf(), ::isGranted) }

/** With this battery setting Android runs nothing of Parley's while it is closed. */
fun Context.isBackgroundRestricted() = getSystemService(ActivityManager::class.java).isBackgroundRestricted

@Composable
fun rememberBackgroundRestricted(): Boolean = rememberFromSystem { isBackgroundRestricted() }

/** Read again on every return to the screen: it can change in the system settings. */
@Composable
private fun <T> rememberFromSystem(read: Context.() -> T): T {
    val context = LocalContext.current
    var value by remember { mutableStateOf(context.read()) }
    LifecycleResumeEffect(Unit) {
        value = context.read()
        onPauseOrDispose { }
    }
    return value
}
