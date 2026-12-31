package com.mangalume.reader.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mangalume.reader.data.RatingAggregateDto
import com.mangalume.reader.data.TagInfo
import com.mangalume.reader.data.displayTags
import com.mangalume.reader.data.isAdultContent
import com.mangalume.reader.data.ratingText
import com.mangalume.reader.data.sourceLabel
import com.mangalume.reader.data.thumbCoverUrl
import com.mangalume.reader.ratings.averageContentDescription
import com.mangalume.reader.ratings.compactAverageText
import com.mangalume.reader.ratings.hasAverageAcrossSources
import com.mangalume.reader.sources.TitleDto
import com.mangalume.reader.ui.theme.Ml
import com.mangalume.reader.ui.visibleTitleTags

/** Shared Coil ImageLoader (configured in AppContainer with the parser bridge's OkHttp client). */
val LocalAppImageLoader = staticCompositionLocalOf<ImageLoader> {
    error("LocalAppImageLoader was not provided")
}

/**
 * Incognito cover blur switch, provided by AppRoot (`incognito && blurCovers`). When true every
 * [CoverImage] blurs its artwork so covers stay unrecognisable in incognito mode; the rest of the UI
 * (titles, buttons, pages) is never blurred.
 */
val LocalCoverBlur = compositionLocalOf { false }

// ---------------------------------------------------------------------------
// Covers, avatars, badges
// ---------------------------------------------------------------------------

@Composable
fun CoverImage(
    url: String?,
    title: String,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    contentScale: ContentScale = ContentScale.Crop,
) {
    val loader = LocalAppImageLoader.current
    val context = LocalPlatformContext.current
    val colors = remember(title) { Ml.gradientFor(title.ifBlank { "?" }) }
    var failed by remember(url) { mutableStateOf(false) }
    val cleanUrl = url?.takeIf { it.isNotBlank() }
    val blurCover = LocalCoverBlur.current

    Box(
        modifier = modifier
            .clip(shape)
            .background(Brush.linearGradient(colors))
            .then(
                if (blurCover) {
                    Modifier.blur(14.dp, BlurredEdgeTreatment.Unbounded)
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                        radius = 520f,
                    )
                )
        )
        if (cleanUrl == null || failed) {
            Text(
                text = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "M",
                style = MaterialTheme.typography.displayMedium,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White.copy(alpha = 0.82f),
            )
        }
        if (cleanUrl != null && !failed) {
            val request = remember(cleanUrl) {
                ImageRequest.Builder(context)
                    .data(cleanUrl)
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = title,
                imageLoader = loader,
                contentScale = contentScale,
                modifier = Modifier.matchParentSize(),
                onError = { failed = true },
            )
        }
    }
}

@Composable
fun MonogramAvatar(
    text: String,
    seed: String,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    fontSize: TextUnit = 18.sp,
) {
    val colors = remember(seed) { Ml.gradientFor(seed) }
    Box(
        modifier = modifier.clip(shape).background(Brush.linearGradient(colors)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text.trim().take(1).uppercase().ifEmpty { "?" },
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = fontSize,
        )
    }
}

@Composable
fun RatingBadge(
    rating: Float,
    modifier: Modifier = Modifier,
    large: Boolean = false,
) {
    val text = ratingText(rating) ?: return
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xFF0B0A12).copy(alpha = 0.78f))
            .padding(
                horizontal = if (large) 12.dp else 8.dp,
                vertical = if (large) 6.dp else 4.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Star,
            contentDescription = null,
            tint = Ml.Amber,
            modifier = Modifier.size(if (large) 18.dp else 13.dp),
        )
        Text(
            text = text,
            color = Ml.AmberSoft,
            style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
fun Pill(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    borderColor: Color? = null,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    textStyle: TextStyle = MaterialTheme.typography.labelMedium,
    maxLines: Int = 1,
    isSelected: Boolean? = null,
) {
    var m = modifier.clip(CircleShape).background(containerColor)
    if (borderColor != null) m = m.border(1.dp, borderColor, CircleShape)
    if (onClick != null) m = m.clickable(onClick = onClick, role = Role.Button)
    if (isSelected != null) {
        m = m.semantics { selected = isSelected }
    }
    Row(
        modifier = m.padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = contentColor, modifier = Modifier.size(14.dp))
        }
        Text(
            text = text,
            color = contentColor,
            style = textStyle,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
        if (trailingIcon != null) {
            Icon(trailingIcon, contentDescription = null, tint = contentColor.copy(alpha = 0.85f), modifier = Modifier.size(14.dp))
        }
    }
}

