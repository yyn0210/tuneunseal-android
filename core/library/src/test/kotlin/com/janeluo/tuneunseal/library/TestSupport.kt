package com.janeluo.tuneunseal.library

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * In-memory [DocumentIo] for JVM tests. URIs are path-like
 * (`content://test/<root>/<dir>/<name>`) so rename returns the canonical
 * path-based URI, and hooks allow failure injection at every writeback step.
 */
class FakeDocumentIo : DocumentIo {

    private data class Node(
        val name: String,
        val isDirectory: Boolean,
        var bytes: ByteArray = ByteArray(0),
        var mime: String? = null,
    )

    private val nodes = LinkedHashMap<String, Node>()
    private val parents = HashMap<String, String>()
    private val aliasToCanonical = HashMap<String, String>()

    val readCalls = ArrayList<String>()
    val writeCalls = ArrayList<String>()
    val createCalls = ArrayList<String>()

    var failRead: (String) -> Boolean = { false }
    var failDisplayName: (String) -> Boolean = { false }
    var failList: (String) -> Boolean = { false }
    var failCreate: (String, String) -> Boolean = { _, _ -> false }
    var failWrite: (String, ByteArray) -> Boolean = { _, _ -> false }
    var transformWrite: (String, ByteArray) -> ByteArray = { _, bytes -> bytes }
    var failRename: (String, String) -> Boolean = { _, _ -> false }
    var failDelete: (String) -> Boolean = { false }

    fun makeRoot(name: String): String {
        val uri = "content://test/$name"
        nodes[uri] = Node(name, isDirectory = true, mime = "vnd.android.document/directory")
        return uri
    }

    /**
     * Create a SAF-shaped tree root (`content://test/tree/<name>`). Children
     * created under it receive tree-scoped document URIs
     * (`content://test/tree/<name>/document/<name>/<path>`), matching what
     * `DocumentsContract.buildDocumentUriUsingTree` returns on Android.
     */
    fun makeTreeRoot(name: String): String {
        val uri = SafUriIdentity.buildTreeRootUri("test", name)
        nodes[uri] = Node(name, isDirectory = true, mime = "vnd.android.document/directory")
        return uri
    }

    /**
     * Return the plain `content://test/document/<docId>` form for a
     * tree-scoped document URI (what `ACTION_OPEN_DOCUMENT` returns) and
     * register it so [canonicalUri] maps it back to the tree-scoped form.
     */
    fun plainUriFor(uri: String): String {
        val parsed = SafUriIdentity.parse(uri) as? SafUriIdentity.TreeDocument
            ?: throw IllegalArgumentException("not a tree document: $uri")
        val plain = SafUriIdentity.buildDocumentUri(parsed.authority, parsed.docId)
        aliasToCanonical[plain] = uri
        return plain
    }

    private fun resolve(uri: String): String = aliasToCanonical[uri] ?: uri

    fun addDirectory(parentUri: String, name: String): String {
        require(nodes[parentUri]?.isDirectory == true) { "parent missing: $parentUri" }
        val uri = childUri(parentUri, name)
        nodes[uri] = Node(name, isDirectory = true, mime = "vnd.android.document/directory")
        parents[uri] = parentUri
        return uri
    }

    /** Create nested directories under [rootUri] and return the deepest URI. */
    fun addDirectories(rootUri: String, path: String): String {
        var current = rootUri
        for (segment in path.split('/').filter { it.isNotEmpty() }) {
            val existing = findChild(current, segment)
            current = if (existing != null && existing.isDirectory) {
                existing.uri
            } else {
                addDirectory(current, segment)
            }
        }
        return current
    }

    fun addFile(
        parentUri: String,
        name: String,
        bytes: ByteArray,
        mime: String? = null,
    ): String {
        require(nodes[parentUri]?.isDirectory == true) { "parent missing: $parentUri" }
        val uri = childUri(parentUri, name)
        nodes[uri] = Node(name, isDirectory = false, bytes = bytes.copyOf(), mime = mime)
        parents[uri] = parentUri
        return uri
    }

    fun bytesOf(uri: String): ByteArray? = nodes[uri]?.takeIf { !it.isDirectory }?.bytes?.copyOf()

    fun childNames(parentUri: String): List<String> =
        nodes.entries.filter { parents[it.key] == parentUri }.map { it.value.name }

