package pl.lewicowyt.notifier.images

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import pl.lewicowyt.notifier.network.BROWSER_USER_AGENT
import pl.lewicowyt.notifier.data.DataRetentionPolicy
import pl.lewicowyt.notifier.diagnostics.DiagnosticCategory
import pl.lewicowyt.notifier.diagnostics.DiagnosticLevel
import pl.lewicowyt.notifier.diagnostics.DiagnosticLogStore
import pl.lewicowyt.notifier.network.DerivedHttpClients
import pl.lewicowyt.notifier.network.PrivacyHttpClient

internal data class ImageCacheDiagnosticState(
    val files: Int,
    val bytes: Long,
    val conversionsInProgress: Int,
)

/**
 * obraz jest od razu z pobranego JPG, a przeróbka na JXL leci w tle. plik
 * źródłowy kasujemy dopiero po zapisaniu i sprawdzeniu JXL. adresujemy po SHA-256
 * zawartości, więc historia, powiadomienia i awatary dzielą jedną kopię tego
 * samego obrazu niezależnie od URL.
 */
object JxlImageCache {
    private val memory = object : LruCache<String, Bitmap>(MEMORY_CACHE_KIB) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val conversionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val conversionSemaphore = Semaphore(1)
    private val conversionsInProgress = ConcurrentHashMap.newKeySet<String>()
    private val cacheGeneration = AtomicLong()
    private val cacheMutationLock = Any()

    /**
     * Q3: czy pobrane miniaturki konwertować w tle do JXL. false (domyślnie) = trzymamy pobrany WebP/JPG
     * bez konwersji (mniejszy transfer dzięki WebP, zero dodatkowego CPU na kompresję/dekodowanie JXL).
     * true = konwersja do JXL (mniejszy plik na dysku, ale obciążenie telefonu). Ustawiane z preferencji
     * przy starcie aplikacji i przy przełączeniu w ustawieniach.
     */
    @Volatile
    var convertDownloadsToJxl: Boolean = false

    private val recentFailures = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val NEGATIVE_CACHE_MS = 15L * 60 * 1000 // krótko: porażka mogła być chwilowym brakiem sieci
    private const val MAX_NEGATIVE_ENTRIES = 2_000

    private fun rememberFailure(url: String) {
        if (recentFailures.size >= MAX_NEGATIVE_ENTRIES) recentFailures.clear()
        recentFailures[url] = System.currentTimeMillis()
    }

    suspend fun load(context: Context, url: String): Bitmap? = withContext(Dispatchers.IO) {
        if (BundledAvatarStore.isBundledAvatarUrl(url)) {
            synchronized(memory) { memory.get(url) }?.let { return@withContext it }
            return@withContext BundledAvatarStore.load(context, url)?.also { bitmap ->
                remember(url, bitmap)
            }
        }
        val generation = cacheGeneration.get()
        val directories = cacheDirectories(context)
        val urlKey = ImageContentAddressing.urlKey(url)
        val referenceFile = ImageContentAddressing.referenceFile(directories.references, urlKey)
        loadReferenced(referenceFile, directories.content)?.let {
            return@withContext it
        }
        loadUrlAddressedCache(
            context = context,
            urlKey = urlKey,
            directories = directories,
            referenceFile = referenceFile,
            generation = generation,
        )?.let { return@withContext it }

        // A-43: krótki NEGATYWNY cache — nieudane pobranie/dekodowanie (404, uszkodzony plik) nie generuje nowego
        // GET do CDN przy każdym wejściu na ekran; ponowna próba najwcześniej po [NEGATIVE_CACHE_MS].
        val failedAt = recentFailures[url]
        if (failedAt != null && System.currentTimeMillis() - failedAt < NEGATIVE_CACHE_MS) return@withContext null
        val downloaded = download(context, url) ?: return@withContext null.also { rememberFailure(url) }
        val bitmap = decodeOriginal(downloaded)
            ?: return@withContext null.also { rememberFailure(url) }
        recentFailures.remove(url)
        val contentKey = ImageContentAddressing.contentKey(downloaded)
        val jpgFile = ImageContentAddressing.contentFile(
            directories.content,
            contentKey,
            ORIGINAL_EXTENSION,
        )
        val jxlFile = ImageContentAddressing.contentFile(
            directories.content,
            contentKey,
            JXL_EXTENSION,
        )
        val stored = synchronized(cacheMutationLock) {
            if (generation != cacheGeneration.get()) return@synchronized false
            if (!jxlFile.isFile && !jpgFile.isFile) {
                writeAtomically(jpgFile, downloaded)
            }
            val contentExists = jxlFile.isFile || jpgFile.isFile
            contentExists &&
                writeAtomically(referenceFile, contentKey.toByteArray(Charsets.US_ASCII))
        }
        if (stored) {
            remember(contentKey, bitmap)
            // Q3: konwersję do JXL robimy tylko, gdy user ją wybrał; inaczej trzymamy pobrany WebP/JPG.
            if (convertDownloadsToJxl && !jxlFile.isFile) {
                scheduleConversion(contentKey, jpgFile, jxlFile)
            }
        }
        bitmap
    }

