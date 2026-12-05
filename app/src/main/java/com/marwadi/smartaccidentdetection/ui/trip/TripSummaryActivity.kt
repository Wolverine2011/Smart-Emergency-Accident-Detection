package com.marwadi.smartaccidentdetection.ui.trip

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.model.TripSummary
import com.marwadi.smartaccidentdetection.data.pref.TripHistoryStore
import com.marwadi.smartaccidentdetection.databinding.ActivityTripSummaryBinding
import com.marwadi.smartaccidentdetection.ui.widget.springPress
import com.marwadi.smartaccidentdetection.ui.widget.staggerIn
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Shown when a family trip ends: the Drive Score ring plus the numbers behind it.
 *
 * Reads the trip by its end timestamp from [TripHistoryStore]. If no timestamp
 * is passed, the most recent trip is shown.
 */
class TripSummaryActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_ENDED_AT = "extra_trip_ended_at"

        fun intent(context: Context, trip: TripSummary?): Intent =
            Intent(context, TripSummaryActivity::class.java).apply {
                trip?.let { putExtra(EXTRA_ENDED_AT, it.endedAt) }
            }
    }

    private lateinit var binding: ActivityTripSummaryBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityTripSummaryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.summaryScroll.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val store = TripHistoryStore(this)
        val endedAt = intent.getLongExtra(EXTRA_ENDED_AT, -1L)
        val trip = if (endedAt > 0) {
            store.all().firstOrNull { it.endedAt == endedAt } ?: store.mostRecent()
        } else {
            store.mostRecent()
        }
        if (trip == null) {
            finish()
            return
        }

        render(trip)
        binding.btnSummaryDone.setOnClickListener { finish() }
        binding.btnSummaryDone.springPress()
        binding.summaryContent.staggerIn()
    }

    private fun render(trip: TripSummary) {
        // A slight delay lets the ring sweep up after the panel has risen into place.
        binding.summaryScoreRing.postDelayed({
            if (!isFinishing) binding.summaryScoreRing.setScore(trip.score)
        }, 260L)

        binding.tvSummaryNote.text = if (trip.score == null) {
            getString(R.string.summary_no_score)
        } else {
            ""
        }
        binding.tvSummaryDistance.text = String.format(Locale.US, "%.1f km", trip.distanceKm)
        binding.tvSummaryDuration.text = formatDuration(trip.durationMillis)
        binding.tvSummaryTopSpeed.text = String.format(Locale.US, "%d km/h", trip.maxSpeedKmh.toInt())
        binding.tvSummaryHarsh.text = trip.harshEvents.toString()
        binding.tvSummaryOverspeed.text = formatDuration(
            TimeUnit.SECONDS.toMillis(trip.overspeedSeconds.toLong())
        )
        binding.tvSummaryBreakdown.text = getString(R.string.summary_breakdown, trip.speedLimitKmh)
    }

    private fun formatDuration(millis: Long): String {
        val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(millis)
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return when {
            hours > 0 -> "${hours}h ${minutes}m"
            minutes > 0 -> "${minutes}m ${seconds}s"
            else -> "${seconds}s"
        }
    }
}
