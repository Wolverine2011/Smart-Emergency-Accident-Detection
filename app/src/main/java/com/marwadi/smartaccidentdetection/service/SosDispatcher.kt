package com.marwadi.smartaccidentdetection.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.core.app.NotificationCompat
import com.marwadi.smartaccidentdetection.SmartAccidentApp
import com.marwadi.smartaccidentdetection.R
import androidx.core.content.ContextCompat
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.model.AccidentRecord
import com.marwadi.smartaccidentdetection.data.model.PhoneNumbers
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.family.FamilyRepository
import kotlinx.coroutines.*

class SosDispatcher(private val context: Context) {
    private val db = AppDatabase.getDatabase(context)
    private val prefs = AppPreferences(context)

    suspend fun recipients() =
        (FamilyRepository.protectedContacts() + db.contactDao().getActiveContacts())
            .mapNotNull { contact -> PhoneNumbers.normalize(contact.phoneNumber)?.let { contact.copy(phoneNumber = it) } }
            .distinctBy { it.phoneNumber }

    suspend fun dispatchSos(impactGForce: Float, practice: Boolean): SosDispatchResult = withContext(Dispatchers.IO) {
        try {
            if (practice) {
                db.accidentDao().insertRecord(AccidentRecord(latitude = 0.0, longitude = 0.0,
                    address = "Practice only", impactGForce = impactGForce, status = "Simulation Test"))
                SosDispatchResult(isSimulation = true)
            } else sendEmergency(impactGForce)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { SosDispatchResult(detail = "Could not complete SOS. Call your emergency contact. ${e.localizedMessage.orEmpty()}") }
    }

    private suspend fun sendEmergency(impact: Float): SosDispatchResult = coroutineScope {
        val contacts = recipients()
        fun publishLocation(location: SosLocationFix) {
            runCatching {
                FamilyRepository.emergencyAlert(location.latitude, location.longitude,
                    reason = if (impact > 0) "CRASH_IMPACT_%.1fG".format(java.util.Locale.US, impact) else "TIMER_OVER_SOS",
                    impact = impact)
            }
        }
        val expiredAt = System.currentTimeMillis()
        val fix = SosLocationProvider.recentFix(context)?.also(::publishLocation)
        val lateFix = if (fix == null && (contacts.isNotEmpty() || FamilyRepository.ready)) async {
            SosLocationProvider.fixAfterExpiry(context, expiredAt)?.also(::publishLocation)
        } else null
        val name = prefs.userName.ifBlank { "User" }
        val message = buildString {
            appendLine("EMERGENCY SOS: $name may need help. Please call.")
            if (fix != null) appendLine(fix.messageText()) else appendLine("Current location unavailable.")
            if (impact > 0) appendLine("Possible impact: %.1fG".format(java.util.Locale.US, impact))
            if (prefs.userPhone.isNotBlank()) appendLine("Phone: ${prefs.userPhone}")
            if (prefs.vehicleType.isNotBlank()) appendLine("Vehicle: ${prefs.vehicleType}")
            if (prefs.bloodGroup.isNotBlank()) append("Blood group: ${prefs.bloodGroup}")
        }.trimEnd()
        val sender = FamilySmsSender(context)
        var call = "No call requested"
        suspend fun requestCall() {
            call = when {
                !prefs.isAutoCallEnabled -> "Automatic calling is off"
                contacts.isEmpty() -> "No emergency number to call"
                else -> withContext(Dispatchers.Main) { initiatePhoneCall(contacts.first().phoneNumber) }
            }
        }
        val sent = try {
            sender.send(contacts, message, onSubmitted = { requestCall() })
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { FamilySmsSender.Result(0, contacts.size, 0, "SMS submission failed. Check the default SIM.") }
        if (call == "No call requested") requestCall()

        // An absent GPS fix must never hold up the first text or the emergency call.
        val smsSubmitted = sent.sent + sent.unknown > 0
        val updated = if (smsSubmitted || FamilyRepository.ready) lateFix?.await() else null
        lateFix?.cancel()
        val followUp = updated?.takeIf { smsSubmitted }?.let {
            try { sender.send(contacts, "Emergency SOS location for $name\n${it.messageText()}").detail }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { "Location SMS submission failed" }
        }
        val location = fix ?: updated
        val detail = buildString {
            append(if (contacts.isEmpty()) "Add an enabled emergency contact with a complete phone number." else sent.detail)
            if (followUp != null) append("\nLocation update: $followUp")
            append("\n$call")
        }
        val outcome = SosDispatchResult(contacts.size, sent.sent, sent.failed, sent.unknown, call, location = location, detail = detail)
        runCatching {
            db.accidentDao().insertRecord(AccidentRecord(
                latitude = location?.latitude ?: 0.0, longitude = location?.longitude ?: 0.0,
                address = location?.description() ?: "GPS unavailable", impactGForce = impact,
                status = if (sent.sent > 0) "SOS Sent" else "SOS Unconfirmed",
                cancelReason = outcome.summary(), contactsAlertedCount = sent.sent))
        }
        outcome
    }

    private fun initiatePhoneCall(number: String): String {
        val canCall = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        return try {
            val intent = Intent(if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL,
                Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            if (SmartAccidentApp.visibleActivities == 0) {
                // Android may decline a background activity launch without throwing an exception.
                val call = PendingIntent.getActivity(context, 21, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                context.getSystemService(NotificationManager::class.java).notify(1004,
                    NotificationCompat.Builder(context, SmartAccidentApp.CHANNEL_SOS_ALERT_ID)
                        .setSmallIcon(R.drawable.ic_call).setContentTitle("SOS: call your emergency contact")
                        .setContentText("If the call did not start, tap here to call your first contact.")
                        .setContentIntent(call).setAutoCancel(true).setPriority(NotificationCompat.PRIORITY_HIGH)
                        .addAction(R.drawable.ic_call, "Call contact", call).build())
                "Call requested. If it did not open, tap Call contact in the SOS notification."
            } else if (canCall) "Emergency contact call requested" else "Phone opened; tap Call (calling permission is off)"
        } catch (_: Exception) { "Could not open phone. Call your contact manually." }
    }
}

