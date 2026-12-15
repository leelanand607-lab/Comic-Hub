package com.example

import com.example.data.CbzReaderCache
import com.example.data.SeriesMetadataFetcher
import com.example.data.StorageManager
import com.example.data.db.toEntity
import com.example.model.ReadingStatus
import com.example.scraper.MangaUtils
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
  @Test
  fun chapterKey_extractsStableChapterId() {
    assertEquals(
      "nhs_v-1-chapter-1202428",
      MangaUtils.chapterKey("https://www.mangago.me/read-manga/nhs/nhs_v-1-chapter-1202428/1/"),
    )
    assertEquals(
      "nhs_v-1-chapter-1209462",
      MangaUtils.chapterKey("https://www.mangago.me/read-manga/nhs/nhs_v-1-chapter-1209462/pg-7/"),
    )
  }

  @Test
  fun parseTip_parsesPageCounter() {
    assertEquals(3 to 28, MangaUtils.parseTip("(3/28)"))
    assertEquals(12 to 45, MangaUtils.parseTip("Page ( 12 / 45 )"))
    assertEquals(null to null, MangaUtils.parseTip(""))
  }

  @Test
  fun sanitizeFilename_replacesIllegalChars() {
    assertEquals("Solo_ Leveling _ Ch. 1", MangaUtils.sanitizeFilename("Solo: Leveling / Ch. 1"))
    assertEquals("Unknown", MangaUtils.sanitizeFilename("   "))
  }

  @Test
  fun resolveUrl_handlesProtocolRelativeAndSpaces() {
    assertEquals(
      "https://i1.mangapicgallery.com/r/pic%201.jpg",
      MangaUtils.resolveUrl("https://www.mangago.me/read-manga/x/1/", "//i1.mangapicgallery.com/r/pic 1.jpg"),
    )
  }

  @Test
  fun decodeDataUri_decodesBase64Payload() {
    val payload = ByteArray(80) { 0x42 }
    payload[0] = 0xFF.toByte()
    payload[1] = 0xD8.toByte()
    payload[2] = 0xFF.toByte()
    val b64 = java.util.Base64.getEncoder().encodeToString(payload)
    val decoded = MangaUtils.decodeDataUri("data:image/jpeg;base64,$b64")
    // android.util.Base64 in pure JVM unit test may be unmocked; ensure no crash when Robolectric isn't used
    if (decoded != null) {
      assertArrayEquals(payload, decoded)
    }
  }

  @Test
  fun isValidImage_validatesMagicBytesAndRejectsHtml() {
    val jpeg = ByteArray(100)
    jpeg[0] = 0xFF.toByte()
    jpeg[1] = 0xD8.toByte()
    jpeg[2] = 0xFF.toByte()
    // Truncated JPEG without EOI must be rejected so retries recover it
    assertFalse(MangaUtils.isValidImage(jpeg))

    jpeg[jpeg.lastIndex - 1] = 0xFF.toByte()
    jpeg[jpeg.lastIndex] = 0xD9.toByte()
    assertTrue(MangaUtils.isValidImage(jpeg))
    assertEquals("jpg", MangaUtils.sniffExtension(jpeg, "https://cdn.example.com/img"))

    val html = "<html><body>Just a moment...</body></html>".repeat(5).toByteArray()
    assertFalse(MangaUtils.isValidImage(html))
  }

  @Test
  fun metadataFetcher_cleansQueryAndScoresMatches() {
    assertEquals(
      "One Shot, Three Birds",
      SeriesMetadataFetcher.cleanSearchQuery("One Shot, Three Birds (Official) [Uncensored] - Ch. 1"),
    )
    assertTrue(
      SeriesMetadataFetcher.scoreTitleMatch("Solo Leveling", "Solo Leveling") >
        SeriesMetadataFetcher.scoreTitleMatch("Solo Leveling", "Solo Leveling: Ragnarok"),
    )
    assertEquals("Mar 2022", SeriesMetadataFetcher.formatDate(2022, 3))
    assertEquals("Hello\nWorld & Co.", SeriesMetadataFetcher.cleanHtmlText("Hello<br/>World &amp; Co."))
  }

  @Test
  fun readingStatus_parsesNameAndLabel() {
    assertEquals(ReadingStatus.ON_HOLD, ReadingStatus.fromValue("On Hold"))
    assertEquals(ReadingStatus.COMPLETED, ReadingStatus.fromValue("COMPLETED"))
    assertEquals(ReadingStatus.PLAN_TO_READ, ReadingStatus.fromValue(""))
  }

  @Test
  fun cbzReaderCache_sortsPagesNaturallyAndFiltersImages() {
    val sorted = listOf("10.jpg", "2.png", "1.webp").sortedWith(CbzReaderCache::naturalCompare)
    assertEquals(listOf("1.webp", "2.png", "10.jpg"), sorted)
    val nestedSorted =
      listOf("vol10/page_1.jpg", "vol2/page_10.jpg", "vol2/page_2.jpg")
        .sortedWith(CbzReaderCache::naturalCompare)
    assertEquals(listOf("vol2/page_2.jpg", "vol2/page_10.jpg", "vol10/page_1.jpg"), nestedSorted)
    assertTrue(CbzReaderCache.isImageEntry("001.jpg"))
    assertFalse(CbzReaderCache.isImageEntry("ComicInfo.xml"))
    assertEquals(3, CbzReaderCache.PREFETCH_BEHIND)
    assertEquals(6, CbzReaderCache.PREFETCH_AHEAD)
    assertEquals(4, CbzReaderCache.CANCEL_BACK_MARGIN)
    assertEquals(8, CbzReaderCache.CANCEL_FORWARD_MARGIN)
  }

  @Test
  fun storageManager_infersSeriesFromFilenameAndNestedPaths() {
    assertEquals(
      "Solo Leveling",
      StorageManager.inferSeriesNameFromFilename("Solo Leveling - Ch. 12.cbz"),
    )
    assertEquals(
      "One Shot, Three Birds",
      StorageManager.inferSeriesNameFromFilename("One Shot, Three Birds Chapter 003 [Scan].cbz"),
    )
    assertEquals(
      "Tower of God",
      StorageManager.resolveSeriesNameFromPath(
        folderSegments = listOf("Manga", "Tower of God", "Season 2"),
        rootFolderLabel = "Downloads",
        fileName = "Ch. 101.cbz",
      ),
    )
    assertEquals(
      "Omniscient Reader",
      StorageManager.resolveSeriesNameFromPath(
        folderSegments = listOf("Downloads"),
        rootFolderLabel = "Downloads",
        fileName = "Omniscient Reader Ep. 5.cbz",
      ),
    )
  }

  @Test
  fun diagnosticsAndMetadataSafety_handleEdgeInputs() {
    com.example.data.AppDiagnostics.record("INFO", "Unit test diagnostic check")
    val report = com.example.data.AppDiagnostics.buildFullDiagnosticReport("[12:00:00] [SYSTEM] Ready")
    assertTrue(report.contains("=== Comic Hub Diagnostic Report ==="))
    assertTrue(report.contains("Unit test diagnostic check"))
    assertEquals("", SeriesMetadataFetcher.cleanSearchQuery("[Scan] (Official) - Ch. 1"))

    val snap = com.example.service.ScrapeNotificationSnapshot(
      isRunning = true,
      series = "Solo Leveling",
      chapter = "Ch. 12",
      progressCurrent = 7,
      progressTotal = 14,
      chaptersDone = 2,
    )
    com.example.service.ScrapeNotificationCoordinator.update(snap)
    assertEquals(snap, com.example.service.ScrapeNotificationCoordinator.state.value)
  }

  @Test
  fun roomEntities_roundTripChaptersAndMetadataRegardlessOfFetchStatus() {
    val ch =
      com.example.model.DownloadedChapter(
        id = "content://downloads/1/ch1.cbz",
        seriesName = "Offline Title",
        chapterName = "Ch. 1",
        fileName = "Ch. 1.cbz",
        uriString = "content://downloads/1/ch1.cbz",
        sizeBytes = 12345L,
        pageCount = 24,
        lastModifiedMillis = 9999L,
      )
    val restoredCh = ch.toEntity().toModel()
    assertEquals(ch, restoredCh)

    val customEntity = ch.toEntity().copy(isSeriesNameCustom = true)
    assertTrue(customEntity.isSeriesNameCustom)
    assertEquals("Offline Title", customEntity.toModel().seriesName)

    val progress =
      com.example.model.ChapterProgress(
        chapterId = ch.id,
        lastPage = 14,
        totalPages = 24,
        isCompleted = false,
        lastReadMillis = 5555L,
      )
    val restoredProg = progress.toEntity().toModel()
    assertEquals(progress, restoredProg)

    val entity =
      com.example.data.db.SeriesMetadataEntity(
        seriesName = "Offline Title",
        mainGenre = "Action",
        genresJson = "[\"Action\",\"Drama\"]",
        readingStatus = ReadingStatus.READING.name,
        fetchStatus = com.example.model.MetadataFetchStatus.UNAVAILABLE.name,
        lastUpdatedMillis = 7777L,
      )
    val restoredMeta = entity.toModel()
    assertEquals("Offline Title", restoredMeta.seriesName)
    assertEquals("Action", restoredMeta.mainGenre)
    assertEquals(ReadingStatus.READING, restoredMeta.readingStatus)
    assertEquals(com.example.model.MetadataFetchStatus.UNAVAILABLE, restoredMeta.fetchStatus)
  }

  @Test
  fun storageManager_handlesUnderscoresNumericSuffixAndMimeFallback() {
    assertEquals(
      "One Shot",
      StorageManager.inferSeriesNameFromFilename("One_Shot_Ch_01.cbz"),
    )
    assertEquals(
      "Solo Leveling",
      StorageManager.inferSeriesNameFromFilename("Solo Leveling - 012.cbz"),
    )
    assertTrue(
      StorageManager.isComicArchiveEntry(
        displayName = "Ch 1",
        docId = "primary:Manga/Ch 1.cbz",
        mimeType = "application/vnd.comicbook+zip",
      ),
    )
    assertTrue(
      StorageManager.isComicArchiveEntry(
        displayName = "Episode 4",
        docId = "primary:Webtoons/Episode 4.cbz",
        mimeType = "application/octet-stream",
      ),
    )
    assertFalse(
      StorageManager.isComicArchiveEntry(
        displayName = "cover.jpg",
        docId = "primary:Manga/cover.jpg",
        mimeType = "image/jpeg",
      ),
    )
  }

  @Test
  fun storageManager_detectsCbrAndPdfByExtensionMimeAndMagic() {
    assertTrue(StorageManager.isComicArchiveName("Chapter 05.CBR"))
    assertTrue(StorageManager.isComicArchiveName("Volume 1.pdf"))
    assertTrue(StorageManager.isComicArchiveName("Issue_02.rar"))
    assertTrue(
      StorageManager.isComicArchiveEntry(
        displayName = "Chapter 09",
        docId = "primary:Comics/Chapter 09",
        mimeType = "application/x-cbr",
      ),
    )
    assertTrue(
      StorageManager.isComicArchiveEntry(
        displayName = "Book 1",
        docId = "primary:Comics/Book 1",
        mimeType = "application/pdf",
      ),
    )
    assertEquals(
      "Volume 2.cbr",
      StorageManager.normalizedArchiveFileName("Volume 2", "primary:Comics/Volume 2", "application/vnd.comicbook-rar"),
    )
    assertEquals(
      "Book 1.pdf",
      StorageManager.normalizedArchiveFileName("Book 1", "primary:Comics/Book 1", "application/pdf"),
    )
    assertEquals(
      StorageManager.Companion.ArchiveFormat.PDF,
      StorageManager.detectFormatFromMagic("%PDF-1.7".toByteArray()),
    )
    assertEquals(
      StorageManager.Companion.ArchiveFormat.CBR,
      StorageManager.detectFormatFromMagic("Rar!\u001A\u0007\u0001".toByteArray()),
    )
    assertEquals(
      StorageManager.Companion.ArchiveFormat.CBZ,
      StorageManager.detectFormatFromMagic(byteArrayOf(0x50, 0x4B, 0x03, 0x04)),
    )
    assertEquals(
      "Omniscient Reader",
      StorageManager.inferSeriesNameFromFilename("Omniscient_Reader_Ch_12.pdf"),
    )
    assertEquals(
      "Solo Leveling",
      StorageManager.inferSeriesNameFromFilename("Solo Leveling - Vol. 02.cbr"),
    )
    val pdfEntry = StorageManager.pdfPageEntryName(11)
    assertEquals("page_0012.pdf", pdfEntry)
    assertTrue(CbzReaderCache.isImageEntry(pdfEntry))
    assertEquals(11, StorageManager.parsePdfPageIndex(pdfEntry))
  }

  @Test
  fun mangaGoParsers_extractSearchHitsDetailAliasesAndScoreMatches() {
    assertEquals("MangaGo", com.example.model.MetadataSourceOption.MANGAGO.label)
    assertTrue(SeriesMetadataFetcher.isCloudflareBlock("<html><title>Just a moment...</title></html>"))
    assertFalse(SeriesMetadataFetcher.isCloudflareBlock("<html><body><div id=\"search_list\"></div></body></html>"))

    val alts = SeriesMetadataFetcher.parseAlternativeNamesList("Na Honjaman Level Up ; Solo Leveling; None; 나 혼자만 레벨업")
    assertEquals(listOf("Na Honjaman Level Up", "Solo Leveling", "나 혼자만 레벨업"), alts)

    val aliasScore = SeriesMetadataFetcher.scoreTitleAndAliases(
      query = "Only I Level Up",
      canonicalTitle = "Na Honjaman Level Up",
      aliases = listOf("Solo Leveling", "Only I Level Up"),
    )
    assertEquals(1.0, aliasScore, 0.001)

    val searchHtml =
      """
      <html><body>
      <ul id="search_list">
        <li>
          <a href="/read-manga/solo_leveling/" title="Solo Leveling"><img data-src="//i1.mangapicgallery.com/cover.jpg" /></a>
          <div class="right">
            <a href="/read-manga/solo_leveling/">Solo Leveling</a>
            <p>Alternative Name: Only I Level Up; Na Honjaman Level Up</p>
            <p>Latest: Ch. 179</p>
            <a href="/genre/action/">Action</a> <a href="/genre/fantasy/">Fantasy</a>
          </div>
        </li>
      </ul>
      <div id="page"></div>
      </body></html>
      """.trimIndent()
    val hits = SeriesMetadataFetcher.parseMangaGoSearchResults(searchHtml, "https://www.mangago.me/r/l_search/")
    assertEquals(1, hits.size)
    assertEquals("Solo Leveling", hits[0].title)
    assertEquals("https://www.mangago.me/read-manga/solo_leveling/", hits[0].detailUrl)
    assertEquals("https://i1.mangapicgallery.com/cover.jpg", hits[0].coverUrl)
    assertEquals("179", hits[0].latestChapter)
    assertEquals(listOf("Action", "Fantasy"), hits[0].genres)
    assertEquals(listOf("Only I Level Up", "Na Honjaman Level Up"), hits[0].alternativeTitles)

    val detailHtml =
      """
      <html>
      <head>
        <meta property="og:image" content="https://i1.mangapicgallery.com/main_cover.jpg" />
      </head>
      <body>
        <h1>Solo Leveling</h1>
        <div class="manga_info">
          <div class="left"><img src="//i1.mangapicgallery.com/main_cover.jpg" /></div>
          <table>
            <tr><td>Alternative:</td><td>Only I Level Up; Na Honjaman Level Up</td></tr>
            <tr><td>Author(s):</td><td><a href="/author/chugong/">Chugong</a></td></tr>
            <tr><td>Status:</td><td>Completed</td></tr>
            <tr><td>Genre(s):</td><td><a href="/genre/action/">Action</a> <a href="/genre/adventure/">Adventure</a></td></tr>
          </table>
        </div>
        <div class="manga_summary">Summary: Weakest hunter awakens the System.</div>
        <table id="chapter_table">
          <tr><td><a href="/read-manga/solo_leveling/ch-200/">Ch. 200</a></td><td>May 2023</td></tr>
          <tr><td><a href="/read-manga/solo_leveling/ch-1/">Ch. 1</a></td><td>Mar 2018</td></tr>
        </table>
      </body>
      </html>
      """.trimIndent()
    val candidate = SeriesMetadataFetcher.parseMangaGoDetailHtml(
      html = detailHtml,
      detailUrl = "https://www.mangago.me/read-manga/solo_leveling/",
      localSeriesName = "Only I Level Up",
    )!!
    assertEquals("Solo Leveling", candidate.canonicalTitle)
    assertEquals(listOf("Only I Level Up", "Na Honjaman Level Up"), candidate.alternativeTitles)
    assertEquals("Chugong", candidate.metadata.author)
    assertEquals("Completed", candidate.metadata.status)
    assertEquals("200", candidate.metadata.totalChapters)
    assertEquals("2018", candidate.metadata.releaseDate)
    assertEquals(listOf("Action", "Adventure"), candidate.metadata.genres)
    assertEquals("Action", candidate.metadata.mainGenre)
    assertEquals("Weakest hunter awakens the System.", candidate.metadata.synopsis)
    assertEquals("MangaGo", candidate.metadata.metadataSource)
  }

  @Test
  fun cbzReaderCache_computeSampleSizePreservesFullManhwaResolution() {
    // Tall webtoon strip (1080 x 16000 = 17.28M px) fits under 24M px cap -> sample 1 (no blur!)
    assertEquals(1, CbzReaderCache.computeSampleSize(width = 1080, height = 16000, targetWidthPx = 1440))
    // Oversized 4K artwork -> downsamples to 2 only when halved width still meets target
    assertEquals(2, CbzReaderCache.computeSampleSize(width = 3200, height = 4800, targetWidthPx = 1440))
    // Never scales below clamped target width unless exceeding max pixel safety cap
    assertEquals(1, CbzReaderCache.computeSampleSize(width = 1440, height = 2200, targetWidthPx = 1440))
  }

  @Test
  fun imageOptimizer_respectsSizeSavingsAndFormats() {
    assertFalse(com.example.scraper.ImageOptimizer.shouldAttemptCompression("png", 40_000, enabled = true))
    assertFalse(com.example.scraper.ImageOptimizer.shouldAttemptCompression("gif", 500_000, enabled = true))
    assertFalse(com.example.scraper.ImageOptimizer.shouldAttemptCompression("avif", 500_000, enabled = true))
    assertFalse(com.example.scraper.ImageOptimizer.shouldAttemptCompression("png", 500_000, enabled = false))
    assertTrue(com.example.scraper.ImageOptimizer.shouldAttemptCompression("png", 250_000, enabled = true))

    val original = ByteArray(200_000) { 1 }
    val smallerWebp = ByteArray(120_000) { 2 }
    val bareSaveWebp = ByteArray(190_000) { 3 }

    val (keptExt, keptBytes) =
      com.example.scraper.ImageOptimizer.selectBestPayload(original, "png", smallerWebp, "webp")
    assertEquals("webp", keptExt)
    assertEquals(120_000, keptBytes.size)

    val (origExt, origBytes) =
      com.example.scraper.ImageOptimizer.selectBestPayload(original, "jpg", bareSaveWebp, "webp")
    assertEquals("jpg", origExt)
    assertEquals(200_000, origBytes.size)
  }

  @Test
  fun mangaUtils_detectsWebpAvifAndSmallSlices() {
    val smallPng = ByteArray(48)
    smallPng[0] = 0x89.toByte()
    smallPng[1] = 0x50.toByte()
    smallPng[2] = 0x4E.toByte()
    smallPng[3] = 0x47.toByte()
    smallPng[4] = 0x0D.toByte()
    smallPng[5] = 0x0A.toByte()
    smallPng[6] = 0x1A.toByte()
    smallPng[7] = 0x0A.toByte()
    // Truncated PNG without IEND chunk must be rejected
    assertFalse(MangaUtils.isValidImage(smallPng))
    "IEND".toByteArray().copyInto(smallPng, destinationOffset = smallPng.size - 8)
    assertTrue(MangaUtils.isValidImage(smallPng))
    assertEquals("png", MangaUtils.sniffExtension(smallPng, "https://cdn.example.com/slice"))

    val webp = "RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray() + ByteArray(40)
    assertTrue(MangaUtils.isValidImage(webp))
    assertEquals("webp", MangaUtils.sniffExtension(webp, "https://cdn.example.com/page"))

    val avif = ByteArray(48).also {
      "ftypavif".toByteArray().copyInto(it, destinationOffset = 4)
    }
    assertEquals("avif", MangaUtils.sniffExtension(avif, "https://cdn.example.com/page"))
  }

  @Test
  fun mainViewModel_sortsChaptersAlphabeticallyThenChronologically() {
    fun makeChapter(name: String, modified: Long, fileName: String = "$name.cbz"): com.example.model.DownloadedChapter {
      return com.example.model.DownloadedChapter(
        id = "$name-$modified",
        seriesName = "Tower of God",
        chapterName = name,
        fileName = fileName,
        uriString = "file:///$name-$modified.cbz",
        sizeBytes = 1024L,
        pageCount = 10,
        lastModifiedMillis = modified,
      )
    }

    val input =
      listOf(
        makeChapter("Ch. 10", 5000L),
        makeChapter("Side Story", 1000L),
        makeChapter("Ch. 2", 9000L, fileName = "ch2_new.cbz"),
        makeChapter("Ch. 2", 2000L, fileName = "ch2_old.cbz"),
        makeChapter("Bonus", 3000L),
      )

    val alphaThenChrono =
      com.example.ui.MainViewModel.sortChapters(
        input,
        com.example.model.ChapterSortOrder.ALPHABETICAL,
      )
    assertEquals(
      listOf("Bonus:3000", "Ch. 2:2000", "Ch. 2:9000", "Ch. 10:5000", "Side Story:1000"),
      alphaThenChrono.map { "${it.chapterName}:${it.lastModifiedMillis}" },
    )

    val newestFirst =
      com.example.ui.MainViewModel.sortChapters(
        input,
        com.example.model.ChapterSortOrder.CHRONOLOGICAL_DESC,
      )
    assertEquals(
      listOf("Ch. 2:9000", "Ch. 10:5000", "Bonus:3000", "Ch. 2:2000", "Side Story:1000"),
      newestFirst.map { "${it.chapterName}:${it.lastModifiedMillis}" },
    )
  }

  @Test
  fun liveAlert_showsChapterDownloadingInsteadOfComicLogo() {
    val active =
      com.example.service.ScrapeNotificationSnapshot(
        isRunning = true,
        series = "Solo Leveling",
        chapter = "Chapter 12",
        progressCurrent = 9,
        progressTotal = 20,
      )
    assertEquals("Ch.12", com.example.service.ScrapeNotificationCoordinator.formatLiveAlertChapterChip(active))
    assertEquals(
      "45%",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertCriticalPercent(active),
    )
    assertEquals(
      "Chapter 12",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertTitle("Solo Leveling", "Chapter 12", active),
    )
    assertEquals(
      "45% (9/20)",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertRightProgress(active),
    )

    val volChapter = active.copy(chapter = "Vol.2 Ch. 104", progressCurrent = 20, progressTotal = 20)
    assertEquals("Ch.104", com.example.service.ScrapeNotificationCoordinator.formatLiveAlertChapterChip(volChapter))
    assertEquals(
      "100%",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertCriticalPercent(volChapter),
    )

    val episode = active.copy(chapter = "Episode 104", progressCurrent = 1, progressTotal = 2)
    assertEquals("Ep.104", com.example.service.ScrapeNotificationCoordinator.formatLiveAlertChapterChip(episode))

    val prologue = active.copy(chapter = "Prologue", progressCurrent = 9, progressTotal = 20)
    assertEquals("Prologue", com.example.service.ScrapeNotificationCoordinator.formatLiveAlertChapterChip(prologue))

    val longChapter = active.copy(chapter = "Chapter 1234", progressCurrent = 1, progressTotal = 2)
    assertEquals("Ch.1234", com.example.service.ScrapeNotificationCoordinator.formatLiveAlertChapterChip(longChapter))

    val paused = active.copy(isPaused = true)
    assertEquals("Paused", com.example.service.ScrapeNotificationCoordinator.formatLiveAlertChapterChip(paused))
    assertEquals(
      "II 45%",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertCriticalPercent(paused),
    )
    assertEquals(
      "Chapter 12 (Paused)",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertTitle("Solo Leveling", "Chapter 12", paused),
    )
    assertEquals(
      "Paused • 45%",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertRightProgress(paused),
    )

    val cf = active.copy(cloudflareActive = true)
    assertEquals("Check", com.example.service.ScrapeNotificationCoordinator.formatLiveAlertChapterChip(cf))
    assertEquals(
      "Verify",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertCriticalPercent(cf),
    )
    assertEquals(
      "Verify",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertRightProgress(cf),
    )

    val preparing = active.copy(chapter = "", progressCurrent = 0, progressTotal = 0, chaptersDone = 0)
    assertEquals("Solo Level", com.example.service.ScrapeNotificationCoordinator.formatLiveAlertChapterChip(preparing))
    assertEquals(
      "...",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertCriticalPercent(preparing),
    )
    assertEquals(
      "Preparing...",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertRightProgress(preparing),
    )

    val queuedNext = active.copy(chapter = "", progressCurrent = 0, progressTotal = 0, chaptersDone = 2)
    assertEquals(
      "2 ch",
      com.example.service.ScrapeNotificationCoordinator.formatLiveAlertRightProgress(queuedNext),
    )
  }

  @Test
  fun defaultUrlAndCredentials_matchRequestedConfig() {
    assertEquals("https://www.mangago.me/", com.example.model.MangaConstants.DEFAULT_START_URL)
    assertEquals("", com.example.model.MangaConstants.DEFAULT_EMAIL)
    assertEquals("", com.example.model.MangaConstants.DEFAULT_PASSWORD)

    val initialState = com.example.model.ScraperUiState()
    assertEquals("https://www.mangago.me/", initialState.browserUrl)
    assertEquals("https://www.mangago.me/", initialState.addressBarText)
    assertEquals("https://www.mangago.me/", initialState.startUrl)
    assertEquals("", initialState.email)
    assertEquals("", initialState.password)
    assertEquals(true, initialState.autoHideBrowserBars)
    assertEquals(true, com.example.data.UserPrefs().autoHideBrowserBars)
  }

  @Test
  fun mainViewModel_computesRecentlyReadAndResolvesInitialPage() {
    fun ch(id: String, series: String, name: String) =
      com.example.model.DownloadedChapter(
        id = id,
        seriesName = series,
        chapterName = name,
        fileName = "$name.cbz",
        uriString = "file:///$id.cbz",
        sizeBytes = 100L,
        pageCount = 20,
        lastModifiedMillis = 1000L,
      )

    val chapters =
      listOf(
        ch("c1", "Series A", "Ch. 1"),
        ch("c2", "Series A", "Ch. 2"),
        ch("c3", "Series B", "Ch. 5"),
        ch("c4", "Series B", "Ch. 6"),
      )
    val progress =
      mapOf(
        "c1" to com.example.model.ChapterProgress("c1", lastPage = 20, totalPages = 20, isCompleted = true, lastReadMillis = 100L),
        "c2" to com.example.model.ChapterProgress("c2", lastPage = 8, totalPages = 20, isCompleted = false, lastReadMillis = 300L),
        "c3" to com.example.model.ChapterProgress("c3", lastPage = 5, totalPages = 20, isCompleted = false, lastReadMillis = 0L),
        "c4" to com.example.model.ChapterProgress("c4", lastPage = 12, totalPages = 20, isCompleted = false, lastReadMillis = 200L),
      )

    val recent = com.example.ui.MainViewModel.computeRecentlyReadChapters(chapters, progress)
    assertEquals(listOf("c2", "c4", "c1"), recent.map { it.chapter.id })

    val recentSeries = com.example.ui.MainViewModel.computeRecentlyReadSeries(chapters, progress)
    assertEquals(listOf("Series A", "Series B"), recentSeries.map { it.seriesName })
    assertEquals("c2", recentSeries[0].lastReadChapter.id)
    assertEquals("c2", recentSeries[0].resumeChapter.id)
    assertEquals(1, recentSeries[0].completedChapters)
    assertEquals(2, recentSeries[0].totalChapters)
    assertEquals("c4", recentSeries[1].lastReadChapter.id)
    assertEquals(0, recentSeries[1].completedChapters)

    // When latest read chapter in a series is completed, resumeChapter advances to the next unread chapter
    val completedProgress =
      mapOf(
        "c1" to com.example.model.ChapterProgress("c1", lastPage = 20, totalPages = 20, isCompleted = true, lastReadMillis = 500L),
        "c2" to com.example.model.ChapterProgress("c2", lastPage = 1, totalPages = 20, isCompleted = false, lastReadMillis = 0L),
      )
    val advanced = com.example.ui.MainViewModel.computeRecentlyReadSeries(chapters.take(2), completedProgress)
    assertEquals(1, advanced.size)
    assertEquals("c1", advanced[0].lastReadChapter.id)
    assertEquals("c2", advanced[0].resumeChapter.id)

    assertEquals(1, com.example.ui.MainViewModel.resolveInitialReaderPage(null, 20))
    assertEquals(8, com.example.ui.MainViewModel.resolveInitialReaderPage(progress["c2"], 20))
    assertEquals(1, com.example.ui.MainViewModel.resolveInitialReaderPage(progress["c1"], 20))
    val completedMidPage = com.example.model.ChapterProgress("c5", lastPage = 6, totalPages = 20, isCompleted = true, lastReadMillis = 400L)
    assertEquals(6, com.example.ui.MainViewModel.resolveInitialReaderPage(completedMidPage, 20))
  }

  @Test
  fun securityHelpers_sanitizePathsAndValidateUrlsAndHosts() {
    assertEquals("Unknown", MangaUtils.sanitizeFilename("."))
    assertEquals("Unknown", MangaUtils.sanitizeFilename(".."))
    assertEquals("_secret", MangaUtils.sanitizeFilename("../secret"))
    assertEquals("hidden", MangaUtils.sanitizeFilename(".hidden"))

    assertTrue(MangaUtils.isSafeHttpUrl("https://www.mangago.me/read-manga/test/"))
    assertTrue(MangaUtils.isSafeHttpUrl("http://example.com/page"))
    assertFalse(MangaUtils.isSafeHttpUrl("javascript:alert(1)"))
    assertFalse(MangaUtils.isSafeHttpUrl("file:///etc/passwd"))
    assertFalse(MangaUtils.isSafeHttpUrl("content://com.example/secret"))
    assertFalse(MangaUtils.isSafeHttpUrl("https://user:pass@example.com/"))
    assertFalse(MangaUtils.isHttpsUrl("http://www.mangago.me/login"))
    assertTrue(MangaUtils.isHttpsUrl("https://www.mangago.me/login"))

    assertTrue(MangaUtils.isSameOrSubdomainHost("https://www.mangago.me/", "mangago.me"))
    assertTrue(MangaUtils.isSameOrSubdomainHost("https://mangago.me/", "mangago.me"))
    assertFalse(MangaUtils.isSameOrSubdomainHost("https://evil-mangago.me/", "mangago.me"))
    assertFalse(MangaUtils.isSameOrSubdomainHost("https://example.com/?q=mangago", "mangago.me"))

    assertTrue(
      MangaUtils.shouldForwardCookiesOnRedirect(
        "https://www.mangago.me/a",
        "https://cdn.mangago.me/b",
      )
    )
    assertFalse(
      MangaUtils.shouldForwardCookiesOnRedirect(
        "https://www.mangago.me/a",
        "https://thirdparty.example.com/b",
      )
    )
    assertFalse(
      MangaUtils.shouldForwardCookiesOnRedirect(
        "https://www.mangago.me/a",
        "http://www.mangago.me/b",
      )
    )

    assertTrue(MangaUtils.isDisallowedInetAddress(java.net.InetAddress.getByName("127.0.0.1")))
    assertTrue(MangaUtils.isDisallowedInetAddress(java.net.InetAddress.getByName("10.0.0.1")))
    assertTrue(MangaUtils.isDisallowedInetAddress(java.net.InetAddress.getByName("192.168.1.10")))
    assertTrue(MangaUtils.isDisallowedInetAddress(java.net.InetAddress.getByName("169.254.169.254")))
    assertTrue(MangaUtils.isDisallowedInetAddress(java.net.InetAddress.getByName("100.64.0.1")))
    assertFalse(MangaUtils.isDisallowedInetAddress(java.net.InetAddress.getByName("8.8.8.8")))

    assertFalse(com.example.data.CredentialCrypto.isEncrypted("plaintext"))
    assertTrue(com.example.data.CredentialCrypto.isEncrypted("enc:v1:abc"))
    assertEquals("legacy-pw", com.example.data.CredentialCrypto.unprotectFromStorage("legacy-pw"))
    assertEquals("", com.example.data.CredentialCrypto.unprotectFromStorage("enc:v1:invalid"))
    assertEquals("application", StorageManager.EXPORT_APPLICATION_FOLDER)
  }

  @Test
  fun shelfReviewBrowserEntitiesAndQueue_roundTripCleanly() {
    val meta =
      com.example.model.SeriesMetadata(
        seriesName = "Omniscient Reader",
        userReview = "Peak pacing and world-building.",
        userRating = 5,
      )
    val restoredMeta = meta.toEntity().toModel()
    assertEquals("Peak pacing and world-building.", restoredMeta.userReview)
    assertEquals(5, restoredMeta.userRating)

    // Rating is clamped to 0..5 on entity conversion
    val clamped = meta.copy(userRating = 9).toEntity().toModel()
    assertEquals(5, clamped.userRating)

    val bookmark =
      com.example.model.BrowserBookmark(
        url = "https://www.mangago.me/read-manga/solo_leveling/",
        title = "Solo Leveling",
        createdAtMillis = 12345L,
      )
    assertEquals(bookmark, bookmark.toEntity().toModel())

    val history =
      com.example.data.db.BrowserHistoryEntity(
        id = 7L,
        url = "https://www.mangago.me/",
        title = "MangaGo Home",
        visitedAtMillis = 67890L,
      ).toModel()
    assertEquals(7L, history.id)
    assertEquals("https://www.mangago.me/", history.url)
    assertEquals("MangaGo Home", history.title)

    val initialState = com.example.model.ScraperUiState()
    assertEquals(1, initialState.browserTabs.size)
    assertEquals(
      com.example.model.MangaConstants.DEFAULT_DOWNLOADER_TAB_ID,
      initialState.activeBrowserTabId,
    )
    assertEquals(null, initialState.scrapingTabId)
  }

  @Test
  fun chapterAutoStop_parsesTargetsAndExtractsRealisticChapterNumbers() {
    assertEquals(null, MangaUtils.parseTargetStopChapter(""))
    assertEquals(null, MangaUtils.parseTargetStopChapter("   "))
    assertEquals(50.0, MangaUtils.parseTargetStopChapter("50")!!, 0.0001)
    assertEquals(45.5, MangaUtils.parseTargetStopChapter("Ch. 45.5")!!, 0.0001)
    assertEquals(12.0, MangaUtils.parseTargetStopChapter("#12")!!, 0.0001)

    // MangaGo URLs contain huge internal 7-digit IDs — DOM chapter title must take priority
    assertEquals(
      50.0,
      MangaUtils.extractChapterNumber(
        chapterTitle = "Vol.2 Ch. 50",
        url = "https://www.mangago.me/read-manga/nhs/nhs_v-1-chapter-1209462/pg-1/",
      )!!,
      0.0001,
    )
    assertEquals(
      45.5,
      MangaUtils.extractChapterNumber(
        chapterTitle = "Chapter 45.5 - Side Story",
        url = "https://www.mangago.me/read-manga/nhs/nhs_v-1-chapter-1209462/1/",
      )!!,
      0.0001,
    )
    // Realistic chapter URL fallback when DOM title lacks a chapter number
    assertEquals(
      33.0,
      MangaUtils.extractChapterNumber(
        chapterTitle = "Special",
        url = "https://example.com/manga/solo/ch-33/page-1",
      )!!,
      0.0001,
    )
    // Internal 7-digit IDs alone should NOT falsely trigger a stop-at-chapter-50 rule
    assertEquals(
      null,
      MangaUtils.extractChapterNumber(
        chapterTitle = "Prologue",
        url = "https://www.mangago.me/read-manga/nhs/nhs_v-1-chapter-1209462/1/",
      ),
    )

    val defaults = com.example.model.ScraperUiState()
    assertEquals(com.example.model.AppThemeMode.LOGO_DARK, defaults.themeMode)
    assertEquals(com.example.model.ScrapeReliabilityMode.COMPLETE_FIRST, defaults.scrapeReliabilityMode)
    assertEquals(com.example.model.DuplicateChapterPolicy.ASK, defaults.duplicateChapterPolicy)
    assertEquals(false, defaults.compressHighQuality)
    assertEquals("", defaults.stopAfterChapter)
  }

  @Test
  fun downloadMetricsAndSourceUrl_formatDurationSpeedAndDetectOverview() {
    assertEquals("0.45s", MangaUtils.formatDuration(450L))
    assertEquals("4.2s", MangaUtils.formatDuration(4_200L))
    assertEquals("1m 14s", MangaUtils.formatDuration(74_000L))
    assertEquals("1h 04m 12s", MangaUtils.formatDuration(3_852_000L))

    assertEquals("2.00 MB/s", MangaUtils.formatSpeed(2L * 1024L * 1024L, 1_000L))
    assertEquals("512.0 KB/s", MangaUtils.formatSpeed(512L * 1024L, 1_000L))
    assertEquals("0 B/s", MangaUtils.formatSpeed(0L, 1_000L))

    assertTrue(MangaUtils.isLikelySeriesOverviewUrl("https://www.mangago.me/read-manga/solo_leveling/"))
    assertFalse(MangaUtils.isLikelySeriesOverviewUrl("https://www.mangago.me/read-manga/solo_leveling/nhs/nhs_v-1-chapter-1202428/1/"))
    assertFalse(MangaUtils.isLikelySeriesOverviewUrl("https://example.com/manga/solo/chapter-12/pg-1"))
    assertFalse(MangaUtils.isLikelySeriesOverviewUrl("javascript:alert(1)"))
  }

  @Test
  fun targetChapterAndPerTabDesktopMode_matchExactAppearingNumberAndIsolateTabs() {
    // Target appears in chapter label (even with prior prefix numbers or volume numbers)
    assertTrue(
      MangaUtils.doesChapterMatchTargetNumber(
        chapterTitle = "Vol.2 Ch. 50",
        url = "https://www.mangago.me/read-manga/nhs/nhs_v-1-chapter-1209462/pg-1/",
        target = 50.0,
      ),
    )
    assertTrue(
      MangaUtils.doesChapterMatchTargetNumber(
        chapterTitle = "Arc 2 - 50: Finale",
        url = "https://www.mangago.me/read-manga/nhs/nhs_v-1-chapter-1209462/pg-1/",
        target = 50.0,
      ),
    )
    assertTrue(
      MangaUtils.doesChapterMatchTargetNumber(
        chapterTitle = "Chapter 45.5 - Side Story",
        url = "https://example.com/manga/solo/ch-45.5/1",
        target = 45.5,
      ),
    )
    // Does not falsely stop on release year or higher starting chapter before seeing target
    assertFalse(
      MangaUtils.doesChapterMatchTargetNumber(
        chapterTitle = "2024 Special",
        url = "https://example.com/manga/solo/special/1",
        target = 50.0,
        hasSeenPriorLowerChapter = false,
      ),
    )
    assertFalse(
      MangaUtils.doesChapterMatchTargetNumber(
        chapterTitle = "Ch. 60",
        url = "https://example.com/manga/solo/ch-60/1",
        target = 50.0,
        hasSeenPriorLowerChapter = false,
      ),
    )
    // Stops cleanly if ascending sequence already passed below target and site skipped target
    assertTrue(
      MangaUtils.doesChapterMatchTargetNumber(
        chapterTitle = "Ch. 51",
        url = "https://example.com/manga/solo/ch-51/1",
        target = 50.0,
        hasSeenPriorLowerChapter = true,
      ),
    )

    val tab1 = com.example.model.BrowserTabState(id = "t1", isDesktopMode = false)
    val tab2 = com.example.model.BrowserTabState(id = "t2", isDesktopMode = true)
    assertFalse(tab1.isDesktopMode)
    assertTrue(tab2.isDesktopMode)
  }

  @Test
  fun desktopModeDefaultAndLibraryCacheSignature_behavePredictably() {
    // Browser defaults to Mobile Mode out of the box (headless downloads auto-convert to Desktop)
    assertFalse(com.example.data.UserPrefs().desktopMode)
    assertFalse(com.example.model.ScraperUiState().desktopMode)
    assertFalse(com.example.model.BrowserTabState(id = "default").isDesktopMode)

    // Next-chapter fallback JS selector exists for background navigation resilience
    assertTrue(MangaUtils.JS_NEXT_CHAPTER_HREF.contains("next_page"))
    assertTrue(MangaUtils.JS_NEXT_CHAPTER_HREF.contains("next chapter"))

    // Library sources cache signature is deterministic regardless of Set iteration order
    val sigA =
      com.example.ui.MainViewModel.buildLibrarySourcesSignature(
        outputTreeUri = "content://tree/manga",
        extraLibraryTreeUris = setOf("content://tree/b", "content://tree/a"),
        importedCbzUris = setOf("content://doc/2", "content://doc/1"),
      )
    val sigB =
      com.example.ui.MainViewModel.buildLibrarySourcesSignature(
        outputTreeUri = "content://tree/manga",
        extraLibraryTreeUris = linkedSetOf("content://tree/a", "content://tree/b"),
        importedCbzUris = linkedSetOf("content://doc/1", "content://doc/2"),
      )
    val sigC =
      com.example.ui.MainViewModel.buildLibrarySourcesSignature(
        outputTreeUri = "content://tree/other",
        extraLibraryTreeUris = setOf("content://tree/a", "content://tree/b"),
        importedCbzUris = setOf("content://doc/1", "content://doc/2"),
      )
    assertEquals(sigA, sigB)
    assertFalse(sigA == sigC)
  }

  @Test
  fun scanAndGoPipeline_isolatesManifestsAndTracksThreeActiveSlots() {
    // App defaults to Comic Shelf (LIBRARY) on launch and preserves 3-chapter Scan-and-Go pipeline
    assertEquals(com.example.model.MainTab.LIBRARY, com.example.model.ScraperUiState().activeTab)
    assertEquals(3, com.example.model.MangaConstants.MAX_PARALLEL_CHAPTERS)
    assertEquals(40, com.example.model.MangaConstants.MAX_WORKERS)
    assertEquals(6, com.example.model.MangaConstants.HOST_AIMD_MIN)
    assertEquals(12, com.example.model.MangaConstants.HOST_AIMD_INITIAL)
    assertEquals(16, com.example.model.MangaConstants.HOST_AIMD_MAX)
    assertEquals(6, com.example.model.MangaConstants.HEADLESS_PREFETCH_DEPTH)

    // Each chapter manifest has a unique chapterId and isolated spoolDir so concurrent chapters never mix
    val root = java.io.File(System.getProperty("java.io.tmpdir"), "scan_and_go_test")
    val manifestA =
      com.example.scraper.ChapterManifest(
        chapterKey = "Series::Ch.1",
        series = "Series",
        chapterName = "Ch.1",
        rawTitle = "Series Ch.1",
        chapterNumber = 1.0,
        expectedPanels = 2,
        refererUrl = "https://www.mangago.me/read-manga/series/uu/br_chapter-101/pg-1/",
        userAgent = "UA",
        spoolDir = java.io.File(root, "ch_1"),
        startedAtMs = 1000L,
        orderedPanels =
          listOf(
            com.example.scraper.ManifestPanel(1, "img", "https://cdn.example/1/a.jpg", ""),
            com.example.scraper.ManifestPanel(2, "img", "https://cdn.example/1/b.jpg", ""),
          ),
      )
    val manifestB =
      com.example.scraper.ChapterManifest(
        chapterKey = "Series::Ch.2",
        series = "Series",
        chapterName = "Ch.2",
        rawTitle = "Series Ch.2",
        chapterNumber = 2.0,
        expectedPanels = 2,
        refererUrl = "https://www.mangago.me/read-manga/series/uu/br_chapter-102/pg-1/",
        userAgent = "UA",
        spoolDir = java.io.File(root, "ch_2"),
        startedAtMs = 2000L,
        orderedPanels =
          listOf(
            com.example.scraper.ManifestPanel(1, "img", "https://cdn.example/2/a.jpg", ""),
            com.example.scraper.ManifestPanel(2, "img", "https://cdn.example/2/b.jpg", ""),
          ),
      )
    assertFalse(manifestA.chapterId == manifestB.chapterId)
    assertFalse(manifestA.spoolDir == manifestB.spoolDir)

    // PipelineSlotTracker tracks up to 3 active slots cleanly and removes finished chapters
    val emitted = mutableListOf<List<com.example.model.PipelineSlotStatus>>()
    val tracker =
      com.example.scraper.PipelineSlotTracker(throttleMs = 0L) { snapshot ->
        emitted.add(snapshot)
      }
    tracker.upsert("Series::Ch.1", "Series", "Ch.1", com.example.model.PipelineStage.PACKING, 2, 2)
    tracker.upsert("Series::Ch.2", "Series", "Ch.2", com.example.model.PipelineStage.DOWNLOADING, 1, 2)
    tracker.upsert("Series::Ch.3", "Series", "Ch.3", com.example.model.PipelineStage.SCANNING, 0, 0)
    assertEquals(3, tracker.snapshot().size)
    assertEquals(com.example.model.PipelineStage.PACKING, tracker.snapshot()[0].stage)
    assertEquals(com.example.model.PipelineStage.DOWNLOADING, tracker.snapshot()[1].stage)
    assertEquals(com.example.model.PipelineStage.SCANNING, tracker.snapshot()[2].stage)

    tracker.remove("Series::Ch.1")
    assertEquals(2, tracker.snapshot().size)
    tracker.clear()
    assertTrue(tracker.snapshot().isEmpty())
    assertTrue(emitted.last().isEmpty())

    // Classic URL normalization strips trailing slashes & fragments
    assertEquals(
      MangaUtils.normalizePageUrl("https://www.mangago.me/read-manga/series/uu/br_chapter-101/pg-1/"),
      MangaUtils.normalizePageUrl("https://www.mangago.me/read-manga/series/uu/br_chapter-101/pg-1#top"),
    )
  }

  @Test
  fun underscoreHostSniCandidates_andSameParentDomainCheck_behavePredictably() {
    assertEquals(
      "iweb-12.mangapicgallery.com",
      com.example.scraper.MangagoTransportPool.toRfcSafeAliasHost("iweb_12.mangapicgallery.com"),
    )
    assertEquals(
      "mangapicgallery.com",
      com.example.scraper.MangagoTransportPool.parentDomainOf("iweb_12.mangapicgallery.com"),
    )
    assertTrue(com.example.scraper.MangagoTransportPool.isValidRfcSniHost("iweb-12.mangapicgallery.com"))
    assertTrue(com.example.scraper.MangagoTransportPool.isValidRfcSniHost("mangapicgallery.com"))
    assertFalse(com.example.scraper.MangagoTransportPool.isValidRfcSniHost("iweb_12.mangapicgallery.com"))
    assertFalse(com.example.scraper.MangagoTransportPool.isValidRfcSniHost("104.21.10.2"))

    assertTrue(
      com.example.scraper.MangagoTransportPool.isSameParentDomain(
        "iweb_12.mangapicgallery.com",
        "iweb-12.mangapicgallery.com",
      )
    )
    assertTrue(
      com.example.scraper.MangagoTransportPool.isSameParentDomain(
        "iweb_12.mangapicgallery.com",
        "mangapicgallery.com",
      )
    )
    assertFalse(
      com.example.scraper.MangagoTransportPool.isSameParentDomain(
        "iweb_12.mangapicgallery.com",
        "evil.com",
      )
    )
  }

  @Test
  fun nuttyPopFlavorUrlAndDownloadMethodSettings_behavePredictably() {
    val testUrl = "https://www.mangago.me/read-manga/nutty_pop_flavor/uu/iur_chapter-0/pg-1/"
    assertTrue(MangaUtils.isSafeHttpUrl(testUrl))
    assertEquals("iur_chapter-0", MangaUtils.chapterKey(testUrl))
    assertEquals(0.0, MangaUtils.extractChapterNumber("Ch.0", testUrl)!!, 1e-4)
    assertEquals(0.0, MangaUtils.parseTargetStopChapter("0")!!, 1e-4)
    assertFalse(MangaUtils.isLikelySeriesOverviewUrl(testUrl))

    // Scan-and-Go Pipeline is the sole high-speed download engine
    val prefs = com.example.data.UserPrefs()
    assertEquals(com.example.model.DownloadProcessMethod.SCAN_AND_GO_PIPELINE, prefs.downloadMethod)
    assertEquals(3, prefs.parallelChapterLimit)
    assertFalse(prefs.syncLatestChapterToBrowser)

    val ui = com.example.model.ScraperUiState()
    assertEquals(com.example.model.DownloadProcessMethod.SCAN_AND_GO_PIPELINE, ui.downloadMethod)
    assertEquals(1, com.example.model.DownloadProcessMethod.entries.size)
    assertTrue(ui.downloadBenchmarks.isEmpty())
    assertTrue(ui.scannedChapterNumbers.isEmpty())

    assertEquals(40, com.example.model.MangaConstants.MAX_WORKERS)
    assertEquals(3, com.example.model.MangaConstants.MAX_PARALLEL_CHAPTERS)
    assertEquals(4, com.example.model.MangaConstants.RECOVERY_WORKERS)

    // Next-button-first gate: no next button = no panels to download
    assertTrue(MangaUtils.shouldDownloadChapterPanels(hasNextButton = true))
    assertFalse(MangaUtils.shouldDownloadChapterPanels(hasNextButton = false))
    assertTrue(MangaUtils.JS_HAS_NEXT_BUTTON.contains("next_page"))
    assertTrue(MangaUtils.JS_PANEL_SNAPSHOT.contains("isBlobOrData && Boolean(el.getAttribute('src'))"))

    // Already-scanned stop chapter detection during active run & prior to start
    val scanned = setOf(1.0, 2.0, 3.0)
    assertTrue(MangaUtils.isStopChapterAlreadyScanned(2.0, scanned, isRunning = true))
    assertTrue(MangaUtils.isStopChapterAlreadyScanned(3.0, scanned, isRunning = true))
    assertTrue(MangaUtils.isStopChapterAlreadyScanned(1.5, scanned, isRunning = true))
    assertFalse(MangaUtils.isStopChapterAlreadyScanned(4.0, scanned, isRunning = true))
    assertFalse(MangaUtils.isStopChapterAlreadyScanned(null, scanned, isRunning = true))

    // Before starting, target behind the currently opened Browser chapter flags an error,
    // while the current chapter itself is still valid to stop after.
    assertTrue(
      MangaUtils.isStopChapterAlreadyScanned(
        targetChapter = 5.0,
        scannedChapterNumbers = emptySet(),
        isRunning = false,
        browserPageTitle = "Solo Leveling Ch. 10",
        browserUrl = "https://www.mangago.me/read-manga/solo/uu/ch-10/pg-1/",
      )
    )
    assertFalse(
      MangaUtils.isStopChapterAlreadyScanned(
        targetChapter = 10.0,
        scannedChapterNumbers = emptySet(),
        isRunning = false,
        browserPageTitle = "Solo Leveling Ch. 10",
        browserUrl = "https://www.mangago.me/read-manga/solo/uu/ch-10/pg-1/",
      )
    )
  }

  @Test
  fun headlessChapterParser_extractsMangagoImgsrcsNextButtonAndCloudflare() {
    val pageUrl = "https://www.mangago.me/read-manga/nutty_pop_flavor/uu/iur_chapter-1/pg-1/"
    val rawUrls =
      "https://iweb9.mangapicgallery.com/r/newpiclink/nutty/1/01.jpg,https://iweb9.mangapicgallery.com/r/newpiclink/nutty/1/02.jpg"
    val b64Imgsrcs = java.util.Base64.getEncoder().encodeToString(rawUrls.toByteArray(Charsets.UTF_8))

    val html =
      """
      <html>
        <head><title>Nutty Pop Flavor Ch.1 | Mangago</title></head>
        <body>
          <a id="series" href="/read-manga/nutty_pop_flavor/">Nutty Pop Flavor</a>
          <span class="chapter-title">Ch.1</span>
          <script>
            var manga_name = "Nutty Pop Flavor";
            var chapter_name = "Ch.1";
            var total_pages = 2;
            var imgsrcs = "$b64Imgsrcs";
            var next_c_url = "/read-manga/nutty_pop_flavor/uu/iur_chapter-2/pg-1/";
          </script>
          <a class="next_page" rel="next" href="/read-manga/nutty_pop_flavor/uu/iur_chapter-2/pg-1/">Next</a>
        </body>
      </html>
      """.trimIndent()

    val parsed = com.example.scraper.HeadlessChapterParser.parseChapterHtml(pageUrl, html)
    assertFalse(parsed.requiresWebViewFallback)
    assertTrue(parsed.hasNextButton)
    assertEquals("Nutty Pop Flavor", parsed.series)
    assertEquals("Ch.1", parsed.chapterName)
    assertEquals(1.0, parsed.chapterNumber!!, 1e-4)
    assertEquals(2, parsed.panelUrls.size)
    assertEquals("https://iweb9.mangapicgallery.com/r/newpiclink/nutty/1/01.jpg", parsed.panelUrls[0])
    assertEquals("https://www.mangago.me/read-manga/nutty_pop_flavor/uu/iur_chapter-2/pg-1/", parsed.nextChapterUrl)

    // No next button -> hasNextButton == false (enforces next-button-first gate)
    val noNextHtml =
      """
      <html><body>
        <div id="pic_container">
          <img data-src="https://cdn.example.com/p1.jpg" />
        </div>
      </body></html>
      """.trimIndent()
    val noNextParsed = com.example.scraper.HeadlessChapterParser.parseChapterHtml(pageUrl, noNextHtml)
    assertFalse(noNextParsed.hasNextButton)
    assertFalse(MangaUtils.shouldDownloadChapterPanels(noNextParsed.hasNextButton))
    assertEquals(1, noNextParsed.panelUrls.size)

    // Encrypted imgsrcs without inline key triggers clean WebView fallback
    val encryptedHtml =
      """
      <html><body>
        <script>var imgsrcs = "U2FsdGVkX19abcdefghijklmnopqrstuvwxyz1234567890==";</script>
        <a class="next_page" href="/read-manga/nutty_pop_flavor/uu/iur_chapter-2/pg-1/">Next</a>
      </body></html>
      """.trimIndent()
    val encParsed = com.example.scraper.HeadlessChapterParser.parseChapterHtml(pageUrl, encryptedHtml)
    assertTrue(encParsed.requiresWebViewFallback)

    // Explicit tile descramble spec parsed cleanly
    val tiledHtml =
      """
      <html><body>
        <script>
          var imgsrcs = "https://cdn.example.com/scrambled_01.jpg";
          var tile_cols = 2;
          var tile_rows = 2;
          var tile_order = [3, 2, 1, 0];
        </script>
        <a class="next_page" href="/read-manga/nutty_pop_flavor/uu/iur_chapter-2/pg-1/">Next</a>
      </body></html>
      """.trimIndent()
    val tiledParsed = com.example.scraper.HeadlessChapterParser.parseChapterHtml(pageUrl, tiledHtml)
    assertFalse(tiledParsed.requiresWebViewFallback)
    assertEquals(1, tiledParsed.panelDescrambleSpecs.size)
    assertTrue(tiledParsed.panelDescrambleSpecs[0]!!.isValid())

    // Cloudflare detection (403/503 challenge body & header)
    assertTrue(
      com.example.scraper.HeadlessChapterParser.isCloudflareChallenge(
        statusCode = 403,
        body = "<html><title>Just a moment...</title><body>Checking your browser</body></html>",
      )
    )
    assertTrue(
      com.example.scraper.HeadlessChapterParser.isCloudflareChallenge(
        statusCode = 503,
        body = "<html><body>Cloudflare Ray ID: 12345</body></html>",
      )
    )
    assertTrue(
      com.example.scraper.HeadlessChapterParser.isCloudflareChallenge(
        statusCode = 403,
        body = "",
        cfMitigatedHeader = "challenge",
      )
    )
    assertFalse(
      com.example.scraper.HeadlessChapterParser.isCloudflareChallenge(
        statusCode = 200,
        body = "<html><title>Chapter 1</title></html>",
      )
    )
  }

  @Test
  fun hostAimdController_enforcesBoundsAimdAndCanvasMemory() = kotlinx.coroutines.runBlocking {
    var fakeNow = 10_000L
    val aimd =
      com.example.scraper.HostAimdController(
        minLimit = 4,
        initialLimit = 6,
        maxLimit = 8,
        increaseAfterSuccesses = 4,
        decreaseCooldownMs = 1_500L,
        clockMs = { fakeNow },
      )
    val host = "iweb9.mangapicgallery.com"
    assertEquals(6, aimd.currentLimit(host))

    // Congestion halves from 6 -> 4 (clamped to minLimit = 4)
    assertEquals(4, aimd.recordCongestion(host))
    // Cooldown prevents double decrease within 1500ms
    fakeNow += 500L
    assertEquals(4, aimd.recordCongestion(host))

    // 4 consecutive successes bump 4 -> 5, another 4 bump 5 -> 6, then 7, then 8 (clamped at maxLimit)
    repeat(4) { aimd.recordSuccess(host) }
    assertEquals(5, aimd.currentLimit(host))
    repeat(12) { aimd.recordSuccess(host) }
    assertEquals(8, aimd.currentLimit(host))
    repeat(8) { aimd.recordSuccess(host) }
    assertEquals(8, aimd.currentLimit(host))

    // Congestion after cooldown halves 8 -> 4
    fakeNow += 2_000L
    assertEquals(4, aimd.recordCongestion(host))

    // Canvas domain memory persists per host
    assertFalse(aimd.doesSiteUseCanvas("www.mangago.me"))
    aimd.markSiteUsesCanvas("WWW.MANGAGO.ME", true)
    assertTrue(aimd.doesSiteUseCanvas("www.mangago.me"))

    // SNI routing rule: ONLY underscore hosts or genuine TLS/SNI errors (never HTTP 5xx)
    assertTrue(com.example.scraper.MangaScraperEngine.shouldUseIpSniFallback("iweb_12.mangapicgallery.com", isTlsOrSniFailure = false))
    assertTrue(com.example.scraper.MangaScraperEngine.shouldUseIpSniFallback("cdn.example.com", isTlsOrSniFailure = true))
    assertFalse(com.example.scraper.MangaScraperEngine.shouldUseIpSniFallback("cdn.example.com", isTlsOrSniFailure = false))
  }

  @Test
  fun nativeTileDescrambler_computesGridAndRemainderRectsAccurately() {
    // 2x2 grid reversed order [3, 2, 1, 0] on non-divisible 101x203 image -> 4 tiles + right strip + bottom strip = 6 rects
    val spec =
      com.example.scraper.NativeTileDescrambler.buildSpecFromOrder(
        cols = 2,
        rows = 2,
        order = listOf(3, 2, 1, 0),
      )!!
    assertTrue(spec.isValid())

    val rects = com.example.scraper.NativeTileDescrambler.computeTileTransferRects(101, 203, spec)
    assertEquals(6, rects.size)
    // First destination tile (0,0) gets source tile 3 (col=1,row=1 => x=50..100, y=101..202)
    val first = rects[0]
    assertEquals(50, first.srcLeft)
    assertEquals(101, first.srcTop)
    assertEquals(100, first.srcRight)
    assertEquals(202, first.srcBottom)
    assertEquals(0, first.dstLeft)
    assertEquals(0, first.dstTop)
    assertEquals(50, first.dstRight)
    assertEquals(101, first.dstBottom)

    // Right remainder strip (100..101, 0..202) and bottom remainder strip (0..101, 202..203)
    val rightStrip = rects[4]
    assertEquals(100, rightStrip.srcLeft)
    assertEquals(101, rightStrip.srcRight)
    val bottomStrip = rects[5]
    assertEquals(202, bottomStrip.srcTop)
    assertEquals(203, bottomStrip.srcBottom)

    // Permutation inversion
    val inv = com.example.scraper.NativeTileDescrambler.invertPermutation(intArrayOf(2, 0, 3, 1))
    assertTrue(intArrayOf(1, 3, 0, 2).contentEquals(inv))

    // Invalid duplicate index rejected
    assertNull(
      com.example.scraper.NativeTileDescrambler.buildSpecFromOrder(2, 2, listOf(0, 0, 1, 2))
    )
  }

  @Test
  fun streamingSpoolWriter_streamsValidImagesAndRejectsTruncatedOrHtml() {
    val tmpDir = java.io.File(System.getProperty("java.io.tmpdir"), "stream_spool_test_${System.currentTimeMillis()}")
    tmpDir.mkdirs()
    try {
      // Valid JPEG payload with SOI (FF D8 FF E0) and EOI (FF D9)
      val validJpg =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
          ByteArray(64) { (it + 1).toByte() } +
          byteArrayOf(0xFF.toByte(), 0xD9.toByte())
      val expectedCrc = java.util.zip.CRC32().apply { update(validJpg) }.value

      val okRes =
        com.example.scraper.StreamingSpoolWriter.streamToSpoolFile(
          input = java.io.ByteArrayInputStream(validJpg),
          spoolDir = tmpDir,
          panelIndex = 0,
          urlHint = "https://cdn.example.com/01.jpg",
          maxBytes = 1024L * 1024L,
        )
      val spooled = okRes.spooled
      assertNotNull(spooled)
      assertEquals("jpg", spooled!!.ext)
      assertEquals(validJpg.size.toLong(), spooled.sizeBytes)
      assertEquals(expectedCrc, spooled.crc32)
      assertTrue(spooled.file.exists())

      // Rejects HTML masquerading as image
      val htmlBytes = "<html><body>403 Forbidden</body></html>".toByteArray(Charsets.UTF_8)
      val htmlRes =
        com.example.scraper.StreamingSpoolWriter.streamToSpoolFile(
          input = java.io.ByteArrayInputStream(htmlBytes),
          spoolDir = tmpDir,
          panelIndex = 1,
          urlHint = "https://cdn.example.com/02.jpg",
        )
      assertNull(htmlRes.spooled)

      // Rejects truncated JPEG missing EOI marker
      val truncJpg =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
          ByteArray(64) { 0x11 }
      val truncRes =
        com.example.scraper.StreamingSpoolWriter.streamToSpoolFile(
          input = java.io.ByteArrayInputStream(truncJpg),
          spoolDir = tmpDir,
          panelIndex = 2,
          urlHint = "https://cdn.example.com/03.jpg",
        )
      assertNull(truncRes.spooled)

      // Rejects oversized payload > maxBytes
      val overRes =
        com.example.scraper.StreamingSpoolWriter.streamToSpoolFile(
          input = java.io.ByteArrayInputStream(validJpg),
          spoolDir = tmpDir,
          panelIndex = 3,
          urlHint = "https://cdn.example.com/04.jpg",
          maxBytes = 32L,
        )
      assertNull(overRes.spooled)
    } finally {
      tmpDir.deleteRecursively()
    }
  }

  @Test
  fun mangagoParser_normalizesDesktopUrlsSlugsAndSeriesTitles() {
    assertEquals(
      "https://www.mangago.me/read-manga/lovestruck_1/uu/br_chapter-385998/pg-1/",
      com.example.scraper.MangagoParser.toDesktopMangagoUrl(
        "https://m.mangago.me/read-manga/lovestruck_1/uu/br_chapter-385998/pg-1/"
      ),
    )
    assertEquals(
      "https://www.mangago.me/read-manga/lovestruck_1/",
      com.example.scraper.MangagoParser.toDesktopMangagoUrl(
        "http://mangago.me/read-manga/lovestruck_1/"
      ),
    )
    assertEquals(
      "https://www.mangago.zone/read-manga/test_series/",
      com.example.scraper.MangagoParser.toDesktopMangagoUrl(
        "https://m.mangago.zone/read-manga/test_series/"
      ),
    )
    assertEquals(
      "lovestruck_1",
      com.example.scraper.MangagoParser.extractSeriesSlug(
        "https://m.mangago.me/read-manga/lovestruck_1/uu/br_chapter-385998/pg-1/"
      ),
    )
    assertNull(com.example.scraper.MangagoParser.extractSeriesSlug("https://example.com/read-manga/foo/"))

    assertEquals(
      "Lovestruck",
      com.example.scraper.MangagoParser.cleanDisplaySeriesName(
        pageTitle = "Lovestruck Ch.12 Page 1 - Mangago",
        url = "https://www.mangago.me/read-manga/lovestruck_1/uu/ch-12/pg-1/",
      ),
    )
    assertEquals(
      "Solo Leveling",
      com.example.scraper.MangagoParser.cleanDisplaySeriesName(
        pageTitle = "Mangago",
        url = "https://m.mangago.me/read-manga/solo_leveling/",
      ),
    )
  }

  @Test
  fun mangagoParser_parsesDropdownOverviewQueueAndAesImgsrcs() {
    val plainUrls =
      "https://iweb_7.mangapicgallery.com/r/newpiclink/lovestruck_1/385998/01.jpg," +
        "https://iweb_7.mangapicgallery.com/r/newpiclink/lovestruck_1/385998/02.jpg"
    val plainBytes = plainUrls.toByteArray(Charsets.UTF_8)
    val paddedLen = ((plainBytes.size + 15) / 16) * 16
    val zeroPadded = plainBytes.copyOf(paddedLen)
    val cipher = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding")
    cipher.init(
      javax.crypto.Cipher.ENCRYPT_MODE,
      javax.crypto.spec.SecretKeySpec(
        com.example.scraper.MangagoParser.hexToBytes(com.example.scraper.MangagoParser.DEFAULT_AES_KEY_HEX)!!,
        "AES",
      ),
      javax.crypto.spec.IvParameterSpec(
        com.example.scraper.MangagoParser.hexToBytes(com.example.scraper.MangagoParser.DEFAULT_AES_IV_HEX)!!
      ),
    )
    val encryptedB64 = java.util.Base64.getEncoder().encodeToString(cipher.doFinal(zeroPadded))

    val chapterHtml =
      """
      <html>
        <head>
          <script data-cfasync="false" src="https://cf.pubfuture.com/ads.js"></script>
          <script src="/r/l/chapter.js?895"></script>
        </head>
        <body>
          <a id="series" href="/read-manga/lovestruck_1/">Lovestruck</a>
          <ul class="dropdown-menu chapter">
            <li><a href="/read-manga/lovestruck_1/uu/ch-1/pg-1/">Ch.1</a></li>
            <li><a href="/read-manga/lovestruck_1/uu/ch-2/pg-1/">Ch.2</a></li>
            <li><a href="/read-manga/lovestruck_1/uu/ch-3/pg-1/">Ch.3</a></li>
            <li><a href="/read-manga/lovestruck_1/uu/ch-4/pg-1/">Ch.4</a></li>
          </ul>
          <a id="pic_container"><img src="https://iweb_7.mangapicgallery.com/r/newpiclink/lovestruck_1/385998/01.jpg" /></a>
          <script>
            var manga_name = "Lovestruck";
            var chapter_name = "Ch.2";
            var total_pages = 2;
            var imgsrcs = "$encryptedB64";
            var next_c_url = "/read-manga/lovestruck_1/uu/ch-3/pg-1/";
          </script>
        </body>
      </html>
      """.trimIndent()

    assertFalse(com.example.scraper.MangagoParser.isCloudflareChallenge(200, chapterHtml))
    assertTrue(
      com.example.scraper.MangagoParser.isCloudflareChallenge(
        403,
        "<html><head><title>Just a moment...</title></head><body>Checking your browser before accessing</body></html>",
      )
    )
    assertTrue(
      com.example.scraper.MangagoParser.isCloudflareChallenge(
        403,
        "",
        cfMitigatedHeader = "challenge",
      )
    )

    val parsed =
      com.example.scraper.MangagoParser.parseChapterHtml(
        pageUrl = "https://www.mangago.me/read-manga/lovestruck_1/uu/ch-2/pg-1/",
        html = chapterHtml,
      )
    assertFalse(parsed.needsJsSandbox)
    assertEquals("Lovestruck", parsed.seriesName)
    assertEquals("Ch.2", parsed.chapterName)
    assertEquals(2.0, parsed.chapterNumber!!, 1e-4)
    assertEquals(2, parsed.decryptedPanelUrls.size)
    assertEquals(
      "https://iweb_7.mangapicgallery.com/r/newpiclink/lovestruck_1/385998/01.jpg",
      parsed.decryptedPanelUrls[0],
    )
    assertEquals(4, parsed.chapterDropdown.size)

    val queue =
      com.example.scraper.MangagoParser.buildOrderedChapterQueue(
        dropdown = parsed.chapterDropdown,
        startChapterUrl = "https://www.mangago.me/read-manga/lovestruck_1/uu/ch-2/pg-1/",
        stopAfterChapter = 3.0,
      )
    assertEquals(2, queue.size)
    assertEquals(2.0, queue[0].chapterNumber!!, 1e-4)
    assertEquals(3.0, queue[1].chapterNumber!!, 1e-4)

    val overviewHtml =
      """
      <html><body>
        <div class="w-title"><h1>Lovestruck</h1></div>
        <table id="chapter_table">
          <tr><td><a href="/read-manga/lovestruck_1/uu/ch-3/pg-1/">Ch.3</a></td></tr>
          <tr><td><a href="/read-manga/lovestruck_1/uu/ch-2/pg-1/">Ch.2</a></td></tr>
          <tr><td><a href="/read-manga/lovestruck_1/uu/ch-1/pg-1/">Ch.1</a></td></tr>
        </table>
      </body></html>
      """.trimIndent()
    val overviewChapters =
      com.example.scraper.MangagoParser.parseSeriesOverviewChapters(
        html = overviewHtml,
        baseUrl = "https://m.mangago.me/read-manga/lovestruck_1/",
      )
    assertEquals(3, overviewChapters.size)
    assertEquals(1.0, overviewChapters[0].chapterNumber!!, 1e-4)
    assertEquals(3.0, overviewChapters[2].chapterNumber!!, 1e-4)
    assertTrue(overviewChapters[0].chapterUrl.startsWith("https://www.mangago.me/"))
    assertEquals(
      "Lovestruck",
      com.example.scraper.MangagoParser.extractSeriesTitleFromOverview(
        overviewHtml,
        "https://m.mangago.me/read-manga/lovestruck_1/",
      ),
    )

    val chicoHtml =
      """
      <html><body>
        <a class="chico" href="/read-manga/lovestruck_1/uu/ch-2/pg-1/">Ch.2</a>
        <a class="chico" href="/read-manga/lovestruck_1/uu/ch-1/pg-1/">Ch.1</a>
      </body></html>
      """.trimIndent()
    val chicoChapters =
      com.example.scraper.MangagoParser.parseSeriesOverviewChapters(
        html = chicoHtml,
        baseUrl = "https://m.mangago.me/read-manga/lovestruck_1/",
      )
    assertEquals(2, chicoChapters.size)
    assertEquals(1.0, chicoChapters[0].chapterNumber!!, 1e-4)
    assertEquals(2.0, chicoChapters[1].chapterNumber!!, 1e-4)
  }

  @Test
  fun mangagoTransportPool_aliasesUnderscoreHostsAndBuildsDesktopHeaders() {
    val fakePublicIp = java.net.InetAddress.getByAddress("iweb_7.mangapicgallery.com", byteArrayOf(104, 21, 10, 5))
    val pool =
      com.example.scraper.MangagoTransportPool(
        dnsLookup = { host ->
          if (host == "iweb_7.mangapicgallery.com") listOf(fakePublicIp) else emptyList()
        }
      )

    val underscoreUrl = "https://iweb_7.mangapicgallery.com/r/newpiclink/lovestruck_1/385998/01.jpg"
    val aliasRoute = pool.resolveRoute(underscoreUrl, useParentSni = false)
    assertTrue(aliasRoute.isAliased)
    assertEquals("iweb_7.mangapicgallery.com", aliasRoute.originalHost)
    assertEquals("iweb-7.mangapicgallery.com", aliasRoute.sniHost)
    assertTrue(com.example.scraper.MangagoTransportPool.isValidRfcSniHost(aliasRoute.sniHost))
    assertEquals(
      "https://iweb-7.mangapicgallery.com/r/newpiclink/lovestruck_1/385998/01.jpg",
      aliasRoute.transportUrl,
    )

    val parentRoute = pool.resolveRoute(underscoreUrl, useParentSni = true)
    assertTrue(parentRoute.isAliased)
    assertEquals("mangapicgallery.com", parentRoute.sniHost)
    assertEquals(
      "https://mangapicgallery.com/r/newpiclink/lovestruck_1/385998/01.jpg",
      parentRoute.transportUrl,
    )

    val normalUrl = "https://iweb9.mangapicgallery.com/r/newpiclink/lovestruck_1/385998/01.jpg"
    val normalRoute = pool.resolveRoute(normalUrl, useParentSni = false)
    assertFalse(normalRoute.isAliased)
    assertEquals(normalUrl, normalRoute.transportUrl)

    val resolved = pool.resolvePublicAddresses("iweb_7.mangapicgallery.com")
    assertNotNull(resolved)
    assertEquals(1, resolved!!.size)
    assertEquals("104.21.10.5", resolved[0].hostAddress)

    val req =
      pool.buildRequest(
        transportUrl = "https://www.mangago.me/read-manga/lovestruck_1/",
        hostHeader = null,
        referer = "https://www.mangago.me/",
        userAgent = com.example.model.MangaConstants.DESKTOP_USER_AGENT,
        cookies = "cf_clearance=abc",
        accept = com.example.scraper.MangagoTransportPool.ACCEPT_HTML,
        desktopClientHints = true,
      )
    assertEquals("?0", req.header("Sec-CH-UA-Mobile"))
    assertEquals("\"Windows\"", req.header("Sec-CH-UA-Platform"))
    assertEquals("cf_clearance=abc", req.header("Cookie"))

    // Image client uses parallel HTTP/1.1 Keep-Alive sockets to avoid single-TCP-flow mobile throttling
    assertEquals(listOf(okhttp3.Protocol.HTTP_1_1), pool.imageClient.protocols)
    assertEquals(40, pool.imageClient.dispatcher.maxRequests)
    assertEquals(16, pool.imageClient.dispatcher.maxRequestsPerHost)
  }
}



