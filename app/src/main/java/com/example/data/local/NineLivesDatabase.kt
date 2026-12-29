package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [LocalSyncStateEntity::class, LocalUploadEntity::class],
    version = 1,
    exportSchema = false
)
abstract class NineLivesDatabase : RoomDatabase() {
    abstract fun dao(): NineLivesDao

    companion object {
        @Volatile
        private var instance: NineLivesDatabase? = null

        fun getInstance(context: Context): NineLivesDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    NineLivesDatabase::class.java,
                    "nine_lives_local.db"
                ).build().also { instance = it }
            }
        }
    }
}
