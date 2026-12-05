package com.marwadi.smartaccidentdetection.data.db

import androidx.room.*
import com.marwadi.smartaccidentdetection.data.model.AccidentRecord
import kotlinx.coroutines.flow.Flow

@Dao
interface AccidentDao {
    @Query("SELECT * FROM accident_records ORDER BY timestamp DESC")
    fun getAllRecords(): Flow<List<AccidentRecord>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecord(record: AccidentRecord): Long

    @Query("DELETE FROM accident_records")
    suspend fun clearHistory()
}
