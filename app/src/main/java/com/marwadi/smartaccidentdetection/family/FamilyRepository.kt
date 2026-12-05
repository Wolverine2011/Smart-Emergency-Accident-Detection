package com.marwadi.smartaccidentdetection.family

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.*
import com.google.firebase.messaging.FirebaseMessaging
import com.google.gson.Gson
import com.marwadi.smartaccidentdetection.data.model.EmergencyContact
import com.marwadi.smartaccidentdetection.data.model.LiveTrackingData
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { if (c.isActive) c.resume(it) }
    addOnFailureListener { if (c.isActive) c.resumeWithException(it) }
    addOnCanceledListener { c.cancel() }
}

data class FamilyLink(
    val id: String = "",
    val parentId: String = "",
    val childId: String = "",
    val parentName: String = "",
    val parentPhone: String = "",
    val childName: String = "",
    val childPhone: String = "",
    val status: String = "active",
    val consentVersion: Int = 0,
    val speedLimit: Int = 60
) {
    val protected: Boolean get() = status == "active" || status == "removal_requested"
}

/** The backend owns identities and link permissions. Local copies preserve SOS contacts offline. */
object FamilyRepository {
    private lateinit var context: Context
    private val gson = Gson()
    private var listener: ListenerRegistration? = null
    private val mutableLinks = MutableStateFlow<List<FamilyLink>>(emptyList())
    val links = mutableLinks.asStateFlow()
    val status = MutableStateFlow("Family connection initializing...")
    val firestoreErrorType = MutableStateFlow<String?>(null)
    private var telemetryPending = false
    private var lastUpload = 0L
    private var tripGeneration = 0L
    private val local get() = context.getSharedPreferences("verified_account", Context.MODE_PRIVATE)
    val configured: Boolean get() = FirebaseApp.getApps(context).isNotEmpty()
    val uid: String? get() = if (configured) FirebaseAuth.getInstance().currentUser?.takeUnless { it.isAnonymous }?.uid else null
    val ready: Boolean get() = uid?.let { it == local.getString("readyUid", null) } == true
    val role: String get() = local.getString("role", "normal") ?: "normal"
    val name: String get() = local.getString("name", "") ?: ""
    val phone: String get() = local.getString("phone", "") ?: ""
    val email: String get() = local.getString("email", "") ?: (if (configured) FirebaseAuth.getInstance().currentUser?.email.orEmpty() else "")
    val db get() = FirebaseFirestore.getInstance()

    fun initialize(app: Context) {
        context = app.applicationContext
        FirebaseApp.initializeApp(context)
        if (ready) {
            mutableLinks.value = runCatching {
                gson.fromJson(local.getString("links", "[]"), Array<FamilyLink>::class.java).filter { it.consentVersion == 1 }
            }.getOrDefault(emptyList())
            connect()
        }
    }

    fun signOut() {
        listener?.remove()
        listener = null
        mutableLinks.value = emptyList()
        local.edit().clear().apply()
        if (configured) {
            runCatching { FirebaseAuth.getInstance().signOut() }
        }
    }

    private val functions get() = com.google.firebase.functions.FirebaseFunctions.getInstance("asia-south1")

    suspend fun call(function: String, data: Map<String, Any> = emptyMap()): Map<*, *> {
        check(ready) { "Sign in to connect your family." }
        return functions.getHttpsCallable(function).call(data).awaitResult().data as? Map<*, *>
            ?: error("Incomplete family service response")
    }

    suspend fun finishAccountDirect(mode: String, displayName: String, phoneNum: String, accountRole: String, emailAddr: String = "") {
        val user = FirebaseAuth.getInstance().currentUser
        check(user != null && !user.isAnonymous) { "Sign in with your verified account." }
        val result = functions.getHttpsCallable("finishAccount").call(mapOf(
            "mode" to mode, "name" to displayName, "role" to accountRole,
            "phone" to phoneNum, "email" to emailAddr
        )).awaitResult().data as? Map<*, *> ?: error("Account setup did not complete.")
        val display = result["name"] as? String ?: error("Account name missing")
        val accountPhone = result["phone"] as? String ?: ""
        if (local.getString("readyUid", null) != user.uid) {
            listener?.remove()
            mutableLinks.value = emptyList()
            local.edit().clear().apply()
        }
        local.edit().putString("readyUid", user.uid).putString("role", result["role"] as String)
            .putString("name", display).putString("phone", accountPhone)
            .putString("email", result["email"] as? String ?: user.email.orEmpty()).apply()
        AppPreferences(context).apply { userName = display; userPhone = accountPhone }
        connect()
    }

    suspend fun finishAccount(mode: String, displayName: String, accountRole: String, phoneNum: String = "") {
        val cleanPhone = phoneNum.ifBlank { phone }.ifBlank { FirebaseAuth.getInstance().currentUser?.phoneNumber.orEmpty() }
        finishAccountDirect(mode, displayName, cleanPhone, accountRole)
    }