    fun allUris(): List<String> = nodes.keys.toList()

    private fun childUri(parentUri: String, name: String): String {
        val parsed = SafUriIdentity.parse(parentUri)
        return when (parsed) {
            is SafUriIdentity.TreeRoot ->
                SafUriIdentity.buildTreeDocumentUri(parsed.authority, parsed.treeId, "${parsed.treeId}/$name")
            is SafUriIdentity.TreeDocument ->
                SafUriIdentity.buildTreeDocumentUri(parsed.authority, parsed.treeId, "${parsed.docId}/$name")
            else -> parentUri.trimEnd('/') + "/" + name
        }
    }

    private fun requireNode(uri: String): Node =
        nodes[resolve(uri)] ?: throw DocumentIoException("文档不存在：$uri")

    override fun exists(uri: String): Boolean = nodes.containsKey(resolve(uri))

    override fun isDirectory(uri: String): Boolean = nodes[resolve(uri)]?.isDirectory ?: false

    override fun listChildren(dirUri: String): List<DocEntry> {
        val resolved = resolve(dirUri)
        if (failList(resolved)) throw DocumentIoException("模拟读取目录失败")
        val dir = nodes[resolved] ?: throw DocumentIoException("目录不存在：$dirUri")
        if (!dir.isDirectory) throw DocumentIoException("不是目录：$dirUri")
        return nodes.entries
            .filter { parents[it.key] == resolved }
            .map { (uri, node) -> DocEntry(uri, node.name, node.isDirectory, node.mime) }
    }

    override fun findChild(dirUri: String, name: String): DocEntry? =
        try {
            listChildren(dirUri).firstOrNull { it.name == name }
        } catch (_: Exception) {
            null
        }

    override fun displayName(uri: String): String {
        val resolved = resolve(uri)
        if (failDisplayName(resolved)) throw DocumentIoException("模拟读取文件名失败")
        return requireNode(resolved).name
    }

    override fun sizeBytes(uri: String): Long? {
        val node = nodes[resolve(uri)] ?: return null
        return if (node.isDirectory) null else node.bytes.size.toLong()
    }

    override fun readBytes(uri: String, maxBytes: Int): ByteArray {
        readCalls.add(uri)
        if (failRead(resolve(uri))) throw DocumentIoException("模拟读取失败")
        val node = requireNode(uri)
        if (node.isDirectory) throw DocumentIoException("不能读取目录：$uri")
        if (node.bytes.size > maxBytes) throw DocumentIoException("音频文件过大")
        return node.bytes.copyOf()
    }

    override fun createDocument(parentUri: String, displayName: String, mimeType: String): String? {
        val resolvedParent = resolve(parentUri)
        createCalls.add("$parentUri/$displayName")
        if (failCreate(resolvedParent, displayName)) throw DocumentIoException("模拟创建失败")
        val parent = nodes[resolvedParent] ?: return null
        if (!parent.isDirectory) return null
        val uri = childUri(resolvedParent, displayName)
        if (nodes.containsKey(uri)) return null
        nodes[uri] = Node(displayName, isDirectory = false, mime = mimeType)
        parents[uri] = resolvedParent
        return uri
    }

    override fun writeBytes(uri: String, bytes: ByteArray) {
        val resolved = resolve(uri)
        writeCalls.add(resolved)
        if (failWrite(resolved, bytes)) throw DocumentIoException("模拟写入失败")
        val node = requireNode(resolved)
        if (node.isDirectory) throw DocumentIoException("不能写入目录：$uri")
        node.bytes = transformWrite(resolved, bytes).copyOf()
    }

