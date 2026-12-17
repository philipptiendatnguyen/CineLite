package de.cinelite.ui

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.crossfade
import de.cinelite.core.CineCore
import okio.Path.Companion.toPath

/** Platform image cache directory (null = memory only). */
expect fun imageCacheDir(): String?

/**
 * Bounded image pipeline for every platform: 15 % memory cache, 50 MB disk cache, sized requests
 * (callers pass target pixel sizes), shared Ktor client so no second HTTP stack is created.
 */
fun buildImageLoader(
    ctx: PlatformContext,
    core: CineCore,
    cacheDir: String? = imageCacheDir(),
    tweak: ImageLoader.Builder.() -> ImageLoader.Builder = { this }
): ImageLoader = ImageLoader.Builder(ctx)
    .components { add(KtorNetworkFetcherFactory(core.http)) }
    .memoryCache { MemoryCache.Builder().maxSizePercent(ctx, 0.15).build() }
    .diskCache { cacheDir?.let { DiskCache.Builder().directory(it.toPath()).maxSizeBytes(50L * 1024 * 1024).build() } }
    .crossfade(150)
    .tweak()
    .build()
