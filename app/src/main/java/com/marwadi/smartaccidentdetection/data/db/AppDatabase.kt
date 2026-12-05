package com.marwadi.smartaccidentdetection.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.marwadi.smartaccidentdetection.data.model.AccidentRecord
import com.marwadi.smartaccidentdetection.data.model.EmergencyContact

@Database(entities = [EmergencyContact::class, AccidentRecord::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun contactDao(): ContactDao
    abstract fun accidentDao(): AccidentDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "smart_accident_database"
                ).build()
                INSTANCE = instance
                instance
            }
        }
    }
}
