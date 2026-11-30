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

internal val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE cards ADD COLUMN suspended INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE cards ADD COLUMN audioPreparationError TEXT DEFAULT NULL")
        db.execSQL("ALTER TABLE decks ADD COLUMN learningSteps TEXT")
        db.execSQL("ALTER TABLE decks ADD COLUMN relearningSteps TEXT")
        db.execSQL("ALTER TABLE decks ADD COLUMN learnAheadMinutes INTEGER NOT NULL DEFAULT 20")
        db.execSQL("ALTER TABLE decks ADD COLUMN newCardOrder TEXT NOT NULL DEFAULT 'REVIEWS_FIRST'")
        db.execSQL("ALTER TABLE reviews ADD COLUMN scheduleBeforeJson TEXT")
        db.execSQL("ALTER TABLE session_state ADD COLUMN undoPresentationId TEXT")
        db.execSQL("ALTER TABLE session_state ADD COLUMN hardCount INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE session_state ADD COLUMN easyCount INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE TABLE pending_restore_settings (id INTEGER NOT NULL PRIMARY KEY, settingsJson TEXT NOT NULL)")
        db.execSQL("CREATE TABLE preparation_runs (deckId INTEGER NOT NULL PRIMARY KEY, status TEXT NOT NULL, retryFailedOnly INTEGER NOT NULL, protectedPathsJson TEXT NOT NULL, message TEXT)")
    }
}

@Database(
    entities = [
        CardEntity::class,
        DeckEntity::class,
        ReviewEntity::class,
        SessionStateEntity::class,
        ImportStateEntity::class,
        PendingRestoreSettings::class, PreparationRunEntity::class
    ],
    version = 4,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun preparationRunDao(): PreparationRunDao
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
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4).build().also { instance = it }
            }
    }
}
