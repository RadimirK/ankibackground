package com.ankibackground

import android.app.Application
import android.content.Context
import com.ankibackground.backup.PortableBackup
import kotlinx.coroutines.launch
import com.ankibackground.audio.AudioAssetStore
import com.ankibackground.audio.AudioPreparer
import com.ankibackground.audio.TtsManager
import com.ankibackground.data.AppDatabase
import com.ankibackground.data.SettingsRepository
import com.ankibackground.importer.ApkgImporter
import com.ankibackground.session.SessionEngine
import com.ankibackground.session.StoredSessionAudio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class App : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}

class AppGraph(context: Context) {
    val appContext: Context = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val db = AppDatabase.get(appContext)
    val settings = SettingsRepository(appContext)
    val store = AudioAssetStore(appContext)
    internal val backup = PortableBackup(appContext, db, store, settings)

    init {
        scope.launch {
            try {
                backup.applyPendingSettings()
            } catch (e: java.io.IOException) {
                android.util.Log.w("AnkiBackground", "Restored preferences are pending", e)
            }
        }
    }

    val tts = TtsManager(appContext) { settings.current() }
    val preparer = AudioPreparer(db, store, tts, settings, scope)
    val importer = ApkgImporter(appContext, db, store, scope)
    val engine = SessionEngine(db, settings, StoredSessionAudio(store, tts), scope)

    fun cardDao() = db.cardDao()
    fun importDao() = db.importDao()
    fun sessionDao() = db.sessionDao()
    fun reviewDao() = db.reviewDao()
}
