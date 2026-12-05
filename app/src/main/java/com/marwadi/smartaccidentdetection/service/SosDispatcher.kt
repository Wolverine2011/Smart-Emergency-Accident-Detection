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
import kotlinx.coroutines.*

class SosDispatcher(private val context: Context) {
    private val db = AppDatabase.getDatabase(context)
    private val prefs = AppPreferences(context)

    fun dispatchSos(
        impactGForce: Float,
        isTest: Boolean = false,
        onResult: ((SosDispatchResult) -> Unit)? = null
    ) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val result = try {
                if (isTest) {
                    db.accidentDao().insertRecord(AccidentRecord(latitude = 0.0, longitude = 0.0,
                        address = "Practice only", impactGForce = impactGForce, status = "Simulation Test"))
                    SosDispatchResult(isSimulation = true)
                } else {
                    val fix = SosLocationProvider.freshFix(context, timeoutMillis = 10_000)
                    val lat = fix?.latitude ?: prefs.lastKnownLatitude
                    val lng = fix?.longitude ?: prefs.lastKnownLongitude
                    val hasLocation = lat != 0.0 && lng != 0.0 && lat in -90.0..90.0 && lng in -180.0..180.0
                    val mapLink = if (hasLocation) "https://maps.google.com/?q=$lat,$lng" else null

                    val contacts = (com.marwadi.smartaccidentdetection.family.FamilyRepository.protectedContacts() + db.contactDao().getActiveContacts()).mapNotNull { contact ->
                        PhoneNumbers.normalize(contact.phoneNumber)?.let { contact.copy(phoneNumber = it) }
                    }.distinctBy { it.phoneNumber }

                    val message = buildString {
                        appendLine("EMERGENCY SOS: ${prefs.userName.ifBlank { "User" }} may need help.")
                        if (hasLocation) {
                            appendLine("Real-time Location: $mapLink")
                            if (fix != null) {
                                appendLine("GPS: ${fix.description()}")
                            } else {
                                appendLine("Coordinates: %.5f, %.5f".format(java.util.Locale.US, lat, lng))
                            }
                        } else {
                            appendLine("Location: GPS coordinates unavailable; please call immediately.")
                        }
                        if (impactGForce > 0) appendLine("Possible impact: %.1fG".format(java.util.Locale.US, impactGForce))
                        if (prefs.userPhone.isNotBlank()) appendLine("Phone: ${prefs.userPhone}")
                        appendLine("Vehicle: ${prefs.vehicleType}")
                        if (prefs.bloodGroup.isNotBlank()) appendLine("Blood Group: ${prefs.bloodGroup}")
                        append("Automated alert. Please call and arrange help.")
                    }

                    if (hasLocation) {
                        com.marwadi.smartaccidentdetection.family.FamilyRepository.emergencyAlert(
                            lat, lng,
                            reason = if (impactGForce > 0) "CRASH_IMPACT_%.1fG".format(java.util.Locale.US, impactGForce) else "TIMER_OVER_SOS",
                            impact = impactGForce
                        )
                    }

                    var call = "No call requested"
                    suspend fun requestCall() { call = withContext(Dispatchers.Main) {
                        when {
                            !prefs.isAutoCallEnabled -> "Automatic calling is off"
                            contacts.isEmpty() -> "No valid emergency contact to call"
                            else -> initiatePhoneCall(contacts.first().phoneNumber)
                        }
                    } }
                    val sent = try {
                        FamilySmsSender(context.applicationContext).send(contacts, message, onSubmitted = { requestCall() })
                    } catch (_: Exception) {
                        FamilySmsSender.Result(0, contacts.size, 0, "SMS submission failed")
                    }
                    // Missing SMS permission or hardware must not prevent the emergency call.
                    if (call == "No call requested") requestCall()
                    val outcome = SosDispatchResult(contacts.size, sent.sent, sent.failed, sent.unknown, call, location = fix,
                        detail = if (contacts.isEmpty()) "Add an emergency contact first. No SMS or call was made." else "")
                    db.accidentDao().insertRecord(AccidentRecord(
                        latitude = fix?.latitude ?: 0.0, longitude = fix?.longitude ?: 0.0,
                        address = fix?.description() ?: "GPS unavailable",
                        impactGForce = impactGForce,
                        status = if (sent.sent > 0) "SOS Sent" else "SOS Unconfirmed",
                        cancelReason = outcome.summary(),
                        contactsAlertedCount = sent.sent))
                    outcome
                }
            } catch (e: Exception) {
                SosDispatchResult(detail = "SOS could not complete. Use the emergency call button. ${e.localizedMessage.orEmpty()}")
            }
            withContext(Dispatchers.Main) {
                onResult?.invoke(result)
            }
        }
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

