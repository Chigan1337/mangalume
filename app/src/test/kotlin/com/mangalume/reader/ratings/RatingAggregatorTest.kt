package com.mangalume.reader.ratings

import com.mangalume.reader.data.RatingAggregateDto
import com.mangalume.reader.data.RatingQueryDto
import com.mangalume.reader.data.RatingSourceDto
import com.mangalume.reader.data.RatingsAggregateParams
import com.mangalume.reader.data.RatingsAggregateResponse
import com.mangalume.reader.sources.TitleDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingAggregatorTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun source(id: String, name: String, rating: Double) = RatingSourceDto(
        key = "$id:1",
        sourceId = id,
        sourceName = name,
        rating = rating,
    )

    private fun aggregate(
        average: Double? = 9.07,
        count: Int = 5,
        min: Double? = 8.62,
        max: Double? = 10.0,
        sources: List<RatingSourceDto> = listOf(
            source("TOMILOLIB", "TomiloLib", 10.0),
            source("READMANGA_RU", "ReadManga", 9.1),
            source("XCOMIC_RU", "XComic (Russian)", 8.86),
            source("DESUME", "Desu", 8.75),
            source("ZENMANGA", "InkStory", 8.62),
        ),
    ) = RatingAggregateDto(key = "ZENMANGA:1", average = average, count = count, min = min, max = max, sources = sources)

    // ------------------------------------------------------------------ contract

    @Test
    fun contractJsonDecodesIntoDto() {
        val raw = """
            {"items":[
              {"key":"ZENMANGA:5423550080074434953","average":9.07,"count":5,"min":8.62,"max":10.0,
               "sources":[
                 {"key":"TOMILOLIB:9","sourceId":"TOMILOLIB","sourceName":"TomiloLib","rating":10.0},
                 {"key":"READMANGA_RU:1","sourceId":"READMANGA_RU","sourceName":"ReadManga","rating":9.1},
                 {"key":"ZENMANGA:2","sourceId":"ZENMANGA","sourceName":"InkStory","rating":8.62}
               ]},
              {"key":"XCOMIC_RU:7","average":null,"count":0,"min":null,"max":null,"sources":[]}
            ]}
        """.trimIndent()
        val decoded = json.decodeFromString(RatingsAggregateResponse.serializer(), raw)
        assertEquals(2, decoded.items.size)
        val first = decoded.items[0]
        assertEquals("ZENMANGA:5423550080074434953", first.key)
        assertEquals(9.07, first.average!!, 0.0)
        assertEquals(5, first.count)
        assertEquals(8.62, first.min!!, 0.0)
        assertEquals(10.0, first.max!!, 0.0)
        assertEquals(3, first.sources.size)
        assertEquals(RatingSourceDto("TOMILOLIB:9", "TOMILOLIB", "TomiloLib", 10.0), first.sources[0])
        assertEquals(RatingSourceDto("READMANGA_RU:1", "READMANGA_RU", "ReadManga", 9.1), first.sources[1])

        val unknown = decoded.items[1]
        assertEquals("XCOMIC_RU:7", unknown.key)
        assertNull(unknown.average)
        assertNull(unknown.min)
        assertNull(unknown.max)
        assertEquals(0, unknown.count)
        assertTrue(unknown.sources.isEmpty())
    }

    @Test
    fun queryParamsEncodeAsCamelCaseJson() {
        val params = RatingsAggregateParams(
            listOf(
                RatingQueryDto(
                    key = "XCOMIC_RU:1",
                    title = "Тайтл",
                    altTitles = listOf("Alt title"),
                    authors = listOf("Автор"),
                    sourceId = "XCOMIC_RU",
                    sourceName = "XComic",
                    rating = 0.87,
                )
            )
        )
        val encoded = json.encodeToString(RatingsAggregateParams.serializer(), params)
        val root = json.parseToJsonElement(encoded).jsonObject
        val item = root["titles"]!!.jsonArray.single().jsonObject
        assertEquals("XCOMIC_RU:1", item["key"]!!.jsonPrimitive.content)
        assertEquals("Тайтл", item["title"]!!.jsonPrimitive.content)
        assertEquals("Alt title", item["altTitles"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("Автор", item["authors"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("XCOMIC_RU", item["sourceId"]!!.jsonPrimitive.content)
        assertEquals("XComic", item["sourceName"]!!.jsonPrimitive.content)
        assertEquals(0.87, item["rating"]!!.jsonPrimitive.double, 1e-9)
    }

    @Test
    fun toRatingQueryMapsTitleAndDropsInvalidOwnRating() {
        val title = TitleDto(
            key = "SEIMANGA:5",
            sourceId = "SEIMANGA",
            sourceName = "SeiManga",
            title = "Фогленд",
            altTitles = listOf("Fogland"),
            rating = 0.87f,
            authors = listOf("Автор"),
        )
        val query = title.toRatingQuery()
        assertEquals("SEIMANGA:5", query.key)
        assertEquals("Фогленд", query.title)
        assertEquals(listOf("Fogland"), query.altTitles)
        assertEquals(listOf("Автор"), query.authors)
        assertEquals("SEIMANGA", query.sourceId)
        assertEquals("SeiManga", query.sourceName)
        assertEquals(0.87, query.rating!!, 1e-5)

        assertNull(title.copy(rating = 0f).toRatingQuery().rating)
        assertNull(title.copy(rating = -1f).toRatingQuery().rating)
        assertNull(title.copy(rating = Float.NaN).toRatingQuery().rating)
        assertNull(title.copy(rating = Float.POSITIVE_INFINITY).toRatingQuery().rating)
    }

    // ------------------------------------------------------------------ formatting

    @Test
    fun averageFormatsToOneDecimal() {
        assertEquals("9.1", formatAverageRating(9.07))
        assertEquals("8.8", formatAverageRating(8.75))
        assertEquals("8.7", formatAverageRating(8.74))
        assertEquals("10.0", formatAverageRating(10.0))
        assertEquals("0.0", formatAverageRating(0.0))
        assertEquals("10.0", formatAverageRating(12.3))
        assertEquals("0.0", formatAverageRating(-2.0))
        assertNull(formatAverageRating(null))
        assertNull(formatAverageRating(Double.NaN))
        assertNull(formatAverageRating(Double.POSITIVE_INFINITY))
    }

    @Test
    fun sourceRatingIsNeverRescaled() {
        // Values from the core are already 0..10: 1.0 means 1.0/10, not 10/10.
        assertEquals("9.1", formatSourceRating(9.1))
        assertEquals("1.0", formatSourceRating(1.0))
        assertEquals("10.0", formatSourceRating(10.0))
        assertEquals("8.6", formatSourceRating(8.62))
        assertEquals("10.0", formatSourceRating(11.0))
        assertNull(formatSourceRating(0.0))
        assertNull(formatSourceRating(-3.0))
        assertNull(formatSourceRating(null))
        assertNull(formatSourceRating(Double.NaN))
    }

    @Test
    fun sourcesArePluralizedInNominativeAndDative() {
        assertEquals("1 источник", sourcesCountLabel(1))
        assertEquals("2 источника", sourcesCountLabel(2))
        assertEquals("4 источника", sourcesCountLabel(4))
        assertEquals("5 источников", sourcesCountLabel(5))
        assertEquals("11 источников", sourcesCountLabel(11))
        assertEquals("12 источников", sourcesCountLabel(12))
        assertEquals("21 источник", sourcesCountLabel(21))
        assertEquals("22 источника", sourcesCountLabel(22))
        assertEquals("25 источников", sourcesCountLabel(25))
        assertEquals("0 источников", sourcesCountLabel(0))

        assertEquals("среднее по 1 источнику", averageSourcesPhrase(1))
        assertEquals("среднее по 2 источникам", averageSourcesPhrase(2))
        assertEquals("среднее по 4 источникам", averageSourcesPhrase(4))
        assertEquals("среднее по 5 источникам", averageSourcesPhrase(5))
        assertEquals("среднее по 11 источникам", averageSourcesPhrase(11))
        assertEquals("среднее по 21 источнику", averageSourcesPhrase(21))
    }

    @Test
    fun averageIsUsableOnlyWithTwoOrMoreRatedSources() {
        val five = aggregate()
        assertTrue(five.hasAverageAcrossSources())
        assertEquals("9.1 · 5 источников", five.averageHeadline())
        assertEquals("9.1 ср.", five.compactAverageText())
        assertEquals("9.1 · среднее по 5", five.compactAverageText(showCount = true))
        assertEquals("Средний рейтинг по 5 источникам: 9.1", five.averageContentDescription())

        val four = aggregate(average = 8.75, count = 4, min = 8.4, max = 9.6)
        assertEquals("8.8 · 4 источника", four.averageHeadline())
        assertEquals("8.8 ср.", four.compactAverageText())
        assertEquals("8.8 · среднее по 4", four.compactAverageText(showCount = true))
        assertEquals("Средний рейтинг по 4 источникам: 8.8", four.averageContentDescription())

        // A single rated source is not an average "across sources": badges stay hidden.
        val single = aggregate(average = 9.0, count = 1)
        assertFalse(single.hasAverageAcrossSources())
        assertEquals("9.0 · 1 источник", single.averageHeadline())
        assertNull(single.compactAverageText())
        assertNull(single.compactAverageText(showCount = true))
        assertNull(single.averageContentDescription())

        // No ratings at all.
        val none = aggregate(average = null, count = 0, min = null, max = null, sources = emptyList())
        assertFalse(none.hasAverageAcrossSources())
        assertNull(none.averageHeadline())
        assertNull(none.compactAverageText())
        assertNull(none.averageContentDescription())

        // Inconsistent payloads: count >= 2 without average, or NaN average.
        assertFalse(aggregate(average = null, count = 3).hasAverageAcrossSources())
        assertFalse(aggregate(average = Double.NaN, count = 3).hasAverageAcrossSources())
        assertNull(aggregate(average = Double.NaN, count = 3).compactAverageText())
    }

    @Test
    fun sourceLookupAndLabels() {
        val agg = aggregate()
        assertEquals(8.62, agg.sourceFor("ZENMANGA")!!.rating, 0.0)
        assertEquals("InkStory", agg.sourceFor("ZENMANGA")!!.sourceName)
        assertNull(agg.sourceFor("MANGACHAN"))

        assertEquals("SeiManga", sourceRatingLabel(source("SEIMANGA", "SeiManga", 9.5)))
        assertEquals("SEIMANGA", sourceRatingLabel(source("SEIMANGA", "  ", 9.5)))
        assertEquals("?", sourceRatingLabel(RatingSourceDto()))
    }

    @Test
    fun ratingBatchesRespectCoreLimit() {
        fun titles(n: Int) = (0 until n).map { TitleDto(key = "S:$it", sourceId = "S", sourceName = "S", title = "T$it") }

        assertTrue(emptyList<TitleDto>().toRatingBatches().isEmpty())
        assertEquals(listOf(500, 500, 1), titles(1001).toRatingBatches().map { it.size })
        assertEquals(listOf(1, 1, 1, 1), titles(4).toRatingBatches(maxBatch = 0).map { it.size })
        assertEquals(listOf(2, 2), titles(4).toRatingBatches(maxBatch = 2).map { it.size })
        assertEquals(listOf(2), titles(2).toRatingBatches().map { it.size })
        assertEquals(RATINGS_AGGREGATE_MAX_BATCH, 500)
        assertEquals(MIN_SOURCES_FOR_AVERAGE, 2)
    }
}
