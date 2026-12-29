package com.mangalume.reader.ai

import com.mangalume.reader.sources.TitleDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiWebSearchTest {

    private val anilistFixture = """
        {"data":{"Page":{"media":[
          {"id":86399,"title":{"romaji":"Tensei Shitara Slime datta Ken","english":"That Time I Got Reincarnated as a Slime","native":"転生したらスライムだった件"},
           "description":"<br>As players of Monster Hunter and Dungeons & Dragons know, the <i>slime</i> is not exactly the kin of a hero.",
           "genres":["Action","Adventure","Comedy","Fantasy"],
           "tags":[{"name":"Reincarnation","rank":90,"isMediaSpoiler":false},{"name":"Isekai","rank":95,"isMediaSpoiler":false},{"name":"Spoiler Tag","rank":10,"isMediaSpoiler":true}],
           "siteUrl":"https://anilist.co/manga/86399","averageScore":82,"popularity":50000},
          {"id":777,"title":{"romaji":"Hentai Thing","english":null,"native":null},"description":"x","genres":["Hentai"],"tags":[],"siteUrl":"https://anilist.co/manga/777","averageScore":70,"popularity":10},
          {"id":778,"title":{"romaji":"Flagged Adult","english":null,"native":null},"description":"x","genres":["Fantasy"],"tags":[],"siteUrl":"https://anilist.co/manga/778","averageScore":70,"popularity":10,"isAdult":true}
        ]}}}
    """.trimIndent()

    private val jikanFixture = """
        {"data":[
          {"mal_id":22535,"url":"https://myanimelist.net/manga/22535","title":"Tensei Shitara Slime datta Ken","title_english":"That Time I Got Reincarnated as a Slime",
           "synopsis":"A <i>slime</i> reincarnation story.<br>Fantasy adventure.","genres":[{"name":"Fantasy"},{"name":"Adventure"}],"themes":[{"name":"Isekai"},{"name":"Reincarnation"}],"demographics":[{"name":"Shounen"}],
           "score":8.2,"members":45000},
          {"mal_id":1,"url":"https://myanimelist.net/manga/1","title":"Adult Manga","title_english":null,"synopsis":"x","genres":[{"name":"Hentai"}],"themes":[],"demographics":[],"score":6.5,"members":100}
        ]}
    """.trimIndent()

    private val shikimoriFixture = """
        [
          {"id":10155615,"name":"Truck san and isekai","russian":"Грузовик сан и исекай","url":"/mangas/10155615-truck-san-and-isekai","kind":"manga","score":null,"genres":null,"description":null},
          {"id":555,"name":"Adult Shiki","russian":"Взрослая манга","url":"/mangas/555-adult","kind":"manga","score":7.1,"genres":[{"id":12,"russian":"Хентай","kind":"genre"}],"description":"<p>Описание</p>"},
          {"id":556,"name":"Magic Academy","russian":"","url":"https://shikimori.one/mangas/556-magic","kind":"manga","score":7.8,"genres":[{"id":10,"russian":"Фэнтези","kind":"genre"}],"description":"<p>Магия &amp; приключения.</p>"}
        ]
    """.trimIndent()

    private val wikipediaFixture = """
        {"batchcomplete":"","query":{"search":[
          {"pageid":4206937,"title":"Now and Then, Here and There","snippet":"2006. Забытые шедевры аниме: <span class=\"searchmatch\">исекай</span>. Мир фантастики.","size":100},
          {"pageid":123,"title":"Исекай","snippet":"Жанр манги &amp; аниме."}
        ]}}
    """.trimIndent()

    @Test
    fun anilistParserExtractsTitleAltTagsScoreAndFiltersAdult() {
        val safe = AiWebParsers.parseAniList(anilistFixture, adultAllowed = false)
        assertEquals(1, safe.size)
        val m = safe[0]
        assertEquals("web:anilist:86399", m.id)
        assertEquals("Tensei Shitara Slime datta Ken", m.title)
        assertEquals("That Time I Got Reincarnated as a Slime", m.altTitle)
        assertEquals(AiWebProvider.ANILIST, m.provider)
        assertEquals(WebMentionKind.TITLE, m.kind)
        assertEquals("https://anilist.co/manga/86399", m.url)
        assertEquals(8.2f, m.score ?: 0f, 0.001f)
        assertEquals(50000, m.popularity ?: 0)
        assertTrue(m.description!!.startsWith("As players of Monster Hunter"))
        assertTrue(m.description!!.contains("slime is not exactly"))
        assertFalse(m.description!!.contains("<i>"))
        assertTrue("Isekai" in m.tags && "Reincarnation" in m.tags && "Action" in m.tags)
        assertFalse("Spoiler Tag" in m.tags)

        // With 18+ allowed the Hentai-genre entry is kept, but the isAdult-flagged one is always skipped.
        val adult = AiWebParsers.parseAniList(anilistFixture, adultAllowed = true)
        assertEquals(2, adult.size)
        assertTrue(adult.any { it.id == "web:anilist:777" })
        assertFalse(adult.any { it.id == "web:anilist:778" })
        assertTrue(AiWebParsers.parseAniList("not json", true).isEmpty())
    }

    @Test
    fun jikanParserExtractsStructuredTitlesAndFiltersAdultGenres() {
        val safe = AiWebParsers.parseJikan(jikanFixture, adultAllowed = false)
        assertEquals(1, safe.size)
        val m = safe[0]
        assertEquals("web:jikan:22535", m.id)
        assertEquals("Tensei Shitara Slime datta Ken", m.title)
        assertEquals("That Time I Got Reincarnated as a Slime", m.altTitle)
        assertEquals(AiWebProvider.JIKAN, m.provider)
        assertEquals(WebMentionKind.TITLE, m.kind)
        assertEquals(8.2f, m.score ?: 0f, 0.001f)
        assertEquals(45000, m.popularity ?: 0)
        assertTrue("Isekai" in m.tags && "Fantasy" in m.tags && "Shounen" in m.tags)
        assertEquals("A slime reincarnation story. Fantasy adventure.", m.description)
        assertEquals("https://myanimelist.net/manga/22535", m.url)
        assertEquals(2, AiWebParsers.parseJikan(jikanFixture, adultAllowed = true).size)
        assertTrue(AiWebParsers.parseJikan("""{"data":null}""", true).isEmpty())
    }

    @Test
    fun shikimoriParserUsesRussianTitleResolvesUrlAndFiltersAdultGenres() {
        val safe = AiWebParsers.parseShikimori(shikimoriFixture, adultAllowed = false)
        assertEquals(2, safe.size)
        assertEquals("Грузовик сан и исекай", safe[0].title)
        assertEquals("Truck san and isekai", safe[0].altTitle)
        assertEquals("https://shikimori.one/mangas/10155615-truck-san-and-isekai", safe[0].url)
        assertEquals("web:shikimori:10155615", safe[0].id)
        // Missing Russian falls back to the original name; description HTML is cleaned.
        assertEquals("Magic Academy", safe[1].title)
        assertEquals("https://shikimori.one/mangas/556-magic", safe[1].url)
        assertEquals("Магия & приключения.", safe[1].description)
        assertEquals(7.8f, safe[1].score ?: 0f, 0.001f)
        assertTrue("Фэнтези" in safe[1].tags)

        val adult = AiWebParsers.parseShikimori(shikimoriFixture, adultAllowed = true)
        assertEquals(3, adult.size)
        assertTrue(adult.any { it.id == "web:shikimori:555" })
        assertTrue(AiWebParsers.parseShikimori("""{"not":"array"}""", true).isEmpty())
    }

    @Test
    fun wikipediaParserBuildsCuridLinkAndCleansSnippet() {
        val mentions = AiWebParsers.parseWikipedia(wikipediaFixture)
        assertEquals(2, mentions.size)
        assertEquals("Now and Then, Here and There", mentions[0].title)
        assertEquals("web:wiki:4206937", mentions[0].id)
        assertEquals("https://ru.wikipedia.org/?curid=4206937", mentions[0].url)
        assertEquals(WebMentionKind.MENTION, mentions[0].kind)
        assertEquals(AiWebProvider.WIKIPEDIA, mentions[0].provider)
        assertTrue(mentions[0].description!!.contains("исекай"))
        assertFalse(mentions[0].description!!.contains("searchmatch"))
        assertEquals("Исекай", mentions[1].title)
        assertEquals("Жанр манги & аниме.", mentions[1].description)
    }

    @Test
    fun duckDuckGoHtmlParserReadsResultsAndDecodesRedirectLinks() {
        val html = """
            <html><body>
            <div class="result results_links">
              <h2 class="result__title">
                <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fmangalib.org%2Fmanga%2Fisekai&amp;rut=abc123">Исекай <b>с оружием</b> — читать онлайн</a>
              </h2>
              <a class="result__snippet" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fmangalib.org%2Fmanga%2Fisekai">Лучшая <b>манга</b> про исекай и оружие &amp; приключения.</a>
            </div>
            <div class="result results_links">
              <h2 class="result__title"><a rel="nofollow" class="result__a" href="https://example.org/top-isekai">Топ исекаев</a></h2>
              <a class="result__snippet" href="https://example.org/top-isekai">Подборка лучших историй про попаданцев.</a>
            </div>
            </body></html>
        """.trimIndent()
        val mentions = AiWebParsers.parseDuckDuckGo(html)
        assertEquals(2, mentions.size)
        assertEquals("Исекай с оружием — читать онлайн", mentions[0].title)
        assertEquals("https://mangalib.org/manga/isekai", mentions[0].url)
        assertEquals("mangalib.org", mentions[0].altTitle)
        assertEquals("Лучшая манга про исекай и оружие & приключения.", mentions[0].description)
        assertEquals(AiWebProvider.DUCKDUCKGO, mentions[0].provider)
        assertEquals(WebMentionKind.MENTION, mentions[0].kind)
        assertEquals("https://example.org/top-isekai", mentions[1].url)
        assertEquals("example.org", mentions[1].altTitle)
        assertEquals("Топ исекаев", mentions[1].title)
    }

    @Test
    fun duckDuckGoLiteParserReadsResultLinkAndSnippet() {
        val html = """
            <html><body><table>
            <tr><td><a rel="nofollow" href="https://example.org/isekai" class='result-link'>Isekai Manga</a></td></tr>
            <tr><td class='result-snippet'>Snippet here about <b>isekai</b>.</td></tr>
            </table></body></html>
        """.trimIndent()
        val mentions = AiWebParsers.parseDuckDuckGo(html)
        assertEquals(1, mentions.size)
        assertEquals("Isekai Manga", mentions[0].title)
        assertEquals("https://example.org/isekai", mentions[0].url)
        assertEquals("Snippet here about isekai.", mentions[0].description)
        assertEquals("example.org", mentions[0].altTitle)
    }

    @Test
    fun duckDuckGoChallengePageFailsGracefully() {
        val challenge = "<html><body><div class=\"anomaly-modal__title\">Unfortunately, bots use DuckDuckGo too. Please complete the following challenge.</div></body></html>"
        assertTrue(AiWebParsers.isDuckDuckGoChallenge(challenge))
        assertTrue(AiWebParsers.parseDuckDuckGo(challenge).isEmpty())
        assertEquals("https://example.org/a?b=1", AiWebParsers.decodeDuckDuckGoUrl("//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fa%3Fb%3D1&amp;rut=x"))
    }

    @Test
    fun bingHtmlParserFollowsAnchorWrappingHeadingAndSkipsNonOrganicBlocks() {
        val html = """
            <html><body><ol id="b_results">
            <li class="b_algo" data-id iid=SERP.1>
              <div class="b_tpcn"><a class="tilk" href="https://mangalib.org/">favicon link</a></div>
              <div class="b_algoheader"><a href="https://mangalib.org/isekai" h="ID=SERP,5092.2"><h2>Исекай с <strong>оружием</strong> — читать</h2></a></div>
              <div class="b_caption"><p class="b_lineclamp3">Манга про попаданца с оружием &amp; магией.</p></div>
            </li>
            <li class="b_algo">
              <div class="b_algoheader"><a href="https://example.com/second"><h2>Второй результат</h2></a></div>
              <div class="b_caption"><p>Описание второго.</p></div>
            </li>
            <li class="b_ans">Не органический результат</li>
            </ol></body></html>
        """.trimIndent()
        val mentions = AiWebParsers.parseBing(html)
        assertEquals(2, mentions.size)
        assertEquals("Исекай с оружием — читать", mentions[0].title)
        assertEquals("https://mangalib.org/isekai", mentions[0].url)
        assertEquals("mangalib.org", mentions[0].altTitle)
        assertEquals("Манга про попаданца с оружием & магией.", mentions[0].description)
        assertEquals(AiWebProvider.BING, mentions[0].provider)
        assertEquals(WebMentionKind.MENTION, mentions[0].kind)
        assertEquals("Второй результат", mentions[1].title)
        assertEquals("https://example.com/second", mentions[1].url)
        assertTrue(AiWebParsers.parseBing("<html><body>no results</body></html>").isEmpty())
    }

    @Test
    fun htmlEntitiesAndTagCleaningAreRobust() {
        assertEquals("«Тест» & «x» A …", AiWebParsers.decodeHtmlEntities("&laquo;Тест&raquo; &amp; &#171;x&#187; &#x41; &hellip;"))
        assertEquals("Привет мир & друзья", AiWebParsers.cleanHtml("<p>Привет<br>мир &amp; <b>друзья</b></p>"))
        assertEquals("a < b", AiWebParsers.decodeHtmlEntities("a &lt; b"))
        assertEquals("&unknown;", AiWebParsers.decodeHtmlEntities("&unknown;"))
    }

    @Test
    fun mergeWebMentionsDeduplicatesPrefersStructuredAndMergesProviders() {
        val ani = WebMention(
            id = "web:anilist:1", title = "Isekai Sword", altTitle = "Меч исекая",
            provider = AiWebProvider.ANILIST, kind = WebMentionKind.TITLE,
            tags = listOf("Isekai", "Action"), score = 8.0f, popularity = 100, url = "https://anilist.co/manga/1",
            description = "Короткое описание.",
        )
        val shiki = WebMention(
            id = "web:shikimori:1", title = "isekai-sword!", provider = AiWebProvider.SHIKIMORI,
            kind = WebMentionKind.TITLE, tags = listOf("Фэнтези"), score = 7.5f, url = "https://shikimori.one/mangas/1",
        )
        val bing = WebMention(
            id = "web:bing:1", title = "Isekai Sword", provider = AiWebProvider.BING,
            kind = WebMentionKind.MENTION, description = "Более длинное описание страницы про меч и исекай.",
            url = "https://mangalib.org/isekai",
        )
        val other = WebMention(id = "web:wiki:1", title = "Исекай", provider = AiWebProvider.WIKIPEDIA, kind = WebMentionKind.MENTION)
        val merged = mergeWebMentions(listOf(other, bing, shiki, ani))
        assertEquals(2, merged.size)
        val first = merged[0]
        assertEquals("web:anilist:1", first.id)
        assertEquals(WebMentionKind.TITLE, first.kind)
        assertEquals(AiWebProvider.ANILIST, first.provider)
        assertTrue("Shikimori" in first.alsoOn && "Bing" in first.alsoOn)
        assertEquals("AniList · Shikimori · Bing", first.siteLabel)
        assertEquals("Более длинное описание страницы про меч и исекай.", first.description)
        assertEquals("https://anilist.co/manga/1", first.url)
        assertEquals(setOf("Isekai", "Action", "Фэнтези"), first.tags.toSet())
        assertEquals(8.0f, first.score ?: 0f, 0.001f)
        assertEquals("Исекай", merged[1].title)
        assertEquals(1, mergeWebMentions(listOf(ani, shiki, bing), limit = 1).size)
        assertTrue(mergeWebMentions(emptyList()).isEmpty())
        assertEquals("isekaisword", normalizeWebTitle("Isekai-Sword!"))
    }

    @Test
    fun webMappingsMapCanonicalIdsToProviderFilters() {
        val filter = AiWebMappings.aniListFilter(
            includeIds = listOf("isekai", "action", "fantasy", "romance"),
            excludeIds = listOf("harem", "horror", "ecchi"),
        )
        assertEquals(listOf("Isekai"), filter.tags)
        assertEquals(listOf("Action", "Fantasy"), filter.genres)
        assertTrue(filter.tagsNot.containsAll(listOf("Female Harem", "Male Harem", "Mixed Gender Harem")))
        assertTrue("Horror" in filter.genresNot && "Ecchi" in filter.genresNot)
        assertTrue(AiWebMappings.aniListFilter(emptyList(), emptyList()).isEmpty)

        assertEquals(listOf(10, 1, 22), AiWebMappings.shikimoriGenreIds(listOf("fantasy", "action", "unknown", "romance"), emptyList(), limit = 4))
        assertEquals(listOf(10, 1), AiWebMappings.shikimoriGenreIds(listOf("fantasy", "action", "romance"), emptyList(), limit = 2))
        assertEquals(listOf(1), AiWebMappings.shikimoriGenreIds(listOf("action", "fantasy"), listOf("fantasy")))
        assertTrue(AiWebMappings.shikimoriGenreIds(emptyList(), emptyList()).isEmpty())

        val canonical = AiWebMappings.canonicalIdsForWebLabels(
            listOf("Isekai", "Female Harem", "Swordplay", "Sci-Fi", "Фэнтези", "Action", "Unknown Label"),
            AiTagCatalog.tags,
        )
        assertTrue(canonical.containsAll(listOf("isekai", "harem", "action", "sci-fi", "fantasy")))
        assertFalse(canonical.contains("unknown-label"))
    }

    // ------------------------------------------------------------------ semantic title resolution

    private fun titleDto(
        title: String,
        altTitles: List<String> = emptyList(),
        key: String = "src:${title.hashCode()}",
    ): TitleDto = TitleDto(key = key, sourceId = "src", sourceName = "Source", title = title, altTitles = altTitles)

    @Test
    fun titleMatcherHandlesCasePunctuationYoAndExactRussianLatin() {
        assertTrue(titleStringsMatch("Конец света для гарема", "конец света для гарема!"))
        assertTrue(titleStringsMatch("Ёжик в тумане", "ежик в тумане"))
        assertTrue(titleStringsMatch("World's End Harem", "Worlds End Harem"))
        assertTrue(titleStringsMatch("Re:Zero — жизнь с нуля", "Re Zero жизнь с нуля"))
        assertTrue(titleStringsMatch("Рай наоборот", "РАЙ НАОБОРОТ"))
        assertFalse(titleStringsMatch("Конец света для гарема", "Рай наоборот"))
        assertFalse(titleStringsMatch("", "Конец света"))
        assertFalse(titleStringsMatch("Конец света", ""))
        assertEquals("конец света для гарема", normalizeTitleSpaced("  Конец   СВЕТА, для гарема!! "))
        assertEquals(setOf("конец", "света", "гарема"), titleMatchTokens("Конец света для гарема"))
    }

    @Test
    fun titleMatchesAnyNameResolvesAltTitlesAndContainment() {
        val harem = titleDto(
            "Конец света для гарема",
            listOf("World's End Harem", "World's End Harem: After World"),
        )
        assertTrue(titleMatchesAnyName(harem, listOf("Конец света для гарема")))
        assertTrue(titleMatchesAnyName(harem, listOf("World's End Harem")))
        assertTrue(titleMatchesAnyName(harem, listOf("worlds end harem")))
        // Compact containment when the shorter normalized title is long enough (>= 6 chars).
        assertTrue(titleMatchesAnyName(harem, listOf("Конец света")))
        assertTrue(titleMatchesAnyName(titleDto("World's End Harem: After World"), listOf("World's End Harem")))
        // Token overlap: 3 of 3 significant tokens shared despite different order (Jaccard 1.0 >= 0.75).
        assertTrue(titleStringsMatch("World's End Harem", "Harem at the World's End"))
        // Containment also covers longer subtitles.
        assertTrue(titleStringsMatch("World's End Harem", "World's End Harem Academy"))
        assertFalse(titleMatchesAnyName(harem, listOf("Рай наоборот", "Parallel Paradise")))
        assertFalse(titleMatchesAnyName(harem, emptyList()))
    }

    @Test
    fun titleMatcherRejectsPartialGenericWordOverlap() {
        val harem = titleDto("Конец света для гарема", listOf("World's End Harem"))
        val haremAcademy = titleDto("Harem Academy", listOf("Гаремная академия"))
        val darkEnd = titleDto("Тёмный конец")
        val genericHarem = titleDto("Гарем")
        assertFalse(titleMatchesAnyName(harem, listOf("Harem Academy")))
        assertFalse(titleMatchesAnyName(harem, listOf("Гарем")))
        assertFalse(titleMatchesAnyName(haremAcademy, listOf("World's End Harem")))
        assertFalse(titleMatchesAnyName(harem, listOf("The End")))
        assertFalse(titleStringsMatch("The End", "World's End Harem"))
        assertFalse(titleStringsMatch("Гарем", "Конец света для гарема"))
        assertFalse(titleStringsMatch("World", "World's End Harem"))
        assertFalse(titleStringsMatch("Гарем", "Гарем: конец света"))
        assertFalse(titleMatchesAnyName(darkEnd, listOf("Конец света для гарема")))
        assertFalse(titleMatchesAnyName(genericHarem, listOf("Конец света для гарема")))
        // Sanity: the candidate's own alt title still matches.
        assertTrue(titleMatchesAnyName(harem, listOf("World's End Harem")))
    }

    @Test
    fun candidateSearchNamesPrefersCrossScriptAltTitlesDedupesAndCaps() {
        val candidates = listOf(
            AiTitleCandidate(
                title = "Конец света для гарема",
                altTitles = listOf("Конец света для гарема", "World's End Harem", "World's End Harem: After World"),
                confidence = 0.95f,
            ),
            AiTitleCandidate(title = "World's End Harem", altTitles = listOf("Конец света для гарема"), confidence = 0.8f),
            AiTitleCandidate(title = "Рай наоборот", altTitles = listOf("Parallel Paradise"), confidence = 0.7f),
        )
        val names = candidateSearchNames(candidates, maxCandidates = 6, maxNames = 12)
        assertEquals(
            listOf(
                "Конец света для гарема",
                "World's End Harem",
                "World's End Harem: After World",
                "Рай наоборот",
                "Parallel Paradise",
            ),
            names,
        )
        assertEquals(listOf("Конец света для гарема"), candidateSearchNames(candidates, maxCandidates = 6, maxNames = 1))
        assertTrue(candidateSearchNames(emptyList()).isEmpty())

        // Latin primary with Cyrillic alt puts the Cyrillic name first among alternatives.
        val latinPrimary = AiTitleCandidate(title = "Parallel Paradise", altTitles = listOf("Рай наоборот", "Параллельный рай"))
        assertEquals(
            listOf("Parallel Paradise", "Рай наоборот", "Параллельный рай"),
            candidateSearchNames(listOf(latinPrimary)),
        )

        // All known names of the first candidates (used for fuzzy matching resolved titles).
        val matchNames = candidateMatchNames(candidates)
        assertTrue("World's End Harem" in matchNames && "Конец света для гарема" in matchNames && "Parallel Paradise" in matchNames)
        // Default candidate cap is 6; the name cap is 24.
        assertEquals(6, candidateMatchNames(List(60) { AiTitleCandidate(title = "Title $it") }).size)
        assertEquals(
            24,
            candidateMatchNames(List(60) { AiTitleCandidate(title = "Title $it", altTitles = listOf("Alt1 $it", "Alt2 $it", "Alt3 $it")) }).size,
        )

        assertEquals(listOf("Конец света для гарема", "World's End Harem"), orderNamesForLanguage(names.take(2), "ru"))
        assertEquals(listOf("World's End Harem", "Конец света для гарема"), orderNamesForLanguage(names.take(2), "en"))
        assertEquals(names.take(2), orderNamesForLanguage(names.take(2), "all"))
        assertEquals("Конец света для гарема", candidateCyrillicName(candidates[0]))
        assertEquals("World's End Harem", candidateLatinName(candidates[0]))

        // Live resolution: one language-appropriate name per top candidate first, then alternatives.
        assertEquals(listOf("Конец света для гарема", "Рай наоборот", "World's End Harem"), liveResolutionNames(candidates, "ru", maxNames = 3))
        assertEquals(listOf("World's End Harem", "Parallel Paradise", "World's End Harem: After World"), liveResolutionNames(candidates, "en", maxNames = 3))
        assertEquals(listOf("Конец света для гарема", "World's End Harem", "Рай наоборот"), liveResolutionNames(candidates, "all", maxNames = 3))
        assertTrue(liveResolutionNames(emptyList(), "ru").isEmpty())
    }

    @Test
    fun webTasksSearchTitleCandidatesOnAniListShikimoriJikanWikiAndBingRawQuery() {
        val plan = AiSearchPlan(
            queries = listOf("мир без мужчин", "world without men"),
            includeTags = listOf("harem"),
            titleCandidates = listOf(
                AiTitleCandidate(title = "Конец света для гарема", altTitles = listOf("World's End Harem"), confidence = 0.95f),
                AiTitleCandidate(title = "Рай наоборот", altTitles = listOf("Parallel Paradise"), confidence = 0.8f),
                AiTitleCandidate(title = "Третий лишний", altTitles = listOf("Third Extra"), confidence = 0.5f),
            ),
        )
        val tasks = AiWebResearcher().buildTasks(
            rawQuery = "Манга про то как в мире почти не осталось мужчин",
            plan = plan,
            adultAllowed = false,
            language = "ru",
        )

        // AniList: Latin/romaji title searches first, thematic tag query as a low-priority extra (max 3 calls).
        val anilist = tasks.filter { it.provider == AiWebProvider.ANILIST }
        assertTrue(anilist.size <= 3)
        assertEquals(listOf("World's End Harem", "Parallel Paradise"), anilist.take(2).map { it.queryText })
        assertEquals(3, anilist.size)
        assertTrue(anilist.all { it.request.method == "POST" && it.request.url.toString().startsWith("https://graphql.anilist.co") })
        // Only the top 2 candidates are searched; the third one is not.
        assertTrue(tasks.none { it.queryText.contains("Third Extra") })

        // Shikimori: Russian title searches for the top 2 candidates; no genre-list fallback.
        val shikimori = tasks.filter { it.provider == AiWebProvider.SHIKIMORI }
        assertEquals(listOf("Конец света для гарема", "Рай наоборот"), shikimori.map { it.queryText })
        assertTrue(shikimori.all { it.request.url.toString().startsWith("https://shikimori.one/api/mangas?search=") })
        assertTrue(shikimori.all { it.request.url.toString().contains("censored=true") })
        assertTrue(shikimori.none { it.request.url.toString().contains("genre%5B%5D") })

        // Jikan: first recalled work (Latin/romaji preferred).
        val jikan = tasks.filter { it.provider == AiWebProvider.JIKAN }
        assertEquals(1, jikan.size)
        assertEquals("World's End Harem", jikan[0].queryText)
        assertTrue(jikan[0].request.url.toString().startsWith("https://api.jikan.moe/v4/manga?q="))

        // Wikipedia: top recalled work (Cyrillic for ru wiki) + "манга".
        val wiki = tasks.filter { it.provider == AiWebProvider.WIKIPEDIA }
        assertEquals(1, wiki.size)
        assertEquals("Конец света для гарема манга", wiki[0].queryText)
        assertTrue(wiki[0].request.url.toString().startsWith("https://ru.wikipedia.org/w/api.php"))

        // Bing/DDG: PRIMARY query is the raw user description (no duplicated «манга»); extra Bing task for the top work.
        val bing = tasks.filter { it.provider == AiWebProvider.BING }
        assertEquals(2, bing.size)
        assertEquals("Манга про то как в мире почти не осталось мужчин", bing[0].queryText)
        assertTrue(bing[0].request.url.toString().startsWith("https://www.bing.com/search?q="))
        assertEquals("Конец света для гарема манга", bing[1].queryText)
        val ddg = tasks.filter { it.provider == AiWebProvider.DUCKDUCKGO }
        assertEquals(1, ddg.size)
        assertEquals("Манга про то как в мире почти не осталось мужчин", ddg[0].queryText)
        assertTrue(ddg[0].request.url.toString().startsWith("https://html.duckduckgo.com/html/?q="))
    }

    @Test
    fun webTasksFallbackToSemanticQueriesWhenNoTitleCandidates() {
        val plan = AiSearchPlan(
            queries = listOf("мир без мужчин", "world without men"),
            includeTags = listOf("harem"),
            plotKeywords = listOf("мир без мужчин"),
        )
        val tasks = AiWebResearcher().buildTasks(
            rawQuery = "Манга про мир без мужчин",
            plan = plan,
            adultAllowed = false,
            language = "ru",
        )
        val anilist = tasks.filter { it.provider == AiWebProvider.ANILIST }
        assertEquals(2, anilist.size)
        assertEquals("world without men", anilist[0].queryText)
        assertTrue(anilist[1].queryText.startsWith("tags:"))
        val shikimori = tasks.filter { it.provider == AiWebProvider.SHIKIMORI }
        assertEquals(2, shikimori.size)
        assertTrue(shikimori.any { it.request.url.toString().contains("genre%5B%5D=35") })
        assertEquals("мир без мужчин", shikimori.first { it.request.url.toString().contains("search=") }.queryText)
        val jikan = tasks.first { it.provider == AiWebProvider.JIKAN }
        assertEquals("world without men", jikan.queryText)
        val wiki = tasks.first { it.provider == AiWebProvider.WIKIPEDIA }
        assertEquals("Манга про мир без мужчин манга", wiki.queryText)
        val bing = tasks.filter { it.provider == AiWebProvider.BING }
        assertEquals(1, bing.size)
        assertEquals("Манга про мир без мужчин", bing[0].queryText)

        // Raw description without «манга» gets the suffix once; titleCandidate adds a second Bing task.
        val planWithTitle = plan.copy(titleCandidates = listOf(AiTitleCandidate(title = "Рай наоборот", altTitles = listOf("Parallel Paradise"))))
        val titledBing = AiWebResearcher().buildTasks("хочу мангу про мир без мужчин", planWithTitle, adultAllowed = false, language = "ru")
            .filter { it.provider == AiWebProvider.BING }
        assertEquals(2, titledBing.size)
        assertEquals("хочу мангу про мир без мужчин", titledBing[0].queryText)
        assertEquals("Рай наоборот манга", titledBing[1].queryText)
        val plainBing = AiWebResearcher().buildTasks("мир без мужчин", AiSearchPlan(), adultAllowed = false, language = "ru")
            .filter { it.provider == AiWebProvider.BING }
        assertEquals(1, plainBing.size)
        assertEquals("мир без мужчин манга", plainBing[0].queryText)

        // No web tasks when there is nothing to search at all.
        assertTrue(AiWebResearcher().buildTasks("", AiSearchPlan(), adultAllowed = false, language = "ru").isEmpty())
    }

    @Test
    fun mergeWebMentionsPrefersCandidateTitleMatchesAndKeepsStructuredFirst() {
        val other = WebMention(
            id = "web:anilist:2", title = "Harem Academy", provider = AiWebProvider.ANILIST,
            kind = WebMentionKind.TITLE, popularity = 999,
        )
        val exact = WebMention(
            id = "web:anilist:1", title = "World's End Harem", altTitle = "Конец света для гарема",
            provider = AiWebProvider.ANILIST, kind = WebMentionKind.TITLE, popularity = 10,
        )
        val context = WebMention(
            id = "web:bing:1", title = "Конец света для гарема — читать онлайн", provider = AiWebProvider.BING,
            kind = WebMentionKind.MENTION,
        )
        val merged = mergeWebMentions(listOf(other, context, exact), preferredNames = listOf("Конец света для гарема"))
        assertEquals("web:anilist:1", merged[0].id)
        assertEquals("web:anilist:2", merged[1].id)
        assertEquals(WebMentionKind.MENTION, merged[2].kind)
        assertFalse(mentionMatchesAnyName(other, listOf("Конец света для гарема")))
        assertTrue(mentionMatchesAnyName(exact, listOf("Конец света для гарема")))
        assertEquals(32, AiWebResearcher.MAX_MERGED_MENTIONS)
    }
}
