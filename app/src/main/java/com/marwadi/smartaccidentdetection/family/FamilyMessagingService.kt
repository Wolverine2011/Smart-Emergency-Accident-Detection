package com.marwadi.smartaccidentdetection.family

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.SmartAccidentApp
import com.marwadi.smartaccidentdetection.ui.family.FamilyActivity

class FamilyMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) { FamilyRepository.saveToken(token) }
    override fun onMessageReceived(message: RemoteMessage) {
        if (!FamilyRepository.ready || message.data["parentId"] != FamilyRepository.uid) return
        val id = message.data["eventId"] ?: return
        val prefs = getSharedPreferences("family_push", MODE_PRIVATE)
        val seen = prefs.getStringSet("seen", emptySet()).orEmpty()
        if (id in seen) return
        val captured = message.data["capturedAt"]?.toLongOrNull() ?: 0L
        val delayed = System.currentTimeMillis() - captured > 60000
        val open = PendingIntent.getActivity(this, 401, Intent(this, FamilyActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, SmartAccidentApp.CHANNEL_SOS_ALERT_ID)
            .setSmallIcon(R.drawable.ic_warning).setContentTitle(if (delayed) "Delayed family speed alert" else "Family speed alert")
            .setContentText(message.data["body"] ?: "Open Family to review the alert")
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.data["body"]))
            .setContentIntent(open).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH).build()
        runCatching { getSystemService(NotificationManager::class.java).notify(id.hashCode(), notification) }
            .onSuccess { prefs.edit().putStringSet("seen", (seen.toList().takeLast(99) + id).toSet()).apply() }
    }
}