    fun connect() {
        if (!ready) return
        val currentUid = uid ?: return
        listener?.remove()

        listener = db.collection("links").whereEqualTo(if (role == "parent") "parentId" else "childId", currentUid)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (uid != currentUid || !ready) return@addSnapshotListener
                if (error != null) {
                    val raw = error.localizedMessage.orEmpty()
                    if (raw.contains("SERVICE_DISABLED", true) || raw.contains("not been used in project", true) || raw.contains("API has not been used", true)) {
                        firestoreErrorType.value = "SERVICE_DISABLED"
                        status.value = "⚠️ Cloud Firestore not enabled in Firebase Console"
                    } else if (raw.contains("PERMISSION_DENIED", true)) {
                        firestoreErrorType.value = "PERMISSION_DENIED"
                        status.value = "⚠️ Firestore permissions denied. Check rules in Firebase Console."
                    } else {
                        status.value = "Family connection active (offline/cache mode)"
                    }
                    return@addSnapshotListener
                }
                firestoreErrorType.value = null
                if (snapshot == null) return@addSnapshotListener
                val incoming = snapshot.documents.mapNotNull { doc -> runCatching {
                    doc.toObject(FamilyLink::class.java)?.copy(id = doc.id)
                }.getOrNull() }.filter { it.id == "${it.parentId}_${it.childId}" && it.consentVersion == 1 }
                if (!snapshot.metadata.isFromCache || incoming.isNotEmpty() || snapshot.metadata.hasPendingWrites()) {
                    mutableLinks.value = incoming
                    local.edit().putString("links", gson.toJson(incoming)).apply()
                }
                status.value = if (snapshot.metadata.isFromCache) "Showing saved connections" else "Family connections synced"
            }
        FirebaseMessaging.getInstance().token.addOnSuccessListener { saveToken(it) }
    }

    fun saveToken(token: String) {
        if (!ready) return
        val currentUid = uid ?: return
        val device = local.getString("deviceId", null) ?: java.util.UUID.randomUUID().toString().also {
            local.edit().putString("deviceId", it).apply()
        }
        runCatching {
            db.collection("users").document(currentUid).collection("devices").document(device).set(mapOf("token" to token))
        }
    }

    fun protectedContacts(): List<EmergencyContact> {
        val myUid = uid ?: ""
        return links.value.filter { link -> link.childId == myUid && link.protected
        }.mapIndexed { index, link ->
            EmergencyContact(
                id = -1L - index,
                name = link.parentName.ifBlank { "Parent Guardian" },
                phoneNumber = link.parentPhone,
                relation = "Linked family · approval required",
                priority = 0
            )
        }
    }

    fun effectiveLimit(localLimit: Int): Int {
        val myUid = uid ?: ""
        return links.value.filter { link -> link.childId == myUid && link.protected
        }.fold(localLimit) { limit, link -> minOf(limit, link.speedLimit.coerceIn(30, 140)) }
    }

    fun beginTrip() { tripGeneration++; telemetryPending = false; lastUpload = 0L }

    private fun getBatteryPct(): Int {
        return runCatching {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
            bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        }.getOrDefault(-1)
    }

    fun publish(data: LiveTrackingData, limit: Int) {
        if (!ready || telemetryPending || android.os.SystemClock.elapsedRealtime() - lastUpload < 2000) return
        val currentUid = uid ?: return
        lastUpload = android.os.SystemClock.elapsedRealtime()
        telemetryPending = true
        val generation = tripGeneration
        val battery = getBatteryPct()

        val payload = mapOf(
            "active" to true,
            "speed" to data.speedKmh,
            "latitude" to data.lat,
            "longitude" to data.lng,
            "accuracy" to data.accuracyMetres,
            "limit" to limit,
            "battery" to battery,
            "childName" to name,
            "childPhone" to phone,
            "capturedAt" to data.timestamp,
            "receivedAt" to FieldValue.serverTimestamp()
        )

        runCatching {
            db.collection("telemetry").document(currentUid).set(payload).addOnCompleteListener {
                if (generation == tripGeneration) telemetryPending = false
            }
        }.onFailure { telemetryPending = false }
    }

    fun endTrip() {
        tripGeneration++
        val currentUid = uid ?: return
        if (ready) {
            val payload = mapOf(
                "active" to false,
                "endedAt" to System.currentTimeMillis(),
                "receivedAt" to FieldValue.serverTimestamp()
            )
            runCatching {
                db.collection("telemetry").document(currentUid).set(payload)
                db.collection("users").document(currentUid).collection("events").document().set(mapOf(
                    "kind" to "safe_arrival",
                    "childName" to name,
                    "childPhone" to phone,
                    "capturedAt" to System.currentTimeMillis(),
                    "receivedAt" to FieldValue.serverTimestamp()
                ))
            }
        }
    }

    fun overspeed(data: LiveTrackingData, limit: Int) {
        if (!ready) return
        val currentUid = uid ?: return
        runCatching {
            db.collection("users").document(currentUid).collection("events").document().set(mapOf(
                "kind" to "overspeed",
                "speed" to data.speedKmh,
                "limit" to limit,
                "latitude" to data.lat,
                "longitude" to data.lng,
                "childName" to name,
                "childPhone" to phone,
                "capturedAt" to data.timestamp,
                "receivedAt" to FieldValue.serverTimestamp()
            ))
        }
    }

    fun emergencyAlert(lat: Double, lng: Double, reason: String = "EMERGENCY_SOS", impact: Float = 0f) {
        if (!ready) return
        val currentUid = uid ?: return
        val now = System.currentTimeMillis()
        val payload = mapOf(
            "active" to true,
            "emergency" to true,
            "emergencyReason" to reason,
            "impact" to impact,
            "latitude" to lat,
            "longitude" to lng,
            "childName" to name,
            "childPhone" to phone,
            "capturedAt" to now,
            "receivedAt" to FieldValue.serverTimestamp()
        )
        runCatching {
            db.collection("users").document(currentUid).collection("events").document().set(mapOf(
                "kind" to "sos_alert",
                "reason" to reason,
                "impact" to impact,
                "latitude" to lat,
                "longitude" to lng,
                "childName" to name,
                "childPhone" to phone,
                "capturedAt" to now,
                "receivedAt" to FieldValue.serverTimestamp()
            ))
            db.collection("telemetry").document(currentUid).set(payload, SetOptions.merge())
        }
    }
}
