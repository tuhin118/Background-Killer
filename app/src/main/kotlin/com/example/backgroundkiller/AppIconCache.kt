package com.example.backgroundkiller

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object AppIconCache {

    private const val ICON_SIZE_PX = 96
    // 3 MB minimum bound tuned for 2GB RAM devices (~85 downscaled icons at ~36KB each)
    private const val MIN_CACHE_KB = 3 * 1024
    private const val MAX_CACHE_KB = 10 * 1024

    private data class CachedIconEntry(
        val bitmap: Bitmap,
        val imageBitmap: ImageBitmap,
        val sizeKb: Int
    ) {
        fun isValid(): Boolean {
            return !bitmap.isRecycled && bitmap.width > 0 && bitmap.height > 0
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initialized = AtomicBoolean(false)
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ImageBitmap>>()

    private val maxCacheKb: Int by lazy {
        val maxAppMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        (maxAppMemKb / 20).coerceIn(MIN_CACHE_KB, MAX_CACHE_KB)
    }

    private val lruCache: LruCache<String, CachedIconEntry> by lazy {
        object : LruCache<String, CachedIconEntry>(maxCacheKb) {
            override fun sizeOf(key: String, value: CachedIconEntry): Int {
                return value.sizeKb.coerceAtLeast(1)
            }
            // Do not manually recycle bitmaps so active Compose frames never hit recycled bitmap crashes
        }
    }

    @Volatile
    private var fallbackBitmapObj: Bitmap? = null

    @Volatile
    private var fallbackImageBitmapObj: ImageBitmap? = null

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        try {
            appCtx.registerComponentCallbacks(object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    when {
                        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                            lruCache.evictAll()
                        }
                        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE ||
                            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                            lruCache.trimToSize(maxCacheKb / 2)
                        }
                    }
                }

                override fun onConfigurationChanged(newConfig: Configuration) {}

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() {
                    lruCache.evictAll()
                }
            })
        } catch (_: Throwable) {
        }
    }

    fun getCachedOrNull(packageName: String): ImageBitmap? {
        val entry = lruCache.get(packageName) ?: return null
        return if (entry.isValid()) {
            entry.imageBitmap
        } else {
            lruCache.remove(packageName)
            null
        }
    }

    fun getFallbackIcon(): ImageBitmap {
        val existingImg = fallbackImageBitmapObj
        val existingBmp = fallbackBitmapObj
        if (existingImg != null && existingBmp != null && !existingBmp.isRecycled) {
            return existingImg
        }
        synchronized(this) {
            val recheckImg = fallbackImageBitmapObj
            val recheckBmp = fallbackBitmapObj
            if (recheckImg != null && recheckBmp != null && !recheckBmp.isRecycled) {
                return recheckImg
            }
            val size = 64
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.argb(255, 60, 72, 88)
                style = Paint.Style.FILL
            }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.argb(255, 130, 145, 165)
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            val rect = RectF(6f, 6f, (size - 6).toFloat(), (size - 6).toFloat())
            canvas.drawRoundRect(rect, 14f, 14f, bgPaint)
            canvas.drawRoundRect(rect, 14f, 14f, borderPaint)

            val img = bmp.asImageBitmap()
            fallbackBitmapObj = bmp
            fallbackImageBitmapObj = img
            return img
        }
    }

    suspend fun getOrLoadIcon(context: Context, packageName: String): ImageBitmap {
        init(context)
        getCachedOrNull(packageName)?.let { return it }

        val newDeferred = CompletableDeferred<ImageBitmap>()
        val existingDeferred = inFlight.putIfAbsent(packageName, newDeferred)
        if (existingDeferred != null) {
            return existingDeferred.await()
        }

        scope.launch {
            try {
                val loaded = loadAndStoreInternal(context.applicationContext, packageName)
                newDeferred.complete(loaded)
            } catch (_: Throwable) {
                newDeferred.complete(getFallbackIcon())
            } finally {
                inFlight.remove(packageName, newDeferred)
            }
        }

        return newDeferred.await()
    }

    private fun loadAndStoreInternal(appContext: Context, packageName: String): ImageBitmap {
        getCachedOrNull(packageName)?.let { return it }
        return try {
            val drawable = appContext.packageManager.getApplicationIcon(packageName)
            val rawBitmap = drawable.toBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
            if (rawBitmap.isRecycled || rawBitmap.width <= 0 || rawBitmap.height <= 0) {
                return getFallbackIcon()
            }
            val sizeKb = (rawBitmap.allocationByteCount / 1024).coerceAtLeast(1)
            val imgBitmap = rawBitmap.asImageBitmap()
            lruCache.put(packageName, CachedIconEntry(rawBitmap, imgBitmap, sizeKb))
            imgBitmap
        } catch (_: Throwable) {
            getFallbackIcon()
        }
    }
}

@Composable
fun rememberCachedAppIcon(packageName: String): ImageBitmap {
    val context = LocalContext.current
    val initialCached = remember(packageName) { AppIconCache.getCachedOrNull(packageName) }
    var icon by remember(packageName) {
        mutableStateOf(initialCached ?: AppIconCache.getFallbackIcon())
    }

    LaunchedEffect(packageName, initialCached != null) {
        if (initialCached == null) {
            val loaded = AppIconCache.getOrLoadIcon(context, packageName)
            if (icon !== loaded) {
                icon = loaded
            }
        }
    }

    return icon
}
