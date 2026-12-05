package com.marwadi.smartaccidentdetection.ui.simulator

import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.pref.AppPreferences
import com.marwadi.smartaccidentdetection.databinding.ActivityCrashSimulatorBinding
import com.marwadi.smartaccidentdetection.sensor.AccidentDetector
import com.marwadi.smartaccidentdetection.sensor.SensorReading
import com.marwadi.smartaccidentdetection.sensor.VehicleCrashDetector
import com.marwadi.smartaccidentdetection.ui.sos.SosCountdownActivity
import java.util.Locale

class CrashSimulatorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCrashSimulatorBinding
    private lateinit var sensorManager: SensorManager
    private lateinit var accidentDetector: AccidentDetector
    private lateinit var prefs: AppPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCrashSimulatorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Sensor Lab & Simulator"

        prefs = AppPreferences(this)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager

        setupSensors()
        setupListeners()
    }

    private fun setupSensors() {
        accidentDetector = AccidentDetector(
            thresholdGForce = prefs.accelerationThresholdGForce,
            onAccidentDetected = {},
            onLiveReadingUpdate = { reading ->
                updateSensorReadings(reading)
            }
        )

        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        accelerometer?.let {
            sensorManager.registerListener(accidentDetector, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    private fun updateSensorReadings(reading: SensorReading) {
        binding.tvAxisX.text = String.format(Locale.US, "%.2f", reading.ax)
        binding.tvAxisY.text = String.format(Locale.US, "%.2f", reading.ay)
        binding.tvAxisZ.text = String.format(Locale.US, "%.2f", reading.az)

        val gForce = reading.totalGForce
        binding.tvCurrentGForce.text = String.format(Locale.US, "%.2f G", gForce)

        val progressVal = (gForce * 10).toInt().coerceIn(0, 60)
        binding.piGForceGauge.progress = progressVal

        when {
            gForce >= prefs.accelerationThresholdGForce -> {
                binding.tvCurrentGForce.setTextColor(ContextCompat.getColor(this, R.color.sos_red))
                binding.piGForceGauge.setIndicatorColor(ContextCompat.getColor(this, R.color.sos_red))
                binding.tvGForceStatus.text = "High impact reading"
                binding.tvGForceStatus.setTextColor(ContextCompat.getColor(this, R.color.sos_red))
            }
            gForce >= 1.8f -> {
                binding.tvCurrentGForce.setTextColor(ContextCompat.getColor(this, R.color.warning_amber))
                binding.piGForceGauge.setIndicatorColor(ContextCompat.getColor(this, R.color.warning_amber))
                binding.tvGForceStatus.text = "Elevated acceleration"
                binding.tvGForceStatus.setTextColor(ContextCompat.getColor(this, R.color.warning_amber))
            }
            else -> {
                binding.tvCurrentGForce.setTextColor(ContextCompat.getColor(this, R.color.safe_green))
                binding.piGForceGauge.setIndicatorColor(ContextCompat.getColor(this, R.color.safe_green))
                binding.tvGForceStatus.text = "Low acceleration"
                binding.tvGForceStatus.setTextColor(ContextCompat.getColor(this, R.color.safe_green))
            }
        }
    }

    private fun setupListeners() {
        binding.btnSimulateCrash.setOnClickListener { replayImpact(phoneDrop = false) }
        binding.btnSimulateDrop.setOnClickListener { replayImpact(phoneDrop = true) }
    }

    private fun replayImpact(phoneDrop: Boolean) {
        // Isolated trace: the replay cannot inject evidence into background protection.
        val replay = VehicleCrashDetector(prefs.accelerationThresholdGForce)
        for (at in 1_000L..4_000L step 1_000) replay.speed(at, 60f)
        replay.motion(4_280, 0f, 0f, 1f)
        if (phoneDrop) {
            for (at in 4_300L..4_480L step 20) replay.motion(at, 0f, 0f, 0.1f)
        }
        replay.motion(4_500, 2.5f, 0f, 1f)
        replay.motion(4_520, 5f, 0f, 1f)
        replay.motion(4_540, 3f, 0f, 1f)
        replay.speed(5_000, 4f)
        val peak = replay.speed(6_000, 1f)
        if (peak == null) {
            binding.tvReplayResult.text = getString(R.string.sim_no_alert)
        } else {
            binding.tvReplayResult.text = getString(R.string.sim_practice_alert)
            val intent = Intent(this, SosCountdownActivity::class.java).apply {
                putExtra(SosCountdownActivity.EXTRA_G_FORCE, peak)
                putExtra(SosCountdownActivity.EXTRA_IS_SIMULATION, true)
            }
            startActivity(intent)
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onDestroy() {
        super.onDestroy()
        sensorManager.unregisterListener(accidentDetector)
    }
}
