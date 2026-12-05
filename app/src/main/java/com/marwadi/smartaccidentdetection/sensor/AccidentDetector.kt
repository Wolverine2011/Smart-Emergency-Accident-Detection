package com.marwadi.smartaccidentdetection.sensor

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

class AccidentDetector(
    thresholdGForce: Float = 3.2f,
    private val onAccidentDetected: (impactGForce: Float) -> Unit,
    private val onLiveReadingUpdate: ((reading: SensorReading) -> Unit)? = null
) : SensorEventListener {

    private val detector = VehicleCrashDetector(thresholdGForce)

    private var lastGx = 0f
    private var lastGy = 0f
    private var lastGz = 0f

    fun updateThreshold(newThreshold: Float) {
        detector.peakThresholdG = newThreshold
    }

    fun onReliableSpeed(timeMillis: Long, kmh: Float) {
        detector.speed(timeMillis, kmh)?.let(onAccidentDetected)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return

        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                val ax = event.values[0]
                val ay = event.values[1]
                val az = event.values[2]

                val gravity = SensorManager.GRAVITY_EARTH
                onLiveReadingUpdate?.invoke(SensorReading(
                    ax = ax,
                    ay = ay,
                    az = az,
                    totalGForce = sqrt(ax * ax + ay * ay + az * az) / gravity,
                    gx = lastGx,
                    gy = lastGy,
                    gz = lastGz
                ))
                detector.motion(event.timestamp / 1_000_000, ax / gravity, ay / gravity, az / gravity)
                    ?.let(onAccidentDetected)
            }

            Sensor.TYPE_GYROSCOPE -> {
                lastGx = event.values[0]
                lastGy = event.values[1]
                lastGz = event.values[2]
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }
}
