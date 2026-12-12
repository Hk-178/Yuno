package com.yuno

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import coil.Coil
import java.io.File

/**
 * The bytes the app keeps on the phone so it does not fetch them again: the Shorts bank
 * (seen shorts play from the disk) and the picture cache from Coil.
 *
 * Settings › Cache sets how big these may grow, shows what they hold now, and empties them.
 * The limit is applied to the Shorts bank at once, so the folder never grows past it.
 */
object MediaCache {
    /** Sizes offered, in MB. 0 is no limit. */
    val choices = listOf(100, 200, 500, 1024, 2048, 0)
    private const val KEY = "limit_mb"
    private var prefs: android.content.SharedPreferences? = null
    private var app: Context? = null

    /** The most the cache may hold, in MB; 0 is no limit. */
    var limitMb by mutableIntStateOf(500)
        private set
    /** Bytes held now; null until they are counted. */
    var used by mutableStateOf<Long?>(null)
        private set

    val unlimited: Boolean get() = limitMb <= 0

    fun init(context: Context) {
        app = context.applicationContext
        prefs = context.getSharedPreferences("cache", Context.MODE_PRIVATE)
        limitMb = prefs?.getInt(KEY, 500)?.takeIf { it in choices } ?: 500
    }

    fun setLimit(mb: Int) {
        if (mb !in choices) return
        limitMb = mb
        prefs?.edit()?.putInt(KEY, mb)?.apply()
        ShortsBank.applyCacheLimit()
    }

    /** What the Shorts bank throws bytes away with, so it stays inside [limitMb]. */
    fun evictor(): CacheEvictor =
        if (limitMb <= 0) NoOpCacheEvictor()
        else LeastRecentlyUsedCacheEvictor(limitMb * 1024L * 1024)

    /** Counts the cache and keeps [used] up to date. Blocking: call from IO. */
    fun measure(): Long {
        val left = ShortsBank.cacheBytes()
        val pictures = runCatching { app?.let { Coil.imageLoader(it).diskCache?.size } }.getOrNull() ?: 0L
        val bytes = left + pictures
        used = bytes
        return bytes
    }

    /** Empties the cache and counts what is left. Blocking: call from IO. */
    fun clear(): Long {
        ShortsBank.clear()
        runCatching { app?.let { Coil.imageLoader(it).diskCache?.clear() } }
        runCatching { app?.let { Coil.imageLoader(it).memoryCache?.clear() } }
        return measure()
    }

    /** Bytes in [dir], every file under it. */
    internal fun sizeOf(dir: File): Long {
        if (!dir.exists()) return 0
        if (dir.isFile) return dir.length()
        return dir.listFiles().orEmpty().sumOf { sizeOf(it) }
    }
}