    data class DownloadedAvatar(
        val bytes: ByteArray,
        val sha256: String,
    )

    /** pobiera jeden obraz i sprawdza, czy CDN dał avatar 176x176 */
    suspend fun downloadValidatedAvatar(context: Context, url: String): DownloadedAvatar? =
        withContext(Dispatchers.IO) {
            val bytes = download(context, url) ?: return@withContext null
            val bitmap = decodeOriginal(bytes) ?: return@withContext null
            val valid = bitmap.width == AVATAR_SIZE_PX && bitmap.height == AVATAR_SIZE_PX
            bitmap.recycle()
            if (!valid) return@withContext null
            DownloadedAvatar(bytes, ImageContentAddressing.contentKey(bytes))
        }

    /**
     * zapisuje już pobrane bajty bez drugiego żądania. JPG idzie w tle na
     * JXL 69 (tylko gdy włączone „Miniaturki YouTube w JXL” — B-13), tak samo jak miniatury.
     */
    suspend fun cacheDownloaded(
        context: Context,
        url: String,
        bytes: ByteArray,
    ): Boolean = withContext(Dispatchers.IO) {
        if (BundledAvatarStore.isBundledAvatarUrl(url)) return@withContext false
        val parsedUrl = url.toHttpUrlOrNull() ?: return@withContext false
        if (!isAllowedImageUrl(parsedUrl)) return@withContext false
        val bitmap = decodeOriginal(bytes) ?: return@withContext false
        val generation = cacheGeneration.get()
        val directories = cacheDirectories(context)
        val contentKey = ImageContentAddressing.contentKey(bytes)
        val jpgFile = ImageContentAddressing.contentFile(
            directories.content,
            contentKey,
            ORIGINAL_EXTENSION,
        )
        val jxlFile = ImageContentAddressing.contentFile(
            directories.content,
            contentKey,
            JXL_EXTENSION,
        )
        val referenceFile = ImageContentAddressing.referenceFile(
            directories.references,
            ImageContentAddressing.urlKey(url),
        )
        val stored = synchronized(cacheMutationLock) {
            if (generation != cacheGeneration.get()) return@synchronized false
            if (!jxlFile.isFile && !jpgFile.isFile) writeAtomically(jpgFile, bytes)
            (jxlFile.isFile || jpgFile.isFile) && writeAtomically(
                referenceFile,
                contentKey.toByteArray(Charsets.US_ASCII),
            )
        }
        if (stored) {
            remember(contentKey, bitmap)
            // audyt OPT-01: konwersja do JXL tylko przy włączonej opcji (opis w ustawieniach obiecuje „zero obciążenia”)
            if (convertDownloadsToJxl && !jxlFile.isFile) scheduleConversion(contentKey, jpgFile, jxlFile)
        } else {
            bitmap.recycle()
        }
        stored
    }

