package de.cinelite.tv

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.tvprovider.media.tv.PreviewChannel
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import de.cinelite.core.CineCore
import de.cinelite.core.HubId
import de.cinelite.core.Media
import de.cinelite.core.toMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Rows on the Android TV home screen: started titles under "Weiterschauen" and one channel with the
 * watchlist and current trends. Many projector launchers do not show them; then this does nothing.
 */
object LauncherRows {
    private var published = 0

    fun update(ctx: Context, core: CineCore) {
        if (Build.VERSION.SDK_INT < 26 || !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return
        val app = ctx.applicationContext
        core.scope.launch(Dispatchers.IO) { runCatching { publish(app, core) }.onFailure { Log.i("CineLite", "launcher rows unavailable: ${it.javaClass.simpleName}") } }
    }

    private fun link(host: String, m: Media) = Intent(Intent.ACTION_VIEW, Uri.parse("cinelite://$host/${m.type}/${m.id}")).setClassName(BuildConfig.APPLICATION_ID, MainActivity::class.java.name)

    @SuppressLint("RestrictedApi") // Builder base classes of the official library carry the annotation by mistake.
    private fun publish(ctx: Context, core: CineCore) {
        // A profile with a PIN does not show its titles on the launcher.
        val private = core.library.activeProfileNow().locked
        val progress = if (private) emptyList() else core.library.progressNow().filter { it.backdropPath != null }.take(6)
        val picks = ((if (private) emptyList() else core.library.watchlistNow()) + core.hub(HubId.HOME).state.value.hero).filter { it.backdropPath != null }.distinctBy { it.key }.take(12)
        val state = (progress.map { "${it.mediaKey}${it.season}${it.episode}${it.positionSeconds / 60}" } + picks.map { it.key }).hashCode()
        if (state == published) return
        val helper = PreviewChannelHelper(ctx)
        val resolver = ctx.contentResolver

        resolver.delete(TvContractCompat.WatchNextPrograms.CONTENT_URI, null, null)
        progress.forEach { p ->
            val m = p.toMedia()
            val b = WatchNextProgram.Builder()
                .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                .setLastEngagementTimeUtcMillis(p.updatedAt)
                .setType(if (m.type == "tv") TvContractCompat.PreviewPrograms.TYPE_TV_EPISODE else TvContractCompat.PreviewPrograms.TYPE_MOVIE)
                .setTitle(m.title).setPosterArtUri(Uri.parse(m.backdropUrl)).setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
                .setLastPlaybackPositionMillis((p.positionSeconds * 1000).toInt()).setDurationMillis((p.durationSeconds * 1000).toInt())
                .setIntent(link("play", m)).setInternalProviderId(p.mediaKey)
            if (m.type == "tv") b.setSeasonNumber(p.season ?: 1).setEpisodeNumber(p.episode ?: 1)
            helper.publishWatchNextProgram(b.build())
        }

        val channel = helper.allChannels.firstOrNull()?.id ?: helper.publishDefaultChannel(
            PreviewChannel.Builder().setDisplayName("CineLite").setDescription("Watchlist und aktuelle Trends")
                .setAppLinkIntent(Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
                .setLogo(ContextCompat.getDrawable(ctx, R.drawable.ic_launcher)!!.toBitmap(160, 160)).build()
        )
        resolver.delete(TvContractCompat.buildPreviewProgramsUriForChannel(channel), null, null)
        picks.forEachIndexed { i, m ->
            helper.publishPreviewProgram(
                PreviewProgram.Builder().setChannelId(channel).setWeight(picks.size - i)
                    .setType(if (m.type == "tv") TvContractCompat.PreviewPrograms.TYPE_TV_SERIES else TvContractCompat.PreviewPrograms.TYPE_MOVIE)
                    .setTitle(m.title).setDescription(m.overview.take(200)).setPosterArtUri(Uri.parse(m.backdropUrl))
                    .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
                    .setIntent(link("title", m)).setInternalProviderId(m.key).build()
            )
        }
        published = state
    }
}