/**
 * Badge with the cross-source average rating: `★ 9.1 ср.` on cards or
 * `★ 9.1 · среднее по 5` when [showCount]. Renders nothing unless [aggregate] has an average
 * backed by at least two rated sources. When it renders, it replaces the single-source
 * [RatingBadge] (the average already includes this source) so only one rating is shown at a time.
 */
@Composable
fun AverageRatingBadge(
    aggregate: RatingAggregateDto?,
    modifier: Modifier = Modifier,
    large: Boolean = false,
    showCount: Boolean = false,
) {
    val text = aggregate?.compactAverageText(showCount = showCount) ?: return
    val description = aggregate.averageContentDescription() ?: text
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xFF0B0A12).copy(alpha = 0.78f))
            .padding(
                horizontal = if (large) 12.dp else 8.dp,
                vertical = if (large) 6.dp else 4.dp,
            )
            .semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Star,
            contentDescription = null,
            tint = Ml.Amber,
            modifier = Modifier.size(if (large) 18.dp else 13.dp),
        )
        Text(
            text = text,
            color = Ml.AmberSoft,
            // Same visual weight as RatingBadge: the average is the only rating shown on cards.
            style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

// ---------------------------------------------------------------------------
// Title card (cover-forward, shared by library / search / updates)
// ---------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TitleCard(
    title: TitleDto,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    aliasIndex: Map<String, TagInfo> = emptyMap(),
    tagsOverride: List<String>? = null,
    onLongClick: (() -> Unit)? = null,
    showTags: Boolean = true,
    aggregate: RatingAggregateDto? = null,
) {
    val shape = RoundedCornerShape(22.dp)
    val tags = remember(title.key, title.tags, aliasIndex, tagsOverride) {
        // Pull more raw labels than needed so junk placeholders ("Unknown", "#", ...) never take
        // the two visible card slots, then hide them from the display list.
        visibleTitleTags(tagsOverride ?: title.displayTags(aliasIndex, 12), max = 2)
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(
                        onClick = onClick,
                        onLongClick = onLongClick,
                        onClickLabel = "Открыть",
                        onLongClickLabel = "Убрать из библиотеки",
                    )
                } else {
                    Modifier.clickable(onClick = onClick, onClickLabel = "Открыть")
                }
            )
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.68f)) {
            CoverImage(
                url = title.thumbCoverUrl(),
                title = title.title,
                modifier = Modifier.matchParentSize(),
                shape = RectangleShape,
            )
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Transparent,
                                0.55f to Color.Transparent,
                                1.0f to Color.Black.copy(alpha = 0.78f),
                            )
                        )
                    )
            )
            // One rating per card: the cross-source average replaces the single-source rating when
            // it exists (the average already includes this source); otherwise show the source rating.
            if (aggregate?.hasAverageAcrossSources() == true) {
                AverageRatingBadge(
                    aggregate = aggregate,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                )
            } else {
                RatingBadge(
                    rating = title.rating,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                )
            }
            if (title.isAdultContent()) {
                Pill(
                    text = "18+",
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
                    containerColor = Ml.Rose,
                    contentColor = Ml.OnRose,
                    textStyle = MaterialTheme.typography.labelSmall,
                )
            }
            Pill(
                text = title.sourceLabel(),
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
                containerColor = Color(0xFF0B0A12).copy(alpha = 0.74f),
                contentColor = Color.White.copy(alpha = 0.92f),
                textStyle = MaterialTheme.typography.labelSmall,
            )
        }
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 12.dp)) {
            Text(
                text = title.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 18.sp,
            )
            if (showTags && tags.isNotEmpty()) {
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    tags.take(2).forEachIndexed { index, tag ->
                        Text(
                            text = if (index == 0) tag else "· $tag",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Headers, sections, states
// ---------------------------------------------------------------------------

@Composable
fun CircleIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    size: Dp = 42.dp,
    iconSize: Dp = 20.dp,
    enabled: Boolean = true,
) {
    // Keep the requested visual diameter, but never let the tappable area drop below 48dp.
    val touchSize = if (size < 48.dp) 48.dp else size
    Box(
        modifier = modifier
            .size(touchSize)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(if (enabled) containerColor else containerColor.copy(alpha = 0.4f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) tint else tint.copy(alpha = 0.35f),
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

@Composable
fun MlTopHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    titleStyle: TextStyle = MaterialTheme.typography.displaySmall,
    statusBarPadding: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
) {
    // Screens that put the header inside a scrolling list apply the status-bar inset to the list
    // itself (so scrolled content never slides under the status bar) and pass `false` here.
    val baseModifier = if (statusBarPadding) {
        modifier.fillMaxWidth().statusBarsPadding()
    } else {
        modifier.fillMaxWidth()
    }
    Row(
        modifier = baseModifier
            .padding(start = if (onBack != null) 14.dp else 20.dp, end = 12.dp, top = 10.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            CircleIconButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Назад",
                onClick = onBack,
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = titleStyle,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (trailing != null) trailing()
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.34f),
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                        )
                    )
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp),
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(18.dp),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
            ) {
                Text(actionLabel, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
fun ErrorCard(
    message: String,
    modifier: Modifier = Modifier,
    title: String = "Не удалось загрузить",
    onRetry: (() -> Unit)? = null,
    retryLabel: String = "Повторить",
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(24.dp),
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onRetry != null) {
                TextButton(
                    onClick = onRetry,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(retryLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Shimmer skeletons
// ---------------------------------------------------------------------------

@Composable
fun LoadingShimmer(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(14.dp),
) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "shimmerAlpha",
    )
    Box(
        modifier
            .clip(shape)
            .alpha(alpha)
            .background(
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        MaterialTheme.colorScheme.surfaceContainerHighest,
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                )
            )
    )
}

@Composable
fun TitleCardShimmer(modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        LoadingShimmer(Modifier.fillMaxWidth().aspectRatio(0.68f), RectangleShape)
        Column(Modifier.padding(12.dp)) {
            LoadingShimmer(Modifier.fillMaxWidth().height(14.dp))
            Spacer(Modifier.height(8.dp))
            LoadingShimmer(Modifier.fillMaxWidth(0.65f).height(14.dp))
            Spacer(Modifier.height(10.dp))
            LoadingShimmer(Modifier.fillMaxWidth(0.45f).height(10.dp))
        }
    }
}

// ---------------------------------------------------------------------------
// Segmented toggle & chip flow
// ---------------------------------------------------------------------------

@Composable
fun MlSegmented(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .selectableGroup()
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val bg by animateColorAsState(
                targetValue = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                animationSpec = tween(220),
                label = "segBg",
            )
            val fg by animateColorAsState(
                targetValue = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                animationSpec = tween(220),
                label = "segFg",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(bg)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(index) })
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipFlow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

// ---------------------------------------------------------------------------
// Modal bottom-sheet scrolling support
// ---------------------------------------------------------------------------

/**
 * Runs [content] with the platform overscroll effect (Android 12+ stretch / glow) disabled for
 * every scroll container inside.
 *
 * Used by modal bottom sheets: their scrollable content sits inside the sheet's nested-scroll drag
 * connection, so an edge overscroll stretched the content, wobbled the sheet and could turn into
 * a drag-to-dismiss. The sheets also pass `sheetGesturesEnabled = false` to `ModalBottomSheet`;
 * closing stays available through the scrim, system Back and an explicit close button.
 */
@Composable
fun NoOverscroll(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalOverscrollFactory provides NoOverscrollFactory, content = content)
}

private object NoOverscrollFactory : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = NoOverscrollEffect
    override fun hashCode(): Int = 0x4E4F4F50
    override fun equals(other: Any?): Boolean = other === this
}

/** Pass-through effect: consumes nothing, draws nothing and never reports overscroll in progress. */
private object NoOverscrollEffect : OverscrollEffect {
    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset,
    ): Offset = performScroll(delta)

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        performFling(velocity)
    }

    override val isInProgress: Boolean get() = false
}
