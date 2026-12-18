package de.cinelite.tv

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import de.cinelite.core.NewEpisode
import java.util.concurrent.TimeUnit

/** Looks for new episodes twice a day, only with a network and a battery that is not low. */
class EpisodeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val core = (applicationContext as App).core
        if (core.settings.value.episodeAlerts) core.episodes.check(force = true).forEach { announce(applicationContext, it) }
        LauncherRows.update(applicationContext, core)
        return Result.success()
    }

    companion object {
        private const val CHANNEL = "episodes"

        fun schedule(ctx: Context) {
            val rules = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                "episodes", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<EpisodeWorker>(12, TimeUnit.HOURS).setConstraints(rules).setInitialDelay(3, TimeUnit.HOURS).build()
            )
        }

        private fun announce(ctx: Context, e: NewEpisode) {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val manager = NotificationManagerCompat.from(ctx)
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(CHANNEL, "Neue Folgen", NotificationManager.IMPORTANCE_DEFAULT))
            val open = Intent(Intent.ACTION_VIEW, Uri.parse("cinelite://title/tv/${e.media.id}"), ctx, MainActivity::class.java)
            val id = e.media.id.toInt()
            manager.notify(
                id,
                NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_stat).setContentTitle(e.media.title)
                    .setContentText("Neue Folge verfügbar: S${e.season} E${e.episode}" + if (e.name.isNotBlank()) ", ${e.name}" else "")
                    .setContentIntent(PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                    .setAutoCancel(true).build()
            )
        }
    }
}
