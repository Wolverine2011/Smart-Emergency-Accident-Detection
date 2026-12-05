package com.marwadi.smartaccidentdetection.data.db

import androidx.room.*
import com.marwadi.smartaccidentdetection.data.model.EmergencyContact
import kotlinx.coroutines.flow.Flow

@Dao
interface ContactDao {
    @Query("SELECT * FROM emergency_contacts ORDER BY priority ASC, name ASC, id ASC")
    fun getAllContacts(): Flow<List<EmergencyContact>>

    @Query("SELECT * FROM emergency_contacts WHERE isAlertEnabled = 1 ORDER BY priority ASC, name ASC, id ASC")
    suspend fun getActiveContacts(): List<EmergencyContact>

    @Query("SELECT COUNT(*) FROM emergency_contacts")
    fun getContactCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertContact(contact: EmergencyContact): Long

    @Update
    suspend fun updateContact(contact: EmergencyContact)

    @Delete
    suspend fun deleteContact(contact: EmergencyContact)
}