    /**
     * najstarszy katalog nie miał jednoznacznego formatu. cache v2 zostaje i
     * migruje leniwie przy pierwszym użyciu danego URL-u, więc aktualizacja nie
     * pobiera ani nie kompresuje obrazów od nowa.
     */
    fun migrateExisting(context: Context) {
        deleteCacheDirectory(context, LEGACY_CACHE_DIRECTORY)
    }

    /**
     * cache to osobny katalog, więc bezpiecznie kasujemy miniatury i awatary
     * starsze niż maksymalny zakres historii.
     */
    fun pruneExpired(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        protectedUrls: Set<String> = emptySet(),
    ) {
        var removedFiles = 0
        var freedBytes = 0L
        val cutoff = DataRetentionPolicy.cutoffs(nowMillis).historyBeforeMillis
        val directories = cacheDirectories(context)
        val protectedReferenceNames = protectedUrls.mapTo(mutableSetOf()) { url ->
            "${ImageContentAddressing.urlKey(url)}.ref"
        }
        directories.references.listFiles()
            .orEmpty()
            .filter {
                it.isFile && it.lastModified() < cutoff &&
                    it.name !in protectedReferenceNames
            }
            .forEach { file ->
                val size = file.length()
                if (file.delete()) {
                    removedFiles += 1
                    freedBytes += size
                }
            }
        val referencedKeys = ImageContentAddressing.referencedContentKeys(directories.references)
        directories.content.listFiles()
            .orEmpty()
            .filter { file ->
                file.isFile &&
                    file.lastModified() < cutoff &&
                    file.nameWithoutExtension !in referencedKeys
            }
            .forEach { file ->
                val size = file.length()
                if (file.delete()) {
                    removedFiles += 1
                    freedBytes += size
                }
            }
        File(context.applicationContext.cacheDir, URL_ADDRESSED_CACHE_DIRECTORY)
            .listFiles()
            .orEmpty()
            .filter { it.isFile && it.lastModified() < cutoff }
            .forEach { file ->
                val size = file.length()
                if (file.delete()) {
                    removedFiles += 1
                    freedBytes += size
                }
            }
        if (removedFiles > 0) {
            DiagnosticLogStore.event(
                DiagnosticCategory.IMAGE,
                DiagnosticLevel.INFO,
                "IMAGE_CACHE_CLEANUP",
                fields = mapOf(
                    "removed" to removedFiles,
                    "freedBytes" to freedBytes,
                    "protectedFavorites" to protectedUrls.size,
                ),
            )
        }
    }

    internal fun diagnosticState(context: Context): ImageCacheDiagnosticState {
        val appCache = context.applicationContext.cacheDir
        val roots = listOf(
            File(appCache, CACHE_DIRECTORY),
            File(appCache, URL_ADDRESSED_CACHE_DIRECTORY),
            File(appCache, LEGACY_CACHE_DIRECTORY),
        )
        val files = roots.flatMap { root ->
            root.walkTopDown().filter(File::isFile).take(MAX_DIAGNOSTIC_FILES).toList()
        }
        return ImageCacheDiagnosticState(
            files = files.size,
            bytes = files.sumOf(File::length),
            conversionsInProgress = conversionsInProgress.size,
        )
    }

    /**
     * kasuje tylko odtwarzalny cache obrazów. semafor pozwala dokończyć bieżący
     * zapis, zanim skasujemy katalog.
     */
    suspend fun clear(context: Context) = withContext(Dispatchers.IO) {
        synchronized(cacheMutationLock) {
            cacheGeneration.incrementAndGet()
            synchronized(memory) { memory.evictAll() }
            deleteCacheDirectory(context, CACHE_DIRECTORY)
            deleteCacheDirectory(context, URL_ADDRESSED_CACHE_DIRECTORY)
            deleteCacheDirectory(context, LEGACY_CACHE_DIRECTORY)
        }
    }

