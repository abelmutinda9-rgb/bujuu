package com.nuvio.app.features.downloads

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** BUJUU: true for HLS playlist links (.m3u8). */
internal fun isHlsDownloadUrl(url: String): Boolean {
    val path = url.trim().lowercase().substringBefore('#').substringBefore('?')
    return path.endsWith(".m3u8") || path.endsWith(".m3u")
}

private class HlsKey(val method: String, val uri: String?, val iv: ByteArray?)

private class HlsSegment(val url: String, val key: HlsKey?, val sequence: Long)

private class HlsMedia(val initUrl: String?, val segments: List<HlsSegment>)

private const val MAX_HEIGHT = 1080

/**
 * BUJUU HLS downloader: picks the best quality up to 1080p, downloads every
 * segment (decrypting AES-128 when needed) and joins them into one file.
 * Progress is saved after each segment so a paused download resumes.
 */
internal suspend fun transferHlsDownload(
    item: DownloadItem,
    directory: File,
    client: OkHttpClient,
    onHeaders: (totalBytes: Long?, validator: String?) -> Unit,
    onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
): File = withContext(Dispatchers.IO) {
    require(File(item.fileName).name == item.fileName && item.fileName.isNotBlank())
    check(directory.isDirectory || directory.mkdirs()) { "Cannot create downloads directory" }
    val partial = File(directory, "${item.fileName}.part")
    val state = File(directory, "${item.fileName}.hls")

    val media = loadMediaPlaylist(item, client)
    if (media.segments.isEmpty()) throw IOException("This stream has no video segments")

    // Resume: state holds "<segments done> <bytes written>".
    var done = 0
    var written = 0L
    runCatching {
        val parts = state.readText().trim().split(' ')
        done = parts[0].toInt()
        written = parts[1].toLong()
    }
    if (done !in 0..media.segments.size || !partial.isFile || partial.length() < written) {
        done = 0
        written = 0L
        partial.delete()
    } else {
        RandomAccessFile(partial, "rw").use { it.setLength(written) }
    }

    val keys = mutableMapOf<String, ByteArray>()
    fun estimate(): Long? =
        if (done > 0) written / done * media.segments.size else null

    onHeaders(estimate(), null)
    onProgress(written, estimate())

    FileOutputStream(partial, true).use { output ->
        if (done == 0 && written == 0L && media.initUrl != null) {
            val init = fetchBytes(media.initUrl, item, client)
            output.write(init)
            written += init.size
        }
        for (index in done until media.segments.size) {
            currentCoroutineContext().ensureActive()
            val segment = media.segments[index]
            var data = fetchBytesWithRetry(segment.url, item, client)
            val key = segment.key
            if (key != null && key.method.equals("AES-128", true) && key.uri != null) {
                val keyBytes = keys.getOrPut(key.uri) { fetchBytes(key.uri, item, client) }
                data = decryptAes128(data, keyBytes, key.iv ?: sequenceIv(segment.sequence))
            }
            output.write(data)
            output.flush()
            written += data.size
            done = index + 1
            state.writeText("$done $written")
            onProgress(written, estimate())
        }
        output.fd.sync()
    }
    state.delete()
    onHeaders(written, null)
    onProgress(written, written)
    partial
}

private suspend fun loadMediaPlaylist(item: DownloadItem, client: OkHttpClient): HlsMedia {
    var url = item.sourceUrl
    repeat(3) {
        val text = fetchBytes(url, item, client).decodeToString()
        if (!text.trimStart().startsWith("#EXTM3U")) throw IOException("Not an HLS playlist")
        if (text.contains("#EXT-X-STREAM-INF")) {
            url = pickVariant(text, url) ?: throw IOException("No playable quality found")
        } else {
            return parseMedia(text, url)
        }
    }
    throw IOException("Too many nested playlists")
}

