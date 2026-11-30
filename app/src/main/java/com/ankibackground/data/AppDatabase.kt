package com.ankibackground.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        CardEntity::class,
        DeckEntity::class,
        ReviewEntity::class,
        SessionStateEntity::class,
        ImportStateEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun cardDao(): CardDao
    abstract fun reviewDao(): ReviewDao
    abstract fun sessionDao(): SessionDao
    abstract fun importDao(): ImportDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "anki_background.db"
                ).build().also { instance = it }
            }
    }
}