    private fun loadReferenced(
        referenceFile: File,
        contentDirectory: File,
    ): Bitmap? {
        val contentKey = ImageContentAddressing.readReference(referenceFile)
        if (contentKey == null) {
            if (referenceFile.exists()) referenceFile.delete()
            return null
        }
        synchronized(memory) { memory.get(contentKey) }?.let { bitmap ->
            touch(referenceFile)
            return bitmap
        }

        val jxlFile = ImageContentAddressing.contentFile(
            contentDirectory,
            contentKey,
            JXL_EXTENSION,
        )
        val jpgFile = ImageContentAddressing.contentFile(
            contentDirectory,
            contentKey,
            ORIGINAL_EXTENSION,
        )
        decodeJxl(jxlFile)?.let { bitmap ->
            jpgFile.delete()
            touch(referenceFile)
            touch(jxlFile)
            remember(contentKey, bitmap)
            return bitmap
        }

        if (jxlFile.exists()) jxlFile.delete()
        decodeOriginal(jpgFile)?.let { bitmap ->
            touch(referenceFile)
            touch(jpgFile)
            remember(contentKey, bitmap)
            scheduleConversion(contentKey, jpgFile, jxlFile)
            return bitmap
        }

        if (jpgFile.exists()) jpgFile.delete()
        referenceFile.delete()
        return null
    }

    private fun loadUrlAddressedCache(
        context: Context,
        urlKey: String,
        directories: CacheDirectories,
        referenceFile: File,
        generation: Long,
    ): Bitmap? {
        val legacyDirectory = File(
            context.applicationContext.cacheDir,
            URL_ADDRESSED_CACHE_DIRECTORY,
        )
        if (!legacyDirectory.isDirectory) return null
        val candidates = listOf(
            LegacyImage(File(legacyDirectory, "$urlKey.$JXL_EXTENSION"), JXL_EXTENSION),
            LegacyImage(File(legacyDirectory, "$urlKey.$ORIGINAL_EXTENSION"), ORIGINAL_EXTENSION),
            LegacyImage(File(legacyDirectory, urlKey), ORIGINAL_EXTENSION),
        )
        for (candidate in candidates) {
            val source = candidate.file
            if (!source.isFile || source.length() !in 1..MAX_IMAGE_BYTES.toLong()) continue
            val bytes = runCatching { source.readBytes() }.getOrNull() ?: continue
            val bitmap = if (candidate.extension == JXL_EXTENSION) {
                if (!NativeJxl.isJxl(bytes)) continue
                NativeJxl.decode(bytes)
                    ?.takeIf { isSafeDecodedSize(it.width, it.height) }
            } else {
                decodeOriginal(bytes)
            } ?: continue
            val contentKey = ImageContentAddressing.contentKey(bytes)
            val target = ImageContentAddressing.contentFile(
                directories.content,
                contentKey,
                candidate.extension,
            )
            val migrated = synchronized(cacheMutationLock) {
                if (generation != cacheGeneration.get()) return@synchronized false
                val contentStored = if (target.isFile && target.length() == bytes.size.toLong()) {
                    true
                } else {
                    if (target.exists()) target.delete()
                    writeAtomically(target, bytes)
                }
                contentStored && writeAtomically(
                    referenceFile,
                    contentKey.toByteArray(Charsets.US_ASCII),
                )
            }
            if (!migrated) {
                bitmap.recycle()
                continue
            }
            source.delete()
            remember(contentKey, bitmap)
            if (candidate.extension == ORIGINAL_EXTENSION) {
                val jxlFile = ImageContentAddressing.contentFile(
                    directories.content,
                    contentKey,
                    JXL_EXTENSION,
                )
                scheduleConversion(contentKey, target, jxlFile)
            }
            return bitmap
        }
        return null
    }

