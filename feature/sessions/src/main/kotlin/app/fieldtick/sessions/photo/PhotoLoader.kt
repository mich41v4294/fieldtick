package app.fieldtick.sessions.photo

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.fieldtick.sessions.model.PhotoRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/**
 * Loads (downscaled) photos for the screens. Synchronous [peek] lets tests and caches serve
 * images in the first frame; [load] decodes off the main thread.
 */
@Stable
interface PhotoLoader {
    /** An already-available bitmap (memory cache, test fixture), or null. Must be cheap. */
    fun peek(ref: PhotoRef, maxSidePx: Int): Bitmap?

    /** Decodes [ref] so its longer side is about [maxSidePx]; null when unreadable. Called on IO. */
    suspend fun load(ref: PhotoRef, maxSidePx: Int): Bitmap?
}

/**
 * Production loader: `ImageDecoder` with a target size (applies EXIF rotation, so Pixel camera
 * JPEGs are upright) and a small LRU memory cache. Supports absolute file paths and
 * `content://`/`file://` URIs.
 */
class DecodingPhotoLoader(
    private val resolver: ContentResolver,
    cacheBytes: Int = 24 * 1024 * 1024,
) : PhotoLoader {
    private val cache = object : LruCache<String, Bitmap>(cacheBytes) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    private fun key(ref: PhotoRef, maxSidePx: Int) = "${ref.path}@${bucket(maxSidePx)}"

    override fun peek(ref: PhotoRef, maxSidePx: Int): Bitmap? = cache.get(key(ref, maxSidePx))

    override suspend fun load(ref: PhotoRef, maxSidePx: Int): Bitmap? {
        peek(ref, maxSidePx)?.let { return it }
        val bmp = withContext(Dispatchers.IO) { PhotoDecoder.decode(resolver, ref, bucket(maxSidePx)) } ?: return null
        cache.put(key(ref, maxSidePx), bmp)
        return bmp
    }

    /** Rounds requested sizes up to a few buckets so the cache is reused across layouts. */
    private fun bucket(px: Int): Int = when {
        px <= 256 -> 256
        px <= 512 -> 512
        px <= 1080 -> 1080
        else -> 1600
    }
}

/** Downscaled, EXIF-rotated decoding for thumbnails and share cards. */
object PhotoDecoder {
    /** Decodes [ref] with its longer side at most [maxSidePx] (software bitmap, safe for Canvas). */
    fun decode(resolver: ContentResolver?, ref: PhotoRef, maxSidePx: Int): Bitmap? = runCatching {
        val p = ref.path
        val source = when {
            p.startsWith("content:") || p.startsWith("android.resource:") ->
                ImageDecoder.createSource(requireNotNull(resolver), Uri.parse(p))
            p.startsWith("file:") -> ImageDecoder.createSource(File(requireNotNull(Uri.parse(p).path)))
            else -> ImageDecoder.createSource(File(p))
        }
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val longer = max(w, h)
            if (longer > maxSidePx && longer > 0) {
                val s = maxSidePx.toDouble() / longer
                decoder.setTargetSize(max(1, (w * s).toInt()), max(1, (h * s).toInt()))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
        }
    }.getOrNull()
}

/** Loader used by the screens; the app provides a [DecodingPhotoLoader]. Default shows placeholders. */
val LocalPhotoLoader = staticCompositionLocalOf<PhotoLoader> { NoPhotoLoader }

private object NoPhotoLoader : PhotoLoader {
    override fun peek(ref: PhotoRef, maxSidePx: Int): Bitmap? = null
    override suspend fun load(ref: PhotoRef, maxSidePx: Int): Bitmap? = null
}

/** Observes a photo as an [ImageBitmap] (null while loading or when missing). */
@Composable
fun rememberPhoto(ref: PhotoRef?, maxSidePx: Int): ImageBitmap? {
    val loader = LocalPhotoLoader.current
    val state = remember(ref, maxSidePx, loader) {
        mutableStateOf(ref?.let { loader.peek(it, maxSidePx) }?.asImageBitmap())
    }
    LaunchedEffect(state) {
        if (ref != null && state.value == null) state.value = loader.load(ref, maxSidePx)?.asImageBitmap()
    }
    return state.value
}

/** A photo filling its bounds (cropped), with a neutral placeholder while loading/missing. */
@Composable
fun PhotoImage(
    ref: PhotoRef?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    maxSidePx: Int = 512,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val img = rememberPhoto(ref, maxSidePx)
    if (img != null) {
        Image(img, contentDescription, modifier, contentScale = contentScale)
    } else {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Landscape, contentDescription, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
