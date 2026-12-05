package com.marwadi.smartaccidentdetection.ui.family

import android.content.Context
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.family.*
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

class FamilyActivity : AccountScreen() {
    private lateinit var cards: LinearLayout
    private lateinit var status: TextView
    private lateinit var bannerContainer: LinearLayout
    private val watchers = mutableListOf<ListenerRegistration>()
    private val liveLabels = mutableListOf<() -> Unit>()
    private var linksJob: Job? = null
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!FamilyRepository.ready) { startActivity(Intent(this, LoginActivity::class.java)); finish(); return }

        label(if (FamilyRepository.role == "parent") "Family dashboard" else "Your family connections", 28f)
        label("${FamilyRepository.name} · ${FamilyRepository.phone}")
        status = label("", 14f)
        bannerContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; content.addView(this) }
        button("Back to safety dashboard") { finish() }

        val intro = card()
        if (FamilyRepository.role == "parent") {
            label("Link a family member", 21f, intro)
            label("Ask the driver to share an invitation from Profile > Family connections. Paste the code here.", 15f, intro)
            val code = field("Invitation code", parent = intro)
            button("Request connection", intro) { action {
                val input = code.text.toString().filterNot { it.isWhitespace() || it == '-' }.uppercase()
                require(input.matches(Regex("[0-9A-F]{16}"))) { "Paste the 16-character invitation code." }
                FamilyRepository.call("redeemInvite", mapOf("code" to input))
                code.text.clear()
                "Request sent. The driver can accept it on their Family screen."
            } }
        } else {
            label("Invite a parent", 21f, intro)
            label("Share a code, then accept the parent's request here to share trips.", 15f, intro)
            val invitation = label("", 20f, intro).apply { setTextIsSelectable(true) }
            button("Share invitation code", intro) { action {
                invitation.text = FamilyRepository.call("createInvite")["code"] as? String ?: error("Invitation unavailable.")
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, invitation.text.toString())
                }, "Share family invitation"))
                "Code valid for 10 minutes. Check here for the connection request."
            } }
        }

        cards = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; content.addView(this) }

        lifecycleScope.launch { FamilyRepository.status.collect { status.text = it } }
        lifecycleScope.launch {
            FamilyRepository.firestoreErrorType.collect { errorType ->
                renderFirestoreBanner(errorType)
            }
        }
    }

    private fun renderFirestoreBanner(errorType: String?) {
        bannerContainer.removeAllViews()
        if (errorType == null) return

        val banner = card(bannerContainer)
        if (errorType == "SERVICE_DISABLED") {
            label("⚠️ Cloud Firestore Not Enabled", 18f, banner).apply {
                setTextColor(ContextCompat.getColor(this@FamilyActivity, R.color.warn))
            }
            label("To sync live GPS tracking & alerts between phones over the internet, enable Cloud Firestore in your Firebase Console (takes 10 seconds):", 14f, banner)
            label("1. Open Firebase Console\n2. Build → Firestore Database\n3. Click 'Create database' (apply the project security rules)", 13f, banner).apply {
                setTextColor(ContextCompat.getColor(this@FamilyActivity, R.color.text_secondary))
            }
            button("Open Firebase Console (1-Click)", banner) {
                runCatching {
                    val uri = Uri.parse("https://console.firebase.google.com/project/smartaccidentdetectionapp/firestore")
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                }.onFailure {
                    Toast.makeText(this, "Open: console.firebase.google.com in browser", Toast.LENGTH_LONG).show()
                }
            }
        } else if (errorType == "PERMISSION_DENIED") {
            label("⚠️ Firestore Permissions Denied", 18f, banner).apply {
                setTextColor(ContextCompat.getColor(this@FamilyActivity, R.color.warn))
            }
            label("Check Security Rules in Firebase Console → Firestore Database → Rules tab.", 14f, banner)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!FamilyRepository.ready) return
        FamilyRepository.connect()
        linksJob = lifecycleScope.launch {
            launch { FamilyRepository.links.collect { render(it) } }
            launch { while (isActive) { liveLabels.toList().forEach { it() }; delay(1000) } }
        }
    }

    override fun onStop() {
        linksJob?.cancel(); watchers.forEach { it.remove() }; watchers.clear(); liveLabels.clear()
        super.onStop()
    }

    private fun action(work: suspend () -> String) {
        if (busy) return
        busy = true
        status.text = "Updating family connection…"
        lifecycleScope.launch {
            try { status.text = work() }
            catch (e: Exception) { status.text = e.localizedMessage ?: "Could not update. Check your connection." }
            finally { busy = false }
        }
    }

    private fun change(link: FamilyLink, action: String, value: Int = 0) = this.action {
        FamilyRepository.call("changeLink", mapOf("id" to link.id, "action" to action, "value" to value))
        "Family connection updated."
    }

    private fun render(links: List<FamilyLink>) {
        watchers.forEach { it.remove() }; watchers.clear(); liveLabels.clear(); cards.removeAllViews()
        val relevant = links.filter { it.status != "removed" }
        if (relevant.isEmpty()) {
            label("No family connections yet.", parent = cards)
            return
        }

        relevant.forEach { link ->
            val parent = FamilyRepository.role == "parent"
            val box = card(cards)
            label(if (parent) link.childName else link.parentName, 22f, box)
            label(if (parent) link.childPhone else link.parentPhone, 15f, box)
            label(when (link.status) {
                "pending" -> "Pending confirmation"
                "removal_requested" -> "Removal requested · emergency contact remains active"
                else -> "Linked · family speed limit ${link.speedLimit} km/h"
            }, 15f, box)

            if (link.status == "pending" && !parent) {
                button("Accept family connection", box) {
                    change(link, "accept")
                }
                button("Decline", box) { change(link, "reject") }
            }

            if (link.protected && !parent) {
                label("Emergency contact protected. GPS sharing only runs during a trip that you start.", 14f, box)
                if (link.status == "active") button("Request removal", box) {
                    MaterialAlertDialogBuilder(this).setTitle("Remove family connection?")
                        .setMessage("Are you sure you want to remove ${link.parentName} from your family contacts?")
                        .setPositiveButton("Remove") { _, _ -> change(link, "requestRemoval") }
                        .setNegativeButton("Cancel", null).show()
                }
            }

            if (link.protected && parent) {
                val limit = field("Family speed limit (30–140 km/h)", InputType.TYPE_CLASS_NUMBER, box).apply { setText(link.speedLimit.toString()) }
                button("Save speed limit", box) {
                    val value = limit.text.toString().toIntOrNull()
                    if (value == null || value !in 30..140) limit.error = "Enter 30 to 140 km/h" else change(link, "setLimit", value)
                }
                if (link.status == "removal_requested") button("Keep connection", box) { change(link, "denyRemoval") }
                button("Remove family connection", box) {
                    MaterialAlertDialogBuilder(this).setTitle("Remove ${link.childName}?")
                        .setMessage("You will stop receiving trip updates and alerts from this family member.")
                        .setPositiveButton("Remove") { _, _ -> change(link, "remove") }
                        .setNegativeButton("Cancel", null).show()
                }
                observeTrip(link, box)
                observeAlerts(link, box)
            }
        }
    }

    private fun observeTrip(link: FamilyLink, box: LinearLayout) {
        val live = label("Waiting for trip update…", 18f, box)
        var latest: DocumentSnapshot? = null
        var connection = "No active trip. Ask driver to turn on Live Tracking."

        val redraw = {
            val doc = latest
            val captured = doc?.getLong("capturedAt") ?: doc?.getLong("endedAt") ?: 0
            val absAge = System.currentTimeMillis() - captured
            val isActive = doc?.exists() == true && doc.getBoolean("active") == true
            val speed = doc?.getDouble("speed")?.toInt()
            val limit = doc?.getLong("limit") ?: link.speedLimit.toLong()

            if (doc?.getBoolean("emergency") == true) {
                live.text = "Last shared SOS · ${DateFormat.getDateTimeInstance().format(Date(captured))}"
                live.setTextColor(ContextCompat.getColor(this@FamilyActivity, R.color.sos))
            } else if (isActive && absAge in 0L until 30_000L && !doc!!.metadata.isFromCache) {
                live.text = "⚡ Live Speed: ${speed?.let { "$it km/h" } ?: "unavailable"}\nUpdated ${absAge / 1000}s ago · Limit: $limit km/h"
                live.setTextColor(ContextCompat.getColor(this@FamilyActivity, if (speed != null && speed > limit) R.color.sos else R.color.safe))
            } else if (doc?.exists() == true) {
                val timeStr = if (captured > 0) DateFormat.getDateTimeInstance().format(Date(captured)) else "recently"
                live.text = "${if (isActive) "Trip update stale" else "Trip ended"}\nLast active: $timeStr"
                live.setTextColor(ContextCompat.getColor(this@FamilyActivity, R.color.text_secondary))
            } else {
                live.text = connection
                live.setTextColor(ContextCompat.getColor(this@FamilyActivity, R.color.text_primary))
            }
        }

        liveLabels.add(redraw)

        watchers.add(FamilyRepository.db.collection("telemetry").document(link.childId).addSnapshotListener(MetadataChanges.INCLUDE) { doc, error ->
            latest = doc?.takeIf { error == null && it.exists() }
            connection = if (error != null) "Trip updates unavailable" else "No trip shared yet"
            redraw()
        })

        button("Open latest shared location in Google Maps", box) {
            val doc = latest
            val lat = doc?.getDouble("latitude")
            val lon = doc?.getDouble("longitude")
            if (lat != null && lon != null && (lat != 0.0 || lon != 0.0)) {
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=$lat,$lon")))
                }.onFailure { status.text = "No map app installed." }
            } else {
                Toast.makeText(this@FamilyActivity, "No active GPS location received yet.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun observeAlerts(link: FamilyLink, box: LinearLayout) {
        label("Recent trip events", 18f, box)
        val history = label("Loading…", 14f, box)
        val childClean = link.childPhone.replace(Regex("[^0-9]"), "")
        val queryId = link.childId.ifBlank { "user_$childClean" }

        watchers.add(FamilyRepository.db.collection("users").document(queryId).collection("events")
            .orderBy("capturedAt", com.google.firebase.firestore.Query.Direction.DESCENDING).limit(10)
            .addSnapshotListener { snapshot, error ->
                history.text = if (error != null) "Trip history unavailable"
                else snapshot?.documents?.joinToString("\n\n") {
                    val kind = when (it.getString("kind")) {
                        "safe_arrival" -> "Trip ended"
                        "sos_alert" -> "Emergency SOS"
                        "overspeed" -> "Speed alert · ${it.getDouble("speed")?.toInt()} km/h · limit ${it.getLong("limit")}"
                        else -> "Trip update"
                    }
                    "$kind\n${DateFormat.getDateTimeInstance().format(Date(it.getLong("capturedAt") ?: 0))}"
                }?.ifBlank { "No recorded trip events." } ?: "No recorded trip events."
            })
    }
}