    private fun scheduleConversion(
        key: String,
        sourceFile: File,
        jxlFile: File,
    ) {
        // B-13: ustawienie „Miniaturki YouTube w JXL” (domyślnie WYŁĄCZONE) dotyczy KAŻDEJ ścieżki konwersji —
        // wcześniej tylko świeże pobranie je sprawdzało, a odczyt z cache, migracja i awatary i tak kodowały JXL.
        if (!convertDownloadsToJxl) return
        val generation = cacheGeneration.get()
        synchronized(cacheMutationLock) {
            if (generation != cacheGeneration.get()) return
            if (jxlFile.isFile) {
                sourceFile.delete()
                return
            }
        }
        val conversionKey = "$generation:$key"
        if (!conversionsInProgress.add(conversionKey)) return
        conversionScope.launch {
            try {
                conversionSemaphore.withPermit {
                    val startedAtNanos = System.nanoTime()
                    val inputBytes = sourceFile.length()
                    if (generation != cacheGeneration.get()) return@withPermit
                    synchronized(cacheMutationLock) {
                        if (generation != cacheGeneration.get()) return@withPermit
                        if (jxlFile.isFile) {
                            sourceFile.delete()
                            return@withPermit
                        }
                    }
                    val bitmap = decodeOriginal(sourceFile) ?: run {
                        logJxlError("DECODE_ORIGINAL_FAILED", inputBytes, null)
                        return@withPermit
                    }
                    val encoded = try {
                        runCatching {
                            NativeJxl.encode(
                                bitmap,
                                JXL_QUALITY,
                                // effort 9 (TORTOISE): o poziom słabsza kompresja niż max (10). dużo lżejsza
                                // dla CPU/baterii przy konwersji w tle, a plik ledwo większy (#2)
                                9,
                            ) ?: error("JXL encode failed")
                        }.onFailure { error ->
                            logJxlError("ENCODE_FAILED", inputBytes, error)
                        }.getOrNull()
                    } finally {
                        bitmap.recycle()
                    } ?: return@withPermit
                    if (!NativeJxl.isJxl(encoded) || NativeJxl.size(encoded) == null) {
                        logJxlError("VERIFY_FAILED", inputBytes, null)
                        return@withPermit
                    }
                    synchronized(cacheMutationLock) {
                        if (generation != cacheGeneration.get()) return@withPermit
                        if (!writeAtomically(jxlFile, encoded)) {
                            logJxlError("WRITE_FAILED", inputBytes, null)
                            return@withPermit
                        }
                        sourceFile.delete()
                    }
                    val durationMillis = (System.nanoTime() - startedAtNanos) / 1_000_000L
                    if (durationMillis >= SLOW_JXL_MILLIS) {
                        DiagnosticLogStore.event(
                            DiagnosticCategory.IMAGE,
                            DiagnosticLevel.WARNING,
                            "JXL_ENCODE",
                            fields = mapOf(
                                "result" to "OK",
                                "inputBytes" to inputBytes,
                                "outputBytes" to encoded.size,
                                "durationMs" to durationMillis,
                            ),
                            text = "Nietypowo wolna kompresja obrazu",
                        )
                    }
                }
            } finally {
                conversionsInProgress.remove(conversionKey)
            }
        }
    }

    private fun decodeJxl(file: File): Bitmap? {
        if (!file.isFile || file.length() !in 1..MAX_IMAGE_BYTES.toLong()) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        // WŁASNY dekoder JNI (libjxl) z limitami; brak zapasowego dekodera (jxl-coder usunięty)
        return NativeJxl.decode(bytes)
            ?.takeIf { isSafeDecodedSize(it.width, it.height) }
    }

