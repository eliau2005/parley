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

/** The few notifications that ask the user for something, because Parley cannot go on without them. */
class Attention(private val context: Context) {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    fun cancel(id: Int) = notifications.cancel(id)

    fun show(id: Int, title: Int, text: Int) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.channel_attention), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            context, id, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        notifications.notify(
            id,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(title))
                .setContentText(context.getString(text))
                .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(text)))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build(),
        )
    }

    companion object {
        const val SIGN_IN = 1
        const val EXPORT = 2
        private const val CHANNEL = "attention"
    }
}
