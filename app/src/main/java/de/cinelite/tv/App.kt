package de.cinelite.tv

import android.app.ActivityManager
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
import de.cinelite.core.Quality
import de.cinelite.core.UpdateTarget
import de.cinelite.core.WatchProgress
import de.cinelite.ui.LOW_RAM_KEEP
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
        core = CineCore(filesDir.absolutePath, secure, UpdateTarget(BuildConfig.VERSION_NAME, "CineLite-android-universal.apk", File(cacheDir, "update").path))
        // Key store, the saved home page and the one-time import stay off the main thread.
        core.scope.launch(Dispatchers.IO) {
            secure.warmUp()
            importLegacyDatabase()
            EpisodeWorker.schedule(this@App)
        }
        core.scope.launch(Dispatchers.IO) { core.preload() }
    }

    /** Up to 2.5 GB of memory: small picture cache, no motion that shows nothing. */
    val lowRam: Boolean by lazy {
        val m = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        Quality.isLowRam(ActivityManager.MemoryInfo().also(m::getMemoryInfo).totalMem, m.isLowRamDevice)
    }

    // Pixels live in graphics memory, and at most two pictures are decoded at once so the interface keeps its cores.
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        buildImageLoader(context, core, File(cacheDir, "img").absolutePath, lowRam, if (MainActivity.isTelevision(this)) 50 else 120) {
            allowHardware(true).allowRgb565(true).bitmapFactoryMaxParallelism(2)
        }

    /** Coil answers a system that runs short by itself; a small device also lets go of its pictures once nothing of the app is visible. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (lowRam && level >= TRIM_MEMORY_UI_HIDDEN) SingletonImageLoader.get(this).memoryCache?.trimToSize(LOW_RAM_KEEP)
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