    private fun logJxlError(stage: String, inputBytes: Long, error: Throwable?) {
        DiagnosticLogStore.event(
            DiagnosticCategory.IMAGE,
            DiagnosticLevel.ERROR,
            "JXL_ENCODE",
            fields = mapOf(
                "result" to "ERROR",
                "stage" to stage,
                "inputBytes" to inputBytes,
                "type" to error?.javaClass?.simpleName,
            ),
        )
    }

    private fun decodeOriginal(file: File): Bitmap? {
        if (!file.isFile || file.length() !in 1..MAX_IMAGE_BYTES.toLong()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (!isSafeImageSize(bounds.outWidth, bounds.outHeight)) return null
        val options = decodeOptions(bounds.outWidth, bounds.outHeight)
        return BitmapFactory.decodeFile(file.absolutePath, options)
            ?.takeIf { isSafeDecodedSize(it.width, it.height) }
    }

    private fun decodeOriginal(bytes: ByteArray): Bitmap? {
        if (bytes.size !in 1..MAX_IMAGE_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (!isSafeImageSize(bounds.outWidth, bounds.outHeight)) return null
        val options = decodeOptions(bounds.outWidth, bounds.outHeight)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?.takeIf { isSafeDecodedSize(it.width, it.height) }
    }

    private fun decodeOptions(width: Int, height: Int): BitmapFactory.Options {
        var sampleSize = 1
        while (
            width / sampleSize > MAX_DECODED_DIMENSION ||
            height / sampleSize > MAX_DECODED_DIMENSION ||
            (width / sampleSize).toLong() * (height / sampleSize).toLong() >
            MAX_DECODED_PIXELS
        ) {
            sampleSize *= 2
        }
        return BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
    }

    private fun remember(contentKey: String, bitmap: Bitmap) {
        synchronized(memory) { memory.put(contentKey, bitmap) }
    }

    private fun cacheDirectories(context: Context): CacheDirectories {
        val root = File(context.applicationContext.cacheDir, CACHE_DIRECTORY).apply { mkdirs() }
        return CacheDirectories(
            references = File(root, REFERENCES_DIRECTORY).apply { mkdirs() },
            content = File(root, CONTENT_DIRECTORY).apply { mkdirs() },
        )
    }

    private fun touch(file: File) {
        if (file.isFile) {
            file.setLastModified(System.currentTimeMillis())
        }
    }

    private fun deleteCacheDirectory(context: Context, directoryName: String) {
        val appCache = context.applicationContext.cacheDir
        val target = File(appCache, directoryName)
        if (target.parentFile == appCache) {
            target.deleteRecursively()
        }
    }

    private fun download(context: Context, initialUrl: String): ByteArray? {
        downloadOnce(context, initialUrl)?.let { return it }
        // Miniaturki YouTube: nie każdy rozmiar ma wariant WebP (`/vi_webp/…​.webp`). Gdy WebP nie wyszedł,
        // spróbuj klasycznego JPG (`/vi/…​.jpg`) — mniejszy WebP tam, gdzie jest; pewny JPG jako zapas.
        val jpgFallback = youTubeWebpToJpg(initialUrl)
        if (jpgFallback != null) downloadOnce(context, jpgFallback)?.let { return it }
        return null
    }

    /** zamienia URL miniatury YouTube WebP na odpowiednik JPG, albo null gdy to nie jest taki URL. */
    private fun youTubeWebpToJpg(url: String): String? {
        if (!url.contains("/vi_webp/") || !url.endsWith(".webp", ignoreCase = true)) return null
        return url.replace("/vi_webp/", "/vi/").substringBeforeLast('.') + ".jpg"
    }

    private fun downloadOnce(context: Context, initialUrl: String): ByteArray? {
        var currentUrl = initialUrl.toHttpUrlOrNull() ?: return null
        // T-11: klient budowany raz (nie przy każdej miniaturze)
        val client = DerivedHttpClients.get(PrivacyHttpClient.get(context), THUMBNAIL_CLIENT_SPEC)
        repeat(MAX_REDIRECTS + 1) {
            if (!isAllowedImageUrl(currentUrl)) return null
            val request = Request.Builder()
                .url(currentUrl)
                // B-14: zwykły UA przeglądarki — bez „lewicowYT/<wersja>”, który przed CDN Google
                // wyróżniał użytkowników aplikacji (i wersję) spośród reszty ruchu
                .header("User-Agent", BROWSER_USER_AGENT)
                .get()
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.code in REDIRECT_CODES) {
                        val location = response.header("Location") ?: return null
                        currentUrl = response.request.url.resolve(location) ?: return null
                        return@repeat
                    }
                    if (!response.isSuccessful) return null
                    val body = response.body
                    val contentLength = body.contentLength()
                    if (contentLength > MAX_IMAGE_BYTES) return null
                    return body.byteStream().use(::readLimited)
                }
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    private fun readLimited(input: InputStream): ByteArray? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_IMAGE_BYTES) return null
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun isAllowedImageUrl(url: HttpUrl): Boolean {
        if (!url.isHttps) return false
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.port != 443) return false
        val host = url.host.trimEnd('.')
        return IMAGE_HOST_SUFFIXES.any { suffix ->
            host == suffix || host.endsWith(".$suffix")
        }
    }