private fun pickVariant(text: String, base: String): String? {
    data class Variant(val url: String, val height: Int, val bandwidth: Long)
    val variants = mutableListOf<Variant>()
    val lines = text.lines().map { it.trim() }
    lines.forEachIndexed { i, line ->
        if (!line.startsWith("#EXT-X-STREAM-INF")) return@forEachIndexed
        val uri = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return@forEachIndexed
        val height = Regex("RESOLUTION=\\d+x(\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val bandwidth = Regex("[^-]BANDWIDTH=(\\d+)").find(",$line")?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        resolveUrl(base, uri)?.let { variants += Variant(it, height, bandwidth) }
    }
    if (variants.isEmpty()) return null
    val capped = variants.filter { it.height in 1..MAX_HEIGHT }.ifEmpty { variants }
    return capped.maxWithOrNull(compareBy({ it.height }, { it.bandwidth }))?.url
}

private fun parseMedia(text: String, base: String): HlsMedia {
    val segments = mutableListOf<HlsSegment>()
    var key: HlsKey? = null
    var initUrl: String? = null
    var sequence = 0L
    var expectSegment = false
    text.lines().map { it.trim() }.forEach { line ->
        when {
            line.startsWith("#EXT-X-MEDIA-SEQUENCE:") ->
                sequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
            line.startsWith("#EXT-X-KEY:") -> {
                val attrs = parseAttributes(line.substringAfter(':'))
                val method = attrs["METHOD"] ?: "NONE"
                key = if (method.equals("NONE", true)) null else {
                    if (!method.equals("AES-128", true)) throw IOException("This stream is protected and can't be downloaded")
                    HlsKey(
                        method = method,
                        uri = attrs["URI"]?.let { resolveUrl(base, it) },
                        iv = attrs["IV"]?.let(::hexToBytes),
                    )
                }
            }
            line.startsWith("#EXT-X-MAP:") ->
                initUrl = parseAttributes(line.substringAfter(':'))["URI"]?.let { resolveUrl(base, it) }
            line.startsWith("#EXTINF") -> expectSegment = true
            line.isEmpty() || line.startsWith("#") -> Unit
            else -> {
                if (expectSegment) {
                    resolveUrl(base, line)?.let { segments += HlsSegment(it, key, sequence) }
                    sequence++
                }
                expectSegment = false
            }
        }
    }
    return HlsMedia(initUrl, segments)
}

private fun parseAttributes(value: String): Map<String, String> {
    val result = mutableMapOf<String, String>()
    Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)").findAll(value).forEach { match ->
        result[match.groupValues[1]] = match.groupValues[2].trim('"')
    }
    return result
}

private fun resolveUrl(base: String, reference: String): String? =
    base.toHttpUrlOrNull()?.resolve(reference)?.toString()

private fun hexToBytes(value: String): ByteArray? {
    val hex = value.removePrefix("0x").removePrefix("0X")
    if (hex.length % 2 != 0) return null
    return runCatching { ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull()
}

private fun sequenceIv(sequence: Long): ByteArray {
    val iv = ByteArray(16)
    for (i in 0 until 8) iv[15 - i] = (sequence shr (8 * i)).toByte()
    return iv
}

private fun decryptAes128(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    return cipher.doFinal(data)
}

private suspend fun fetchBytesWithRetry(url: String, item: DownloadItem, client: OkHttpClient): ByteArray {
    var last: Exception? = null
    repeat(3) { attempt ->
        currentCoroutineContext().ensureActive()
        try {
            return fetchBytes(url, item, client)
        } catch (error: IOException) {
            last = error
            kotlinx.coroutines.delay(1_000L * (attempt + 1))
        }
    }
    throw last ?: IOException("Segment download failed")
}

private suspend fun fetchBytes(url: String, item: DownloadItem, client: OkHttpClient): ByteArray {
    currentCoroutineContext().ensureActive()
    val request = Request.Builder().url(url).apply {
        item.sourceHeaders.forEach { (name, value) ->
            if (!name.equals("Range", true) && !name.equals("If-Range", true)) header(name, value)
        }
    }.build()
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw DownloadHttpException(response.code)
        return response.body?.bytes() ?: throw IOException("Empty response")
    }
}