    override fun rename(uri: String, newDisplayName: String): String? {
        val resolved = resolve(uri)
        if (failRename(resolved, newDisplayName)) return null
        val node = nodes[resolved] ?: return null
        val parent = parents[resolved] ?: return null
        val uri = resolved
        val newUri = childUri(parent, newDisplayName)
        if (newUri == uri) {
            nodes[uri] = node.copy(name = newDisplayName)
            return uri
        }
        if (nodes.containsKey(newUri)) return null
        aliasToCanonical.entries.removeAll { it.value == uri }
        if (node.isDirectory) {
            // Rename subtree URIs.
            val affected = nodes.keys.filter { it == uri || it.startsWith("$uri/") }
            for (old in affected) {
                val n = nodes.remove(old)!!
                val newKey = newUri + old.removePrefix(uri)
                nodes[newKey] = n
                parents[newKey] = parents.remove(old)!!
                if (old != uri) {
                    val kids = parents.keys.filter { parents[it] == old }.toList()
                    for (kid in kids) {
                        // parents map already moved old->new; fix children references below
                    }
                }
            }
            // Rewrite parents pointing to renamed subtree nodes.
            val oldPrefix = "$uri/"
            val updated = HashMap<String, String>()
            for ((child, p) in parents) {
                updated[child] = if (p.startsWith(oldPrefix)) newUri + p.removePrefix(uri) else p
            }
            parents.clear()
            parents.putAll(updated)
            nodes[newUri] = nodes.getValue(newUri).copy(name = newDisplayName)
            return newUri
        }
        nodes.remove(uri)
        nodes[newUri] = node.copy(name = newDisplayName)
        parents.remove(uri)
        parents[newUri] = parent
        return newUri
    }

    override fun delete(uri: String): Boolean {
        val resolved = resolve(uri)
        if (failDelete(resolved)) return false
        if (!nodes.containsKey(resolved)) return false
        val affected = nodes.keys.filter { it == resolved || it.startsWith("$resolved/") }.toList()
        for (key in affected) {
            nodes.remove(key)
            parents.remove(key)
            aliasToCanonical.entries.removeAll { it.value == key }
        }
        return true
    }

    override fun parentOf(uri: String): String? = parents[resolve(uri)]

    override fun canonicalUri(uri: String): String = aliasToCanonical[uri] ?: uri
}

/** Synthetic audio fixtures (no copyrighted/real audio bytes). */
object AudioFixtures {

