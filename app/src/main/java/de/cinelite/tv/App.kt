package de.cinelite.tv

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.bitmapFactoryMaxParallelism
import coil3.request.allowHardware
import coil3.request.allowRgb565
import de.cinelite.core.AndroidSecureStore
import de.cinelite.core.CineCore
import de.cinelite.core.Media
import de.cinelite.core.WatchProgress
import de.cinelite.tv.ui.Palette
import de.cinelite.ui.accentColor
import de.cinelite.ui.buildImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

class App : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
    override fun onCreate() {
        super.onCreate()
        val secure = AndroidSecureStore(this)
        container = AppContainer(this, secure)
        // Keystore/Tink, legacy import and the first sync check stay off the main thread.
        container.core.scope.launch(Dispatchers.IO) {
            secure.warmUp()
            container.importLegacyDatabase()
        }
        container.core.scope.launch(Dispatchers.Main) {
            container.core.accentFlow.collect { Palette.accentState.value = accentColor(it) }
        }
    }

    // Caps for 1–2 GB devices: hardware bitmaps (pixels in GPU memory, not the Java heap),
    // 15 % memory cache, 50 MB disk, max 2 parallel decodes so the UI thread keeps its cores.
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        buildImageLoader(context, container.core, File(cacheDir, "img").absolutePath) {
            allowHardware(true).allowRgb565(true).bitmapFactoryMaxParallelism(2)
        }
}

/** Android TV-side facade over the shared [CineCore] (same API surface the TV screens were built on). */
class AppContainer(private val app: App, secure: AndroidSecureStore) {
    val core = CineCore(app.filesDir.absolutePath, secure)
    val repo get() = core.repo
    val aniList get() = core.aniList
    val library get() = core.library

    val keys = TmdbKeys(core)
    val prefs = PlaybackPrefs(core)

    suspend fun validateKey(raw: String): Boolean = core.validateKey(raw)
    fun onKeyChanged() { core.scope.launch { core.repo.clearCache() } }

    /** One-time import of the pre-sync Room database (cinelite.db) into the synced library (background thread). */
    fun importLegacyDatabase() {
        if (core.settings.value.legacyImported) return
        val file = app.getDatabasePath("cinelite.db")
        if (file.exists()) runCatching {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val watch = ArrayList<Pair<Media, Long>>()
                db.rawQuery("SELECT type, tmdbId, title, posterPath, backdropPath, year, rating, addedAt FROM watchlist", null).use { c ->
                    while (c.moveToNext()) {
                        watch += Media(
                            id = c.getLong(1), type = c.getString(0), title = c.getString(2),
                            posterPath = c.getString(3), backdropPath = c.getString(4),
                            year = c.getString(5) ?: "", rating = c.getDouble(6)
                        ) to c.getLong(7)
                    }
                }
                val progress = ArrayList<WatchProgress>()
                db.rawQuery(
                    "SELECT mediaKey, type, tmdbId, title, posterPath, backdropPath, season, episode, positionSeconds, durationSeconds, updatedAt FROM progress",
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        progress += WatchProgress(
                            mediaKey = c.getString(0), type = c.getString(1), tmdbId = c.getLong(2), title = c.getString(3),
                            posterPath = c.getString(4), backdropPath = c.getString(5),
                            season = if (c.isNull(6)) null else c.getInt(6), episode = if (c.isNull(7)) null else c.getInt(7),
                            positionSeconds = c.getLong(8), durationSeconds = c.getLong(9), updatedAt = c.getLong(10)
                        )
                    }
                }
                core.library.importLegacy(watch, progress)
            }
            app.deleteDatabase("cinelite.db")
        }
        core.settings.update { it.copy(legacyImported = true) }
    }
}

class TmdbKeys(private val core: CineCore) {
    fun get(): String? = core.tmdbKey()
    fun set(key: String) { core.scope.launch { core.setTmdbKey(key) } }
}

class PlaybackPrefs(private val core: CineCore) {
    val autoplayNext: Flow<Boolean> = core.settings.config.map { it.autoplayNext }.distinctUntilChanged()
    fun setAutoplayNext(v: Boolean) = core.settings.update { it.copy(autoplayNext = v) }
}