package app.parley.background

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import app.parley.MainActivity
import app.parley.R
import app.parley.core.BackupController
import app.parley.core.BackupProblem
import app.parley.core.SettingsRepository
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** The one notification that asks for something: backup is on, but Google wants the user to sign in again. */
class SignInReminder(private val context: Context) {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    suspend fun watch(backup: BackupController, settings: SettingsRepository) {
        combine(backup.state, settings.settings) { state, choices ->
            choices.backupEnabled && state.problem == BackupProblem.NEEDS_SIGN_IN
        }.distinctUntilChanged().collect { needed -> if (needed) show() else notifications.cancel(ID) }
    }

    private fun show() {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.channel_attention), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            context, ID, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        notifications.notify(
            ID,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.notify_sign_in_title))
                .setContentText(context.getString(R.string.notify_sign_in_text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build(),
        )
    }

    private companion object {
        const val CHANNEL = "attention"
        const val ID = 1
    }
}