    val PNG_1X1: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
        0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
        0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
        0x42, 0x60, 0x82.toByte(),
    )

    val JPEG: ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 'J'.code.toByte(),
        'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x00,
        0x01, 0x00, 0x00, 0xFF.toByte(), 0xD9.toByte(),
    )

    private fun ByteArrayOutputStream.be32(value: Int) {
        write((value ushr 24) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 8) and 0xFF)
        write(value and 0xFF)
    }

    private fun ByteArrayOutputStream.be24(value: Int) {
        write((value ushr 16) and 0xFF)
        write((value ushr 8) and 0xFF)
        write(value and 0xFF)
    }

    private fun ByteArrayOutputStream.le32(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }

    private fun ByteArrayOutputStream.le16(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.be16(value: Int) {
        write((value ushr 8) and 0xFF)
        write(value and 0xFF)
    }

    private fun ascii(text: String): ByteArray = text.toByteArray(StandardCharsets.ISO_8859_1)

    // --------------------------------------------------------------------
    // ID3 frames (hand-built so tests can produce mislabeled legacy encodings)
    // --------------------------------------------------------------------

    fun id3TextFrame(
        id: String,
        encoding: Int,
        rawTextBytes: ByteArray,
        version: Int = 3,
    ): ByteArray {
        val payload = byteArrayOf(encoding.toByte()) + rawTextBytes
        val out = ByteArrayOutputStream()
        out.write(ascii(id))
        if (version == 4) {
            val size = payload.size
            out.write((size ushr 21) and 0x7F)
            out.write((size ushr 14) and 0x7F)
            out.write((size ushr 7) and 0x7F)
            out.write(size and 0x7F)
        } else {
            out.be32(payload.size)
        }
        out.write(0)
        out.write(0)
        out.write(payload)
        return out.toByteArray()
    }

    fun id3Utf16Text(text: String): ByteArray {
        val le = text.toByteArray(StandardCharsets.UTF_16LE)
        return byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + le
    }

    fun id3UsltFrame(encoding: Int, text: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ascii("USLT"))
        val payload = ByteArrayOutputStream()
        payload.write(encoding)
        payload.write(ascii("eng"))
        payload.write(0)
        payload.write(0)
        if (encoding == 1) {
            payload.write(0xFF)
            payload.write(0xFE)
            payload.write(text.toByteArray(StandardCharsets.UTF_16LE))
        } else if (encoding == 3) {
            payload.write(text.toByteArray(StandardCharsets.UTF_8))
        } else {
            payload.write(text.toByteArray(StandardCharsets.ISO_8859_1))
        }
        val bytes = payload.toByteArray()
        out.be32(bytes.size)
        out.write(0)
        out.write(0)
        out.write(bytes)
        return out.toByteArray()
    }

    fun id3ApicFrame(png: ByteArray, mime: String = "image/png"): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ascii("APIC"))
        val payload = ByteArrayOutputStream()
        payload.write(0) // ISO-8859-1 description
        payload.write(ascii(mime))
        payload.write(0)
        payload.write(3) // cover (front)
        payload.write(0) // empty description terminator
        payload.write(png)
        val bytes = payload.toByteArray()
        out.be32(bytes.size)
        out.write(0)
        out.write(0)
        out.write(bytes)
        return out.toByteArray()
    }

    fun id3v2(frames: List<ByteArray>, version: Int = 3): ByteArray {
        val body = ByteArrayOutputStream()
        for (frame in frames) body.write(frame)
        val bytes = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write(ascii("ID3"))
        out.write(version)
        out.write(0)
        out.write(0)
        out.write((bytes.size ushr 21) and 0x7F)
        out.write((bytes.size ushr 14) and 0x7F)
        out.write((bytes.size ushr 7) and 0x7F)
        out.write(bytes.size and 0x7F)
        out.write(bytes)
        return out.toByteArray()
    }

    /** Build an ID3v2 tag in the standard way used by the writer (UTF-16 text). */
    fun standardId3Tag(
        title: String,
        artist: String = "",
        album: String = "",
        lyrics: String = "",
        cover: ByteArray? = null,
        version: Int = 3,
    ): ByteArray {
        val frames = ArrayList<ByteArray>()
        frames.add(id3TextFrame("TIT2", 1, id3Utf16Text(title), version))
        if (artist.isNotEmpty()) frames.add(id3TextFrame("TPE1", 1, id3Utf16Text(artist), version))
        if (album.isNotEmpty()) frames.add(id3TextFrame("TALB", 1, id3Utf16Text(album), version))
        if (lyrics.isNotEmpty()) frames.add(id3UsltFrame(1, lyrics))
        if (cover != null) frames.add(id3ApicFrame(cover))
        return id3v2(frames, version)
    }

    // --------------------------------------------------------------------
    // MP3 (synthetic MPEG1 Layer III frames)
    // --------------------------------------------------------------------

    /**
     * Synthetic MP3: [frameCount] MPEG1 Layer III 128 kbps 44.1 kHz frames
     * (417 bytes each) + optional ID3v2 prefix + optional ID3v1 suffix.
     * Duration = frameCount * 1152 * 1000 / 44100 ms.
     */
    fun mp3(
        frameCount: Int = 20,
        id3: ByteArray? = null,
        id3v1Title: String? = null,
        id3v1Artist: String? = null,
        id3v1Album: String? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        if (id3 != null) out.write(id3)
        val frame = ByteArray(417)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte()
        frame[2] = 0x90.toByte()
        frame[3] = 0x00
        repeat(frameCount) { out.write(frame) }
        if (id3v1Title != null || id3v1Artist != null || id3v1Album != null) {
            val tag = ByteArray(128)
            System.arraycopy(ascii("TAG"), 0, tag, 0, 3)
            copyPadded(tag, 3, 30, id3v1Title ?: "")
            copyPadded(tag, 33, 30, id3v1Artist ?: "")
            copyPadded(tag, 63, 30, id3v1Album ?: "")
            out.write(tag)
        }
        return out.toByteArray()
    }

    fun mp3DurationMs(frameCount: Int): Long = frameCount * 1152L * 1000L / 44100L

    private fun copyPadded(target: ByteArray, offset: Int, length: Int, text: String) {
        val bytes = text.toByteArray(StandardCharsets.ISO_8859_1)
        val count = minOf(bytes.size, length)
        System.arraycopy(bytes, 0, target, offset, count)
    }

    fun gbk(text: String): ByteArray = text.toByteArray(Charset.forName("GBK"))

    fun mislabeledGbkWire(text: String): ByteArray = String(gbk(text), StandardCharsets.ISO_8859_1)
        .toByteArray(StandardCharsets.ISO_8859_1)

    fun mislabeledUtf8Wire(text: String): ByteArray =
        String(text.toByteArray(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1)
            .toByteArray(StandardCharsets.ISO_8859_1)

    // --------------------------------------------------------------------
    // FLAC
    // --------------------------------------------------------------------

    fun flac(
        title: String = "",
        artist: String = "",
        album: String = "",
        lyrics: String = "",
        durationMs: Long = 1000L,
        cover: ByteArray? = null,
        extraComments: Map<String, String> = emptyMap(),
        sampleRate: Int = 44100,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ascii("fLaC"))
        val totalSamples = (sampleRate.toLong() * durationMs / 1000L)
        val streamInfo = ByteArray(34)
        // min/max block size = 4096
        streamInfo[0] = 0x10
        streamInfo[1] = 0x00
        streamInfo[2] = 0x10
        streamInfo[3] = 0x00
        // min/max frame size = 0
        val packed = (sampleRate.toLong() shl 44) or
            (0L shl 41) or // channels - 1 = 0 (mono)
            ((16 - 1).toLong() shl 36) or
            totalSamples
        for (i in 0 until 8) {
            streamInfo[10 + i] = ((packed ushr (56 - i * 8)) and 0xFF).toByte()
        }
        writeFlacBlock(out, 0, streamInfo, last = false)

        val comments = LinkedHashMap<String, String>()
        comments.putAll(extraComments)
        if (title.isNotEmpty()) comments["TITLE"] = title
        if (artist.isNotEmpty()) comments["ARTIST"] = artist
        if (album.isNotEmpty()) comments["ALBUM"] = album
        if (lyrics.isNotEmpty()) comments["LYRICS"] = lyrics
        val commentBlock = encodeVorbisComment("test-vendor", comments.entries.map { "${it.key}=${it.value}" })
        writeFlacBlock(out, 4, commentBlock, last = cover == null)
        if (cover != null) {
            writeFlacBlock(out, 6, flacPictureBlock("image/png", cover), last = true)
        }
        // Fake audio payload bytes (not decoded by tests).
        out.write(ByteArray(32) { it.toByte() })
        return out.toByteArray()
    }

    private fun writeFlacBlock(out: ByteArrayOutputStream, type: Int, body: ByteArray, last: Boolean) {
        out.write((if (last) 0x80 else 0) or type)
        out.be24(body.size)
        out.write(body)
    }

    fun encodeVorbisComment(vendor: String, entries: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        val vendorBytes = vendor.toByteArray(StandardCharsets.UTF_8)
        out.le32(vendorBytes.size)
        out.write(vendorBytes)
        out.le32(entries.size)
        for (entry in entries) {
            val bytes = entry.toByteArray(StandardCharsets.UTF_8)
            out.le32(bytes.size)
            out.write(bytes)
        }
        return out.toByteArray()
    }

    fun flacPictureBlock(mime: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.be32(3) // front cover
        val mimeBytes = ascii(mime)
        out.be32(mimeBytes.size)
        out.write(mimeBytes)
        out.be32(0) // empty description
        out.be32(0) // width
        out.be32(0) // height
        out.be32(0) // depth
        out.be32(0) // colors
        out.be32(data.size)
        out.write(data)
        return out.toByteArray()
    }

    // --------------------------------------------------------------------
    // Ogg Vorbis / Opus
    // --------------------------------------------------------------------

    fun vorbisIdPacket(sampleRate: Int = 44100): ByteArray =
        ByteArrayOutputStream().apply {
            write(1)
            write(ascii("vorbis"))
            le32(0)
            write(1) // channels
            le32(sampleRate)
            le32(0)
            le32(128000)
            le32(0)
            write(0xB8)
            write(1) // framing
        }.toByteArray()

    fun vorbisCommentPacket(
        entries: List<String>,
        vendor: String = "test-vendor",
        framing: Boolean = true,
    ): ByteArray =
        ByteArrayOutputStream().apply {
            write(3)
            write(ascii("vorbis"))
            write(encodeVorbisComment(vendor, entries))
            if (framing) write(1) // framing
        }.toByteArray()

    fun vorbisSetupPacket(): ByteArray =
        byteArrayOf(5) + ascii("vorbis") + ByteArray(8) { it.toByte() }

    fun oggVorbis(
        title: String = "",
        artist: String = "",
        album: String = "",
        lyrics: String = "",
        cover: ByteArray? = null,
        sampleRate: Int = 44100,
        granule: Long = 44100L,
        serial: Long = 0x1234L,
    ): ByteArray {
        val idPacket = vorbisIdPacket(sampleRate)
        val comments = ArrayList<String>()
        if (title.isNotEmpty()) comments.add("TITLE=$title")
        if (artist.isNotEmpty()) comments.add("ARTIST=$artist")
        if (album.isNotEmpty()) comments.add("ALBUM=$album")
        if (lyrics.isNotEmpty()) comments.add("LYRICS=$lyrics")
        if (cover != null) {
            val b64 = Base64.getEncoder().encodeToString(flacPictureBlock("image/png", cover))
            comments.add("METADATA_BLOCK_PICTURE=$b64")
        }
        val commentPacket = vorbisCommentPacket(comments)
        val setupPacket = vorbisSetupPacket()
        return buildOggStream(
            serial = serial,
            idPacket = idPacket,
            commentPacket = commentPacket,
            setupPacket = setupPacket,
            isOpus = false,
            audioGranule = granule,
        )
    }

    fun oggOpus(
        title: String = "",
        artist: String = "",
        album: String = "",
        lyrics: String = "",
        granule: Long = 48000L,
        preSkip: Int = 0,
        serial: Long = 0x5678L,
    ): ByteArray {
        val head = ByteArrayOutputStream().apply {
            write(ascii("OpusHead"))
            write(1) // version
            write(1) // channels
            le16(preSkip)
            le32(48000)
            le16(0)
            write(0)
        }.toByteArray()
        val comments = ArrayList<String>()
        if (title.isNotEmpty()) comments.add("TITLE=$title")
        if (artist.isNotEmpty()) comments.add("ARTIST=$artist")
        if (album.isNotEmpty()) comments.add("ALBUM=$album")
        if (lyrics.isNotEmpty()) comments.add("LYRICS=$lyrics")
        val tagsPacket = ByteArrayOutputStream().apply {
            write(ascii("OpusTags"))
            write(encodeVorbisComment("test-vendor", comments))
        }.toByteArray()
        return buildOggStream(
            serial = serial,
            idPacket = head,
            commentPacket = tagsPacket,
            setupPacket = null,
            isOpus = true,
            audioGranule = granule,
        )
    }

    private fun buildOggStream(
        serial: Long,
        idPacket: ByteArray,
        commentPacket: ByteArray,
        setupPacket: ByteArray?,
        isOpus: Boolean,
        audioGranule: Long,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        var seq = 0L
        // BOS on the first page, EOS on the final audio page.
        out.write(oggPage(idPacket, serial, seq++, granule = 0L, headerType = 0x02))
        val headerPackets = if (setupPacket != null) listOf(commentPacket, setupPacket) else listOf(commentPacket)
        out.write(oggPagePackets(headerPackets, serial, seq++, granule = 0L, headerType = 0))
        out.write(oggPage(ByteArray(24) { (it * 3).toByte() }, serial, seq++, granule = audioGranule, headerType = 0x04))
        return out.toByteArray()
    }

    fun oggPage(
        payload: ByteArray,
        serial: Long,
        sequence: Long,
        granule: Long,
        headerType: Int,
    ): ByteArray = oggPagePackets(listOf(payload), serial, sequence, granule, headerType)

    /** One Ogg page carrying several complete packets with correct lacing. */
    fun oggPagePackets(
        packets: List<ByteArray>,
        serial: Long,
        sequence: Long,
        granule: Long,
        headerType: Int,
    ): ByteArray {
        val lacing = ArrayList<Int>()
        for (packet in packets) {
            var pos = 0
            while (pos < packet.size) {
                val seg = minOf(packet.size - pos, 255)
                lacing.add(seg)
                pos += seg
            }
            if (packet.isEmpty() || packet.size % 255 == 0) lacing.add(0)
        }
        val payload = concat(packets)
        val out = ByteArray(27 + lacing.size + payload.size)
        out[0] = 'O'.code.toByte()
        out[1] = 'g'.code.toByte()
        out[2] = 'g'.code.toByte()
        out[3] = 'S'.code.toByte()
        out[4] = 0
        out[5] = headerType.toByte()
        for (i in 0 until 8) out[6 + i] = ((granule ushr (i * 8)) and 0xFF).toByte()
        for (i in 0 until 4) out[14 + i] = ((serial ushr (i * 8)) and 0xFF).toByte()
        for (i in 0 until 4) out[18 + i] = ((sequence ushr (i * 8)) and 0xFF).toByte()
        out[26] = lacing.size.toByte()
        for (i in lacing.indices) out[27 + i] = lacing[i].toByte()
        System.arraycopy(payload, 0, out, 27 + lacing.size, payload.size)
        val crc = oggCrc(out)
        for (i in 0 until 4) out[22 + i] = ((crc ushr (i * 8)) and 0xFF).toByte()
        return out
    }

    private val OGG_CRC_TABLE = IntArray(256) { i ->
        var r = i shl 24
        for (bit in 0 until 8) {
            r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04C11DB7 else r shl 1
        }
        r
    }

    private fun oggCrc(page: ByteArray): Long {
        var crc = 0
        for (i in page.indices) {
            val b = if (i in 22..25) 0 else (page[i].toInt() and 0xFF)
            val index = ((crc ushr 24) xor b) and 0xFF
            crc = (crc shl 8) xor OGG_CRC_TABLE[index]
        }
        return crc.toLong() and 0xFFFFFFFFL
    }

    // --------------------------------------------------------------------
    // MP4 / M4A
    // --------------------------------------------------------------------

    fun mp4Box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        val total = 8 + payload.size
        out[0] = ((total ushr 24) and 0xFF).toByte()
        out[1] = ((total ushr 16) and 0xFF).toByte()
        out[2] = ((total ushr 8) and 0xFF).toByte()
        out[3] = (total and 0xFF).toByte()
        val typeBytes = type.toByteArray(StandardCharsets.ISO_8859_1)
        System.arraycopy(typeBytes, 0, out, 4, 4)
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    fun mp4DataBox(typeIndicator: Int, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.be32(typeIndicator)
        out.be32(0)
        out.write(value)
        return mp4Box("data", out.toByteArray())
    }

    fun mp4TextItem(key: String, text: String): ByteArray =
        mp4Box(key, mp4DataBox(1, text.toByteArray(StandardCharsets.UTF_8)))

    fun mp4(
        title: String = "",
        artist: String = "",
        album: String = "",
        lyrics: String = "",
        cover: ByteArray? = null,
        coverType: Int = 14,
        durationMs: Long = 4000L,
        withStco: Boolean = true,
    ): ByteArray {
        val ftyp = mp4Box("ftyp", ascii("M4A ") + byteArrayOf(0, 0, 0, 0) + ascii("isom") + ascii("mp42"))
        val mdatPayload = ByteArray(64) { (it * 7).toByte() }
        val mdat = mp4Box("mdat", mdatPayload)

        fun buildMoov(mdatPayloadOffset: Int): ByteArray {
            val mvhdPayload = ByteArray(100)
            // version/flags zero; timescale=1000 at offset 12; duration at 16
            mvhdPayload[14] = 0x03
            mvhdPayload[15] = 0xE8.toByte()
            val duration = durationMs.toInt()
            mvhdPayload[16] = ((duration ushr 24) and 0xFF).toByte()
            mvhdPayload[17] = ((duration ushr 16) and 0xFF).toByte()
            mvhdPayload[18] = ((duration ushr 8) and 0xFF).toByte()
            mvhdPayload[19] = (duration and 0xFF).toByte()
            val mvhd = mp4Box("mvhd", mvhdPayload)

            val items = ArrayList<ByteArray>()
            if (title.isNotEmpty()) items.add(mp4TextItem("\u00A9nam", title))
            if (artist.isNotEmpty()) items.add(mp4TextItem("\u00A9ART", artist))
            if (album.isNotEmpty()) items.add(mp4TextItem("\u00A9alb", album))
            if (lyrics.isNotEmpty()) items.add(mp4TextItem("\u00A9lyr", lyrics))
            if (cover != null) items.add(mp4Box("covr", mp4DataBox(coverType, cover)))
            val ilst = mp4Box("ilst", concat(items))
            val hdlrPayload = ByteArray(25)
            System.arraycopy(ascii("mdir"), 0, hdlrPayload, 8, 4)
            val hdlr = mp4Box("hdlr", hdlrPayload)
            val meta = mp4Box("meta", ByteArray(4) + hdlr + ilst)
            val udta = mp4Box("udta", meta)

            val trak = if (withStco) {
                val stcoPayload = ByteArrayOutputStream().apply {
                    be32(0)
                    be32(1)
                    be32(mdatPayloadOffset)
                }.toByteArray()
                val stco = mp4Box("stco", stcoPayload)
                val stbl = mp4Box("stbl", stco)
                val minf = mp4Box("minf", stbl)
                val mdia = mp4Box("mdia", minf)
                mp4Box("trak", mdia)
            } else {
                ByteArray(0)
            }
            return mp4Box("moov", mvhd + trak + udta)
        }

        val probeMoov = buildMoov(0)
        val mdatOffset = ftyp.size + probeMoov.size + 8
        val moov = buildMoov(mdatOffset)
        return ftyp + moov + mdat
    }

    private fun concat(parts: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return out.toByteArray()
    }

    // --------------------------------------------------------------------
    // WAV
    // --------------------------------------------------------------------

    fun wav(
        seconds: Float = 0.5f,
        sampleRate: Int = 8000,
        id3: ByteArray? = null,
        info: Map<String, String> = emptyMap(),
    ): ByteArray {
        val frames = (sampleRate * seconds).toInt()
        val dataLen = frames * 2
        val out = ByteArrayOutputStream()
        out.write(ascii("RIFF"))
        out.le32(36 + dataLen + (id3?.let { 8 + it.size + (it.size and 1) } ?: 0))
        out.write(ascii("WAVE"))
        out.write(ascii("fmt "))
        out.le32(16)
        out.le16(1)
        out.le16(1)
        out.le32(sampleRate)
        out.le32(sampleRate * 2)
        out.le16(2)
        out.le16(16)
        out.write(ascii("data"))
        out.le32(dataLen)
        for (i in 0 until frames) {
            val v = (Math.sin(i.toDouble() / sampleRate * 440.0 * Math.PI * 2) * 8000).toInt()
            out.le16(v and 0xFFFF)
        }
        if (info.isNotEmpty()) {
            val infoBody = ByteArrayOutputStream()
            infoBody.write(ascii("INFO"))
            val mapping = mapOf("title" to "INAM", "artist" to "IART", "album" to "IPRD")
            for ((key, value) in info) {
                val id = mapping[key] ?: continue
                val bytes = value.toByteArray(StandardCharsets.UTF_8) + byteArrayOf(0)
                infoBody.write(ascii(id))
                infoBody.le32(bytes.size)
                infoBody.write(bytes)
                if (bytes.size and 1 == 1) infoBody.write(0)
            }
            val body = infoBody.toByteArray()
            out.write(ascii("LIST"))
            out.le32(body.size)
            out.write(body)
        }
        if (id3 != null) {
            out.write(ascii("id3 "))
            out.le32(id3.size)
            out.write(id3)
            if (id3.size and 1 == 1) out.write(0)
        }
        return out.toByteArray()
    }

    /** Find the absolute file offset of the mdat payload in an MP4 byte array. */
    fun mp4MdatPayloadOffset(bytes: ByteArray): Int {
        var pos = 0
        while (pos + 8 <= bytes.size) {
            val size = ((bytes[pos].toLong() and 0xFF) shl 24) or
                ((bytes[pos + 1].toLong() and 0xFF) shl 16) or
                ((bytes[pos + 2].toLong() and 0xFF) shl 8) or
                (bytes[pos + 3].toLong() and 0xFF)
            val type = String(bytes, pos + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "mdat") return pos + 8
            if (size < 8) break
            pos += size.toInt()
        }
        return -1
    }

    fun mp4FirstStcoOffset(bytes: ByteArray): Int {
        val idx = indexOfAscii(bytes, "stco")
        if (idx < 0) return -1
        val payload = idx + 4 + 4 + 4 // type + version/flags + entry_count
        if (payload + 4 > bytes.size) return -1
        return ((bytes[payload].toInt() and 0xFF) shl 24) or
            ((bytes[payload + 1].toInt() and 0xFF) shl 16) or
            ((bytes[payload + 2].toInt() and 0xFF) shl 8) or
            (bytes[payload + 3].toInt() and 0xFF)
    }

    fun indexOfAscii(bytes: ByteArray, needle: String): Int {
        val target = needle.toByteArray(StandardCharsets.ISO_8859_1)
        outer@ for (i in 0..bytes.size - target.size) {
            for (j in target.indices) {
                if (bytes[i + j] != target[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
