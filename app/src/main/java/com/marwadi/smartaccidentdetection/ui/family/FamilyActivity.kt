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
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!FamilyRepository.ready) { startActivity(Intent(this, LoginActivity::class.java)); finish(); return }

        label(if (FamilyRepository.role == "parent") "Family dashboard" else "Your family connections", 28f)
        label("${FamilyRepository.name} · ${FamilyRepository.phone}")
        status = label("", 14f)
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
    }

    override fun onStart() {
        super.onStart()
        if (!FamilyRepository.ready) return
        FamilyRepository.connect()
        linksJob = lifecycleScope.launch {
            launch { FamilyRepository.links.collect { render(it) } }

        }
    }

    override fun onStop() {
        linksJob?.cancel(); watchers.forEach { it.cancel() }; watchers.clear()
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
            }
        }
    }

    private fun observeTrip(link: FamilyLink, box: LinearLayout) {
        val live = label("Waiting for trip update…", 18f, box)
        val history = label("Loading trip events...", 14f, box)
        var location: Uri? = null
        button("Open latest shared location in Google Maps", box) {
            location?.let { runCatching { startActivity(Intent(Intent.ACTION_VIEW,it)) } }
                ?: Toast.makeText(this,"No shared location available",Toast.LENGTH_SHORT).show()
        }
        watchers.add(lifecycleScope.launch {
            while (isActive) {
                try {
                    val result = FamilyRepository.trip(link.childId)
                    val fix = result["telemetry"]?.takeUnless { it.isJsonNull }?.asJsonObject
                    val captured = fix?.get("capturedAt")?.asLong ?: 0L
                    val age = System.currentTimeMillis() - captured
                    val speed = fix?.get("speed")?.takeUnless { it.isJsonNull }?.asDouble?.toInt()
                    live.text = when {
                        fix == null -> "No trip shared yet"
                        fix["emergency"]?.asBoolean == true -> "Last shared SOS"
                        fix["active"]?.asBoolean != true -> "Trip ended"
                        age !in 0L until 30_000L -> "Trip update stale"
                        else -> "Live speed: ${speed?.let { "$it km/h" } ?: "unavailable"} · updated ${age/1000}s ago"
                    }
                    val lat = fix?.get("latitude")?.asDouble
                    val lon = fix?.get("longitude")?.asDouble
                    location = if (lat != null && lon != null && (lat != 0.0 || lon != 0.0))
                        Uri.parse("https://maps.google.com/?q=$lat,$lon") else null
                    history.text = result.getAsJsonArray("events").joinToString("\n") { item ->
                        val event = item.asJsonObject
                        val title = when (event["kind"].asString) {
                            "sos_alert" -> "Emergency SOS"
                            "safe_arrival" -> "Trip ended"
                            else -> "Speed alert · ${event["speed"].asDouble.toInt()} km/h · limit ${event["limit"].asInt}"
                        }
                        "$title · ${DateFormat.getDateTimeInstance().format(Date(event["capturedAt"].asLong))}"
                    }.ifBlank { "No recorded trip events." }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    location = null
                    live.text = "Trip updates unavailable"
                    history.text = ""
                }
                delay(5000)
            }
        })
    }
}
