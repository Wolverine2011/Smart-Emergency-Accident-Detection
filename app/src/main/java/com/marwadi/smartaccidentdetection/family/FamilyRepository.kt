package com.marwadi.smartaccidentdetection.family

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.marwadi.smartaccidentdetection.BuildConfig
import kotlinx.coroutines.*
import javax.net.ssl.HttpsURLConnection
import java.net.URL
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.UUID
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

data class FamilyTrips(val byDriver: JsonObject, val refreshedAt: Long)

/** The backend owns identities and link permissions. Local copies preserve SOS contacts offline. */
object FamilyRepository {
    private lateinit var context: Context
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listener: Job? = null
    private val mutableLinks = MutableStateFlow<List<FamilyLink>>(emptyList())
    val links = mutableLinks.asStateFlow()
    private val mutableTrips = MutableStateFlow<FamilyTrips?>(null)
    val trips = mutableTrips.asStateFlow()
    private var dashboardViewers = 0
    val status = MutableStateFlow("Family connection initializing...")
    private var telemetryPending = false
    private var lastUpload = 0L
    private var tripGeneration = 0L
    private val local get() = context.getSharedPreferences("verified_account", Context.MODE_PRIVATE)
    val configured: Boolean get() = FirebaseApp.getApps(context).isNotEmpty()
    val uid: String? get() = if (configured) FirebaseAuth.getInstance().currentUser?.takeUnless { it.isAnonymous }?.uid else null
    val ready: Boolean get() = uid?.let { it == local.getString("readyUid", null) && local.getString("apiOrigin", null) == BuildConfig.FAMILY_API_BASE_URL } == true
    val role: String get() = local.getString("role", "normal") ?: "normal"
    val name: String get() = local.getString("name", "") ?: ""
    val phone: String get() = com.marwadi.smartaccidentdetection.data.model.PhoneNumbers.normalize(local.getString("phone", "").orEmpty()).orEmpty()
    val email: String get() = local.getString("email", "") ?: (if (configured) FirebaseAuth.getInstance().currentUser?.email.orEmpty() else "")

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
        listener?.cancel()
        listener = null
        eventUpload?.cancel()
        mutableLinks.value = emptyList()
        mutableTrips.value = null
        local.edit().clear().apply()
        if (configured) {
            runCatching { FirebaseAuth.getInstance().signOut() }
        }
    }

    private suspend fun request(op: String, data: Map<String, Any?> = emptyMap(), owner: String = uid ?: error("Sign in first")): JsonObject {
        val origin = BuildConfig.FAMILY_API_BASE_URL.trimEnd('/')
        check(origin.isNotEmpty()) { "Set FAMILY_API_BASE_URL to your deployed Vercel origin and rebuild." }
        val user = FirebaseAuth.getInstance().currentUser
        check(user != null && user.uid == owner && !user.isAnonymous) { "Account changed. Sign in again." }
        val token = user.getIdToken(false).awaitResult().token ?: error("Sign in again")
        val result = withContext(Dispatchers.IO) {
            val route = when (op) {
                "finishAccount" -> "account"
                "createInvite" -> "invite"
                "redeemInvite" -> "redeem"
                "changeLink" -> when (data["action"]) {
                    "accept" -> "approve"
                    "remove" -> "remove-access"
                    else -> "change-link"
                }
                "telemetry" -> "trip-update"
                "check_in" -> "check-in"
                "safe_arrival" -> "trip-end"
                "sos_alert" -> "sos"
                "links", "trip", "device", "overspeed", "contact-phone" -> op
                else -> error("Unknown family operation")
            }
            val connection = URL("$origin/api/family/$route").openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10000
                connection.readTimeout = 20000
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(gson.toJson(data).toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                if (code !in 200..299) {
                    val detail = runCatching { connection.errorStream.bufferedReader().use {
                        JsonParser.parseReader(it).asJsonObject["error"].asString
                    } }.getOrNull()
                    error(detail ?: "Family service returned HTTP $code")
                }
                connection.inputStream.bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
            } finally { connection.disconnect() }
        }
        check(uid == owner) { "Account changed" }
        return result
    }

    suspend fun call(function: String, data: Map<String, Any> = emptyMap()): Map<*, *> =
        gson.fromJson(request(function, data), Map::class.java)

    suspend fun finishAccountDirect(mode: String, displayName: String, phoneNum: String, accountRole: String, emailAddr: String = "") {
        val user = FirebaseAuth.getInstance().currentUser
        check(user != null && !user.isAnonymous) { "Sign in with your verified account." }
        val result = call("finishAccount",mapOf(
            "mode" to mode, "name" to displayName, "role" to accountRole,
            "phone" to phoneNum, "email" to emailAddr
        ))
        val display = result["name"] as? String ?: error("Account name missing")
        val accountPhone = result["phone"] as? String ?: ""
        if (!ready) {
            listener?.cancel()
            mutableLinks.value = emptyList()
            mutableTrips.value = null
            local.edit().clear().apply()
        }
        local.edit().putString("apiOrigin", BuildConfig.FAMILY_API_BASE_URL).putString("readyUid", user.uid).putString("role", result["role"] as String)
            .putString("name", display).putString("phone", accountPhone)
            .putString("email", result["email"] as? String ?: user.email.orEmpty()).apply()
        AppPreferences(context).apply { userName = display; userPhone = accountPhone }
        connect()
    }

    suspend fun finishAccount(mode: String, displayName: String, accountRole: String, phoneNum: String = "") {
        val cleanPhone = phoneNum.ifBlank { phone }.ifBlank { FirebaseAuth.getInstance().currentUser?.phoneNumber.orEmpty() }
        finishAccountDirect(mode, displayName, cleanPhone, accountRole)
    }

    suspend fun updateContactPhone(number: String) {
        val saved = request("contact-phone", mapOf("phone" to number))["phone"].asString
        local.edit().putString("phone", saved).apply()
        AppPreferences(context).userPhone = saved
        connect()
    }

    fun openDashboard() {
        dashboardViewers++
        connect()
    }

    fun closeDashboard() {
        dashboardViewers--
        if (dashboardViewers == 0) mutableTrips.value = null
    }

    fun connect() {
        if (!ready) return
        val currentUid = uid ?: return
        listener?.cancel()
        listener = scope.launch {
            while (isActive && ready && uid == currentUid) {
                try {
                    val includeTrips = dashboardViewers > 0 && role == "parent"
                    val result = request("links", if (includeTrips) mapOf("includeTrips" to true) else emptyMap(), currentUid)
                    val incoming = gson.fromJson(result.getAsJsonArray("links"), Array<FamilyLink>::class.java).toList()
                    if (incoming != mutableLinks.value) {
                        mutableLinks.value = incoming
                        local.edit().putString("links", gson.toJson(incoming)).apply()
                    }
                    mutableTrips.value = if (includeTrips && dashboardViewers > 0)
                        result.getAsJsonObject("trips")?.let { FamilyTrips(it, System.currentTimeMillis()) } else null
                    status.value = "Family connections synced"
                    scheduleEventUpload(currentUid)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    mutableTrips.value = null
                    status.value = e.localizedMessage ?: "Family service unavailable"
                }
                delay(5000)
            }
        }
        FirebaseMessaging.getInstance().token.addOnSuccessListener { if (uid == currentUid) saveToken(it) }
    }

    fun saveToken(token: String) {
        val owner = uid ?: return
        if (ready && token != local.getString("registeredToken", null)) scope.launch {
            runCatching {
                request("device", mapOf("token" to token), owner)
                local.edit().putString("registeredToken",token).apply()
            }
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
                relation = "Linked family",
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

    fun publish(data: LiveTrackingData, limit: Int) {
        val owner = uid ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!ready || telemetryPending || now - lastUpload < 2000) return
        lastUpload = now
        telemetryPending = true
        val generation = tripGeneration
        scope.launch {
            try {
                request("telemetry",mapOf("latitude" to data.lat, "longitude" to data.lng,
                    "speed" to data.speedKmh, "accuracy" to data.accuracyMetres, "limit" to limit, "capturedAt" to data.timestamp), owner)
            } catch (e: Exception) { status.value = "Trip update unavailable" }
            finally { if (generation == tripGeneration) telemetryPending = false }
        }
    }

    // Persist discrete events until the server commits them. The UUID makes a retry idempotent.
    private var eventUpload: Job? = null
    private fun enqueue(kind: String, fields: Map<String, Any?>) {
        val owner = uid ?: return
        if (!ready) return
        val id = UUID.randomUUID().toString()
        local.edit().putString("event:$owner:$id", gson.toJson(mapOf("kind" to kind,
            "data" to fields + ("id" to id)))).apply()
        scope.launch { scheduleEventUpload(owner) }
    }

    private fun scheduleEventUpload(owner: String) {
        if (eventUpload?.isActive == true || owner != uid) return
        eventUpload = scope.launch {
            for ((key, value) in local.all) {
                if (!key.startsWith("event:$owner:") || value !is String) continue
                try {
                    val entry = JsonParser.parseString(value).asJsonObject
                    val data: Map<String, Any?> = gson.fromJson(entry["data"], object :
                        com.google.gson.reflect.TypeToken<Map<String, Any?>>() {}.type)
                    request(entry["kind"].asString, data, owner)
                    local.edit().remove(key).apply()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (uid != owner) return@launch
                    status.value = "Queued trip events will retry"
                    // A failed push can be retried separately from other saved events.
                    if (e is java.io.IOException) break
                }
            }
        }
    }

    fun checkIn(data: LiveTrackingData) = enqueue("check_in", mapOf(
        "capturedAt" to System.currentTimeMillis(), "latitude" to data.lat, "longitude" to data.lng))

    fun endTrip(last: LiveTrackingData?) {
        tripGeneration++
        val end = System.currentTimeMillis()
        val fields = mutableMapOf<String, Any?>("capturedAt" to end)
        if (last != null && last.timestamp in 1..end) {
            fields["latitude"] = last.lat
            fields["longitude"] = last.lng
            fields["locationCapturedAt"] = last.timestamp
        }
        enqueue("safe_arrival", fields)
    }

    fun overspeed(data: LiveTrackingData, limit: Int) = enqueue("overspeed",mapOf(
        "capturedAt" to data.timestamp,"latitude" to data.lat,"longitude" to data.lng,
        "speed" to data.speedKmh,"limit" to limit))

    fun emergencyAlert(lat: Double, lng: Double, reason: String = "EMERGENCY_SOS", impact: Float = 0f) =
        enqueue("sos_alert",mapOf("capturedAt" to System.currentTimeMillis(),"latitude" to lat,
            "longitude" to lng,"reason" to reason,"impact" to impact))
}
