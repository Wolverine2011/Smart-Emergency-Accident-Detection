package com.marwadi.smartaccidentdetection.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "accident_records")
data class AccidentRecord(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val latitude: Double,
    val longitude: Double,
    val address: String,
    val impactGForce: Float,
    val status: String, // "SOS Sent", "Cancelled by User", "Simulation Test"
    val cancelReason: String? = null,
    val contactsAlertedCount: Int = 0
)
