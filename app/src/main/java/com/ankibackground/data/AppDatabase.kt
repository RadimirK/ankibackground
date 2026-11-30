package com.ankibackground.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cards ADD COLUMN explanationAudioPath TEXT")
        db.execSQL("ALTER TABLE cards ADD COLUMN sourceLanguage TEXT NOT NULL DEFAULT 'de'")
        db.execSQL("ALTER TABLE decks ADD COLUMN selectedAt INTEGER NOT NULL DEFAULT 0")
    }
}

internal val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE decks ADD COLUMN dailyNewLimit INTEGER")
        db.execSQL(
            "ALTER TABLE decks ADD COLUMN desiredRetentionPercent INTEGER NOT NULL " +
                "DEFAULT $DEFAULT_DESIRED_RETENTION_PERCENT"
        )
        db.execSQL("ALTER TABLE decks ADD COLUMN fsrsWeights TEXT")
        db.execSQL("ALTER TABLE decks ADD COLUMN playbackOrder TEXT")
    }
}

@Database(
    entities = [
        CardEntity::class,
        DeckEntity::class,
        ReviewEntity::class,
        SessionStateEntity::class,
        ImportStateEntity::class
    ],
    version = 3,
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
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
            }
    }
}
