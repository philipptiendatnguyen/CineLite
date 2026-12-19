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
import de.cinelite.tv.player.WarmWeb
import de.cinelite.ui.buildImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class App : Application(), SingletonImageLoader.Factory {
    lateinit var core: CineCore
        private set

    override fun onCreate() {
        super.onCreate()
        val secure = AndroidSecureStore(this)
        core = CineCore(filesDir.absolutePath, secure)
        // Key store, the saved home page and the one-time import stay off the main thread.
        core.scope.launch(Dispatchers.IO) {
            secure.warmUp()
            core.verifyKey()
            importLegacyDatabase()
            EpisodeWorker.schedule(this@App)
        }
        core.scope.launch(Dispatchers.IO) { core.preload() }
        core.warmPlayer = { url -> WarmWeb.prepare(this, url) }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW && level != TRIM_MEMORY_UI_HIDDEN) WarmWeb.drop()
    }

    // Caps for devices with 1-2 GB: pixels live in graphics memory, 15 % memory cache, 50 MB on disk, and at
    // most two pictures are decoded at once so the interface keeps its cores.
    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val tv = MainActivity.isTelevision(this)
        return buildImageLoader(context, core, File(cacheDir, "img").absolutePath, if (tv) 0.15 else 0.2, if (tv) 50 else 120) {
            allowHardware(true).allowRgb565(true).bitmapFactoryMaxParallelism(2)
        }
    }

    /** One-time import of the database from before 1.0 (cinelite.db). */
    private fun importLegacyDatabase() {
        if (core.settings.value.legacyImported) return
        val file = getDatabasePath("cinelite.db")
        if (file.exists()) runCatching {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val watch = ArrayList<Pair<Media, Long>>()
                db.rawQuery("SELECT type, tmdbId, title, posterPath, backdropPath, year, rating, addedAt FROM watchlist", null).use { c ->
                    while (c.moveToNext()) watch += Media(
                        id = c.getLong(1), type = c.getString(0), title = c.getString(2), posterPath = c.getString(3),
                        backdropPath = c.getString(4), year = c.getString(5) ?: "", rating = c.getDouble(6)
                    ) to c.getLong(7)
                }
                val progress = ArrayList<WatchProgress>()
                db.rawQuery("SELECT mediaKey, type, tmdbId, title, posterPath, backdropPath, season, episode, positionSeconds, durationSeconds, updatedAt FROM progress", null).use { c ->
                    while (c.moveToNext()) progress += WatchProgress(
                        mediaKey = c.getString(0), type = c.getString(1), tmdbId = c.getLong(2), title = c.getString(3),
                        posterPath = c.getString(4), backdropPath = c.getString(5),
                        season = if (c.isNull(6)) null else c.getInt(6), episode = if (c.isNull(7)) null else c.getInt(7),
                        positionSeconds = c.getLong(8), durationSeconds = c.getLong(9), updatedAt = c.getLong(10)
                    )
                }
                core.library.importLegacy(watch, progress)
            }
            deleteDatabase("cinelite.db")
        }
        core.settings.update { it.copy(legacyImported = true) }
    }
}
