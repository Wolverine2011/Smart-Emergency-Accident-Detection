package com.marwadi.smartaccidentdetection.sensor

data class SensorReading(
    val ax: Float,
    val ay: Float,
    val az: Float,
    val totalGForce: Float,
    val gx: Float = 0f,
    val gy: Float = 0f,
    val gz: Float = 0f,
    val timestamp: Long = System.currentTimeMillis()
)
