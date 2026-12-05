package com.marwadi.smartaccidentdetection.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "emergency_contacts")
data class EmergencyContact(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val phoneNumber: String,
    val relation: String,
    val priority: Int = 1,
    val isAlertEnabled: Boolean = true
)
