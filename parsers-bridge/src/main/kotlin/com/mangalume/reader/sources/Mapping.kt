package com.mangalume.reader.sources

import org.koitharu.kotatsu.parsers.model.ContentRating
import org.koitharu.kotatsu.parsers.model.ContentType
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.ParserMangaSource
import org.jsoup.Jsoup

/** Content types that make a whole source adult. */
internal val ADULT_CONTENT_TYPES: Set<ContentType> = setOf(
    ContentType.HENTAI,
    ContentType.DOUJINSHI,
    ContentType.GAME_CG,
    ContentType.ARTIST_CG,
)

internal fun ParserMangaSource.toSourceDto(): SourceDto = SourceDto(
    id = name,
    name = name,
    title = title,
    locale = locale,
    contentType = contentType.name,
    isBroken = isBroken,
    isAdult = contentType in ADULT_CONTENT_TYPES,
    iconUrl = null,
)

/** Many sources embed HTML in descriptions; show clean readable text instead of tags/entities. */
internal fun cleanDescription(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val parsed = try {
        Jsoup.parse(raw).text()
    } catch (_: Throwable) {
        raw
    }
    return parsed.replace('\u00A0', ' ').replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }
}

internal fun Manga.toTitleDto(sourceOrder: Int): TitleDto {
    val sourceName = source.name
    val parserSource = source as? ParserMangaSource
    return TitleDto(
        key = "$sourceName:$id",
        sourceId = sourceName,
        sourceName = parserSource?.title ?: sourceName,
        title = title,
        altTitles = altTitles.toList(),
        url = url,
        publicUrl = publicUrl,
        rating = rating,
        contentRating = contentRating?.name,
        contentType = parserSource?.contentType?.name,
        coverUrl = coverUrl,
        largeCoverUrl = largeCoverUrl,
        tags = tags.map { tag -> RawTagDto(key = tag.key, title = tag.title) }.distinct(),
        state = state?.name,
        authors = authors.toList(),
        description = cleanDescription(description),
        chapterCount = chapters?.size ?: 0,
        updatedAt = chapters?.maxOfOrNull { chapter -> chapter.uploadDate } ?: 0L,
        sourceOrder = sourceOrder,
    )
}

internal fun TitleDto.toManga(source: ParserMangaSource): Manga {
    val prefix = "${source.name}:"
    val parsedId = key.takeIf { it.startsWith(prefix) }
        ?.removePrefix(prefix)
        ?.toLongOrNull()
    return Manga(
        id = parsedId ?: url.hashCode().toLong(),
        title = title,
        altTitles = altTitles.toSet(),
        url = url,
        publicUrl = publicUrl,
        rating = rating,
        contentRating = contentRating.toEnumOrNull<ContentRating>(),
        coverUrl = coverUrl,
        tags = tags.map { tag -> MangaTag(title = tag.title, key = tag.key, source = source) }.toSet(),
        state = state.toEnumOrNull<MangaState>(),
        authors = authors.toSet(),
        largeCoverUrl = largeCoverUrl,
        description = description,
        chapters = null,
        source = source,
    )
}

internal fun MangaChapter.toChapterDto(sourceId: String): ChapterDto = ChapterDto(
    key = "$sourceId:$id",
    id = id.toString(),
    sourceId = sourceId,
    title = title?.takeIf { it.isNotBlank() } ?: buildFallbackChapterTitle(volume, number),
    number = number,
    volume = volume,
    url = url,
    scanlator = scanlator,
    uploadDate = uploadDate,
    branch = branch,
)

internal fun ChapterDto.toChapter(source: ParserMangaSource): MangaChapter = MangaChapter(
    id = id.toLongOrNull() ?: url.hashCode().toLong(),
    title = title.takeIf { it.isNotBlank() },
    number = if (number < 0f) 0f else number,
    volume = volume.coerceAtLeast(0),
    url = url,
    scanlator = scanlator,
    uploadDate = uploadDate,
    branch = branch,
    source = source,
)

internal fun MangaPage.toPageDto(): PageDto = PageDto(
    id = id.toString(),
    url = url,
    preview = preview,
)

internal fun PageDto.toPage(source: ParserMangaSource): MangaPage = MangaPage(
    id = id.toLongOrNull() ?: url.hashCode().toLong(),
    url = url,
    preview = preview,
    source = source,
)

private fun buildFallbackChapterTitle(volume: Int, number: Float): String = buildString {
    if (volume > 0) append("Том ").append(volume).append(" · ")
    if (number > 0f) append("Глава ").append(formatChapterNumber(number)) else append("Без названия")
}

private fun formatChapterNumber(number: Float): String {
    val raw = number.toString()
    return if (raw.endsWith(".0")) raw.dropLast(2) else raw
}

internal inline fun <reified T : Enum<T>> String?.toEnumOrNull(): T? {
    val value = this?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    for (entry in enumValues<T>()) {
        if (entry.name.equals(value, ignoreCase = true)) return entry
    }
    return null
}
