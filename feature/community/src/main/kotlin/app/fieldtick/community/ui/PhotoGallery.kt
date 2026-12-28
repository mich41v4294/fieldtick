package app.fieldtick.community.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fieldtick.community.R
import app.fieldtick.community.data.CommunityImageLoader
import app.fieldtick.designsystem.ftHorizontalEdgeFade
import app.fieldtick.designsystem.rememberReduceMotion

/** One photo of a [PhotoGallery]: a thumbnail address and the full-size one (the same when there is only one). */
data class GalleryPhoto(val thumbUrl: String, val largeUrl: String = thumbUrl, val label: String = "")

private sealed interface GalleryImg {
    data object Loading : GalleryImg
    data class Ok(val bmp: ImageBitmap) : GalleryImg
    data object Failed : GalleryImg
}

/**
 * The photo gallery of a place's details (community records, imported map points): a horizontally scrolling strip of
 * rounded thumbnails, loaded only as they scroll into view, with a pulsing placeholder while loading and an error tile
 * that offers [onOpenExternal]. A tap opens a full-screen, swipeable viewer (pinch to zoom) with a counter, [credit]
 * and an "open in browser" action. [caption] (for example the host the photos come from) is shown under the strip.
 */
@Composable
fun PhotoGallery(
    photos: List<GalleryPhoto>,
    title: String,
    modifier: Modifier = Modifier,
    loader: CommunityImageLoader = LocalCommunityImageLoader.current,
    caption: String? = null,
    credit: String? = null,
    onOpenExternal: ((String) -> Unit)? = null,
    height: Dp = 140.dp,
) {
    if (photos.isEmpty()) return
    var open by rememberSaveable { mutableStateOf<Int?>(null) }
    val list = rememberLazyListState()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LazyRow(
            state = list,
            modifier = Modifier.fillMaxWidth().ftHorizontalEdgeFade(list),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 4.dp),
        ) {
            itemsIndexed(photos, key = { i, p -> "$i|${p.thumbUrl}" }) { i, ph ->
                val description = stringResource(R.string.cm_photo_n, i + 1, title)
                GalleryImage(
                    url = ph.thumbUrl,
                    maxPx = 480,
                    contentDescription = description,
                    loader = loader,
                    onOpenExternal = onOpenExternal?.let { { it(ph.largeUrl) } },
                    modifier = Modifier
                        .height(height)
                        .aspectRatio(if (photos.size == 1) 16f / 9f else 1.2f)
                        .clip(MaterialTheme.shapes.extraLarge)
                        .clickable(onClickLabel = stringResource(R.string.cm_photo_open), role = Role.Image) { open = i },
                )
            }
        }
        if (caption != null) {
            Text(
                caption,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    open?.let { start -> PhotoViewer(photos, start, title, loader, credit, onOpenExternal) { open = null } }
}

/** A photo that loads itself through [loader]: placeholder while loading, a tile that can open the photo elsewhere on failure. */
@Composable
fun GalleryImage(
    url: String,
    maxPx: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    loader: CommunityImageLoader = LocalCommunityImageLoader.current,
    contentScale: ContentScale = ContentScale.Crop,
    onOpenExternal: (() -> Unit)? = null,
    dark: Boolean = false,
) {
    val state by produceState<GalleryImg>(GalleryImg.Loading, url, maxPx, loader) {
        value = loader.load(url, maxPx)?.let { GalleryImg.Ok(it.asImageBitmap()) } ?: GalleryImg.Failed
    }
    val container = if (dark) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHighest
    Box(modifier.background(container), contentAlignment = Alignment.Center) {
        when (val s = state) {
            is GalleryImg.Ok -> Image(s.bmp, contentDescription, Modifier.fillMaxSize(), contentScale = contentScale)
            GalleryImg.Loading -> LoadingPulse(Modifier.fillMaxSize().semantics { contentDescription?.let { this.contentDescription = it } }, dark)
            GalleryImg.Failed -> Column(
                Modifier.padding(8.dp).semantics(mergeDescendants = true) {},
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val tint = if (dark) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.outline
                Icon(Icons.Rounded.BrokenImage, null, tint = tint, modifier = Modifier.size(28.dp))
                Text(
                    stringResource(R.string.cm_photo_failed),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (dark) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                )
                if (onOpenExternal != null) {
                    TextButton(onClick = onOpenExternal, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text(stringResource(R.string.cm_photo_open_browser), maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (dark) Color.White else Color.Unspecified)
                    }
                }
            }
        }
    }
}

/** Soft pulsing surface in place of a photo that is still loading (static when the system asks for less motion). */
@Composable
private fun LoadingPulse(modifier: Modifier, dark: Boolean) {
    val base = if (dark) Color.White.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerHighest
    val still = rememberReduceMotion() || LocalInspectionMode.current
    val alpha = if (still) 0.75f else {
        val t = rememberInfiniteTransition(label = "photo-pulse")
        t.animateFloat(0.45f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "photo-pulse-alpha").value
    }
    Box(modifier.graphicsLayer { this.alpha = alpha }.background(base))
}

@Composable
private fun PhotoViewer(
    photos: List<GalleryPhoto>,
    start: Int,
    title: String,
    loader: CommunityImageLoader,
    credit: String?,
    onOpenExternal: ((String) -> Unit)?,
    onClose: () -> Unit,
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = Color.Black, contentColor = Color.White, modifier = Modifier.fillMaxSize()) {
            Box {
                val pager = rememberPagerState(initialPage = start.coerceIn(0, photos.size - 1)) { photos.size }
                HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 0) { i ->
                    ZoomableBox(Modifier.fillMaxSize()) {
                        GalleryImage(
                            photos[i].largeUrl, 1600, stringResource(R.string.cm_photo_n, i + 1, title), Modifier.fillMaxSize(), loader,
                            ContentScale.Fit, onOpenExternal = onOpenExternal?.let { { it(photos[i].largeUrl) } }, dark = true,
                        )
                    }
                }
                Row(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.cm_close), tint = Color.White) }
                    Text(
                        if (photos.size > 1) stringResource(R.string.cm_photo_counter, pager.currentPage + 1, photos.size) else title,
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                    )
                    if (onOpenExternal != null) {
                        IconButton(onClick = { onOpenExternal(photos[pager.currentPage].largeUrl) }) {
                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, stringResource(R.string.cm_photo_open_browser), tint = Color.White)
                        }
                    }
                }
                val label = photos.getOrNull(pager.currentPage)?.label.orEmpty()
                val bottom = listOfNotNull(label.takeIf { it.isNotBlank() }, credit).joinToString(" · ")
                if (bottom.isNotEmpty()) {
                    Text(
                        bottom,
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp),
                    )
                }
            }
        }
    }
}

/** Pinch to zoom (1x to 5x) and pan while zoomed; at 1x horizontal swipes still reach the pager. */
@Composable
private fun ZoomableBox(modifier: Modifier, content: @Composable () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var dx by remember { mutableFloatStateOf(0f) }
    var dy by remember { mutableFloatStateOf(0f) }
    val state = rememberTransformableState { _: androidx.compose.ui.geometry.Offset, zoom: Float, pan: androidx.compose.ui.geometry.Offset, _: Float ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        if (scale == 1f) { dx = 0f; dy = 0f } else { dx += pan.x; dy += pan.y }
    }
    Box(
        modifier
            .transformable(state, canPan = { scale > 1f })
            .graphicsLayer { scaleX = scale; scaleY = scale; translationX = dx; translationY = dy },
    ) { content() }
}
