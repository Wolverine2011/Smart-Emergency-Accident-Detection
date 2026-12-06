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
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.family.*
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

class FamilyActivity : AccountScreen() {
    private lateinit var cards: LinearLayout
    private lateinit var status: TextView
    private val watchers = mutableListOf<Job>()
    private var linksJob: Job? = null
    private lateinit var actionStatus: TextView
    private var inviteCode = ""
    private var inviteUntil = 0L
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!FamilyRepository.ready) { startActivity(Intent(this, LoginActivity::class.java)); finish(); return }

        label(if (FamilyRepository.role == "parent") "Family dashboard" else "Your family connections", 28f)
        label(listOf(FamilyRepository.name, FamilyRepository.phone).filter { it.isNotBlank() }.joinToString(" · "))
        status = label("", 14f)
        button("Back to safety dashboard") { finish() }

        val intro = card()
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (savedInstanceState?.getString("owner") == FamilyRepository.uid) {
            inviteCode = savedInstanceState?.getString("code").orEmpty()
            inviteUntil = savedInstanceState?.getLong("until") ?: 0L
        }
        if (FamilyRepository.role == "parent") {
            label("Link a family member", 21f, intro)
            label("Ask the driver to share an invitation from Profile > Family connections. Paste the code here.", 15f, intro)
            val code = field("Invitation code", parent = intro)
            button("Paste code", intro) {
                val pasted = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                val clean = pasted.filterNot { it.isWhitespace() || it == '-' }.uppercase()
                if (clean.matches(Regex("[0-9A-F]{16}"))) code.setText(clean)
                else code.error = "Copy the driver's invitation code first"
            }
            button("Request connection", intro) { action {
                val input = code.text.toString().filterNot { it.isWhitespace() || it == '-' }.uppercase()
                require(input.matches(Regex("[0-9A-F]{16}"))) { "Paste the 16-character invitation code." }
                FamilyRepository.call("redeemInvite", mapOf("code" to input))
                FamilyRepository.connect()
                code.text.clear()
                "Request sent. The driver can accept it on their Family screen."
            } }
        } else {
            label("Invite a parent", 21f, intro)
            label("Share a code, then accept the parent's request here to share trips.", 15f, intro)
            val invitation = label("", 20f, intro).apply { setTextIsSelectable(true) }
            fun currentCode(): String = inviteCode.takeIf {
                android.os.SystemClock.elapsedRealtime() < inviteUntil
            }.orEmpty()
            invitation.text = currentCode().chunked(4).joinToString(" ")
            button("Create invitation code", intro) { action {
                inviteCode = FamilyRepository.call("createInvite")["code"] as? String ?: error("Invitation unavailable")
                inviteUntil = android.os.SystemClock.elapsedRealtime() + 600_000
                invitation.text = inviteCode.chunked(4).joinToString(" ")
                "Valid for ten minutes or one use. Copy or share this code with your parent."
            } }
            button("Copy code", intro) { action {
                val current = currentCode()
                require(current.isNotEmpty()) { "Create a new invitation code first." }
                clipboard.setPrimaryClip(ClipData.newPlainText("Family invitation", current))
                "Invitation code copied."
            } }
            button("Share code", intro) { action {
                val current = currentCode()
                require(current.isNotEmpty()) { "Create a new invitation code first." }
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, current)
                }, "Share family invitation"))
                "Your parent can paste the code on their Family dashboard."
            } }
        }
        actionStatus = label("", 14f, intro).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }

        cards = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; content.addView(this) }

        lifecycleScope.launch { FamilyRepository.status.collect { status.text = it } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("owner", FamilyRepository.uid)
        outState.putString("code", inviteCode)
        outState.putLong("until", inviteUntil)
    }

    override fun onStart() {
        super.onStart()
        if (!FamilyRepository.ready) return
        FamilyRepository.openDashboard()
        linksJob = lifecycleScope.launch {
            FamilyRepository.links.collect { render(it) }
        }
    }

    override fun onStop() {
        linksJob?.let { it.cancel(); FamilyRepository.closeDashboard() }
        linksJob = null
        watchers.forEach { it.cancel() }; watchers.clear()
        super.onStop()
    }

    private fun action(work: suspend () -> String) {
        if (busy) return
        busy = true
        actionStatus.text = "Updating family connection…"
        lifecycleScope.launch {
            try { actionStatus.text = work() }
            catch (e: Exception) { actionStatus.text = e.localizedMessage ?: "Could not update. Check your connection." }
            finally { busy = false }
        }
    }

    private fun change(link: FamilyLink, action: String, value: Int = 0) = this.action {
        FamilyRepository.call("changeLink", mapOf("id" to link.id, "action" to action, "value" to value))
        FamilyRepository.connect()
        "Family connection updated."
    }

    private fun render(links: List<FamilyLink>) {
        watchers.forEach { it.cancel() }; watchers.clear(); cards.removeAllViews()
        val relevant = links.filter { it.status != "removed" }
        if (relevant.isEmpty()) {
            label("No family connections yet.", parent = cards)
            return
        }

        relevant.forEach { link ->
            val parent = FamilyRepository.role == "parent"
            val box = card(cards)
            label(if (parent) link.childName else link.parentName, 22f, box)
            label(com.marwadi.smartaccidentdetection.data.model.PhoneNumbers.normalize(if (parent) link.childPhone else link.parentPhone) ?: "Phone number not added", 15f, box)
            label(when (link.status) {
                "pending" -> if (parent) "Waiting for driver approval" else "Review this parent’s request to see your trips"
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
            }
        }
    }

    private fun observeTrip(link: FamilyLink, box: LinearLayout) {
        val live = label("Waiting for trip update…", 18f, box)
        val history = label("Loading trip events...", 14f, box)
        var location: Uri? = null
        val mapStatus = label("", 14f, box)
        val maps = button("Open latest shared location in Google Maps", box) {
            location?.let { uri -> runCatching { startActivity(Intent(Intent.ACTION_VIEW,uri)) }
                .onFailure { Toast.makeText(this,"Install a maps app or browser to open this location",Toast.LENGTH_SHORT).show() } }
        }.apply { isEnabled = false }
        watchers.add(lifecycleScope.launch {
            FamilyRepository.trips.collect { snapshot ->
                try {
                    val result = snapshot?.byDriver?.getAsJsonObject(link.childId)
                    if (result == null) {
                        location = null
                        maps.isEnabled = false
                        mapStatus.text = ""
                        live.text = "Syncing shared trip with the family service…"
                        history.text = ""
                        return@collect
                    }
                    val fix = result["telemetry"]?.takeUnless { it.isJsonNull }?.asJsonObject
                    val captured = fix?.get("capturedAt")?.asLong ?: 0L
                    val age = snapshot.refreshedAt - captured
                    val speed = fix?.get("speed")?.takeUnless { it.isJsonNull }?.asDouble?.toInt()
                    live.text = when {
                        fix == null -> "No trip shared yet"
                        fix["emergency"]?.asBoolean == true -> "Last shared SOS"
                        fix["active"]?.asBoolean != true -> "Trip ended"
                        age !in 0L until 30_000L -> "Trip update stale"
                        else -> "Live speed: ${speed?.let { "$it km/h" } ?: "unavailable"} · updated ${age/1000}s ago"
                    }
                    val points = (sequenceOf(fix) + result.getAsJsonArray("events").asSequence().map { it.asJsonObject })
                        .filterNotNull().mapNotNull { point ->
                            val lat = point.get("latitude")?.takeUnless { it.isJsonNull }?.asDouble ?: return@mapNotNull null
                            val lon = point.get("longitude")?.takeUnless { it.isJsonNull }?.asDouble ?: return@mapNotNull null
                            if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return@mapNotNull null
                            val time = (point.get("locationCapturedAt") ?: point.get("capturedAt")).asLong
                            time to Uri.parse("https://maps.google.com/?q=$lat,$lon")
                        }
                    val latest = points.maxByOrNull { it.first }
                    location = latest?.second
                    maps.isEnabled = latest != null
                    val accuracy = fix?.get("accuracy")?.takeIf { latest?.first == captured }?.asDouble?.toInt()
                    mapStatus.text = latest?.let { "Last shared location · " + DateFormat.getDateTimeInstance().format(Date(it.first)) +
                        (accuracy?.let { metres -> " · ±$metres m" } ?: "") }
                        ?: "A map will appear when the driver shares a location during a trip."
                    history.text = result.getAsJsonArray("events").joinToString("\n") { item ->
                        val event = item.asJsonObject
                        val title = when (event["kind"].asString) {
                            "sos_alert" -> "Emergency SOS"
                            "safe_arrival" -> "Trip ended"
                            "check_in" -> "Driver checked in safe"
                            else -> "Speed alert · ${event["speed"].asDouble.toInt()} km/h · limit ${event["limit"].asInt}"
                        }
                        "$title · ${DateFormat.getDateTimeInstance().format(Date(event["capturedAt"].asLong))}"
                    }.ifBlank { "No recorded trip events." }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    location = null
                    maps.isEnabled = false
                    mapStatus.text = ""
                    live.text = "Trip updates unavailable"
                    history.text = ""
                }
            }
        })
    }
}
