package com.example.data.journal

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [AutoPaperTradeEntity::class],
    version = 1,
    exportSchema = false
)
abstract class NexusLocalDatabase : RoomDatabase() {
    abstract fun autoPaperTradeDao(): AutoPaperTradeDao

    companion object {
        private const val DB_NAME = "nexus_auto_paper_journal.db"

        @Volatile
        private var instance: NexusLocalDatabase? = null

        fun getInstance(context: Context): NexusLocalDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    NexusLocalDatabase::class.java,
                    DB_NAME
                )
                    .fallbackToDestructiveMigration(dropAllTables = false)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