    private fun writeAtomically(target: File, bytes: ByteArray): Boolean {
        val temporary = File(target.parentFile, "${target.name}.tmp")
        return runCatching {
            temporary.writeBytes(bytes)
            if (target.exists() && !target.delete()) return@runCatching false
            if (!temporary.renameTo(target)) {
                target.writeBytes(bytes)
                temporary.delete()
            }
            target.isFile && target.length() == bytes.size.toLong()
        }.getOrDefault(false).also { success ->
            if (!success) temporary.delete()
        }
    }

    private fun isSafeImageSize(width: Int, height: Int): Boolean =
        width in 1..MAX_IMAGE_DIMENSION &&
            height in 1..MAX_IMAGE_DIMENSION &&
            width.toLong() * height.toLong() <= MAX_IMAGE_PIXELS

    private fun isSafeDecodedSize(width: Int, height: Int): Boolean =
        width in 1..MAX_DECODED_DIMENSION &&
            height in 1..MAX_DECODED_DIMENSION &&
            width.toLong() * height.toLong() <= MAX_DECODED_PIXELS

    const val JXL_QUALITY = 69
    private const val AVATAR_SIZE_PX = 176
    private const val CACHE_DIRECTORY = "remote_images_v3"
    private const val URL_ADDRESSED_CACHE_DIRECTORY = "remote_images_v2"
    private const val LEGACY_CACHE_DIRECTORY = "remote_images"
    private const val REFERENCES_DIRECTORY = "references"
    private const val CONTENT_DIRECTORY = "content"
    private const val ORIGINAL_EXTENSION = "jpg"
    private const val JXL_EXTENSION = "jxl"
    private const val MEMORY_CACHE_KIB = 12 * 1024
    private val THUMBNAIL_CLIENT_SPEC = DerivedHttpClients.Spec(
        connectTimeoutMillis = 12_000L,
        readTimeoutMillis = 15_000L,
        noRedirects = true,
    )
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    private const val MAX_IMAGE_DIMENSION = 4_096
    private const val MAX_IMAGE_PIXELS = 16_777_216L
    private const val MAX_DECODED_DIMENSION = 1_280
    private const val MAX_DECODED_PIXELS = 2_097_152L
    private const val MAX_REDIRECTS = 4
    private const val MAX_DIAGNOSTIC_FILES = 10_000
    private const val SLOW_JXL_MILLIS = 2_000L
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    private val IMAGE_HOST_SUFFIXES = setOf(
        "ytimg.com",
        "ggpht.com",
        "googleusercontent.com",
    )

    private data class CacheDirectories(
        val references: File,
        val content: File,
    )

    private data class LegacyImage(
        val file: File,
        val extension: String,
    )
}
