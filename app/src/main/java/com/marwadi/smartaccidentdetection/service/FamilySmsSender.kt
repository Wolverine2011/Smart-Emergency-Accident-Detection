package com.marwadi.smartaccidentdetection.service

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import com.marwadi.smartaccidentdetection.data.model.EmergencyContact
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** Confirms carrier submission using sent callbacks; recipient delivery is not assumed. */
class FamilySmsSender(private val context: Context) {
    data class Result(val sent: Int, val failed: Int, val unknown: Int, val detail: String)

    suspend fun send(contacts: List<EmergencyContact>, message: String, onSubmitted: (suspend () -> Unit)? = null): Result {
        if (contacts.isEmpty()) return Result(0, 0, 0, "Choose at least one enabled family contact")
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return Result(0, contacts.size, 0, "SMS permission is off; no family messages sent")
        }
        val messagingFeature = if (Build.VERSION.SDK_INT >= 33) PackageManager.FEATURE_TELEPHONY_MESSAGING else PackageManager.FEATURE_TELEPHONY
        if (!context.packageManager.hasSystemFeature(messagingFeature)) {
            return Result(0, contacts.size, 0, "This device cannot send SIM text messages")
        }
        @Suppress("DEPRECATION")
        val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else SmsManager.getDefault()
        if (smsManager == null) return Result(0, contacts.size, 0, "SMS service is unavailable")

        val action = "${context.packageName}.FAMILY_SMS_SENT.${UUID.randomUUID()}"
        val parts = smsManager.divideMessage(message)
        val results = Array(contacts.size) { arrayOfNulls<Boolean>(parts.size) }
        val completed = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != action) return
                val contact = intent.getIntExtra("contact", -1)
                val part = intent.getIntExtra("part", -1)
                if (contact !in results.indices || part !in results[contact].indices) return
                results[contact][part] = resultCode == Activity.RESULT_OK
                if (results.all { row -> row.all { it != null } }) completed.complete(Unit)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            contacts.forEachIndexed { index, contact ->
                try {
                    val sent = ArrayList(parts.mapIndexed { part, _ ->
                        val intent = Intent(action).setPackage(context.packageName)
                            .putExtra("contact", index).putExtra("part", part)
                        PendingIntent.getBroadcast(context, index * 100 + part, intent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    })
                    smsManager.sendMultipartTextMessage(contact.phoneNumber, null, parts, sent, null)
                } catch (_: Exception) {
                    results[index].fill(false)
                }
            }
            onSubmitted?.invoke()
            if (results.all { row -> row.all { it != null } }) completed.complete(Unit)
            withTimeoutOrNull(25_000L) { completed.await() }
            val sent = results.count { row -> row.all { it == true } }
            val failed = results.count { row -> row.any { it == false } }
            val unknown = contacts.size - sent - failed
            val detail = buildString {
                if (sent > 0) append("SMS sent to $sent ${if (sent == 1) "person" else "people"}; delivery unconfirmed")
                if (failed > 0) append("${if (isNotEmpty()) ". " else ""}$failed failed; check your default SMS SIM and signal")
                if (unknown > 0) append("${if (isNotEmpty()) ". " else ""}$unknown awaiting carrier confirmation")
            }
            return Result(sent, failed, unknown, detail)
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }
}
