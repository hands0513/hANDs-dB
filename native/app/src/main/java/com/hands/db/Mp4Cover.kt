package com.hands.db

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

// Embedded MP4 cover art (iTunes-style covr), written after muxing.
// MediaMuxer has no metadata-cover API, so we splice
// moov/udta/meta/ilst/covr/data(type=13 JPEG) into the finished file.
// Gallery/file-manager apps that read embedded artwork pick this up;
// players that extract a video frame still see the intro segment itself.
//
// Fast path: Android's muxer puts moov last, so we only rewrite the
// moov tail in place (no whole-file copy, chunk offsets untouched).
// Fallback: moov before mdat -> stream-copy to a temp file and shift
// stco/co64 chunk offsets by the moov size delta.

private class Mp4Box(val type: String, val start: Long, val size: Long, val header: Int)

private fun u32(b: ByteArray, off: Int): Long =
    ((b[off].toInt() and 0xFF).toLong() shl 24) or ((b[off + 1].toInt() and 0xFF).toLong() shl 16) or
        ((b[off + 2].toInt() and 0xFF).toLong() shl 8) or (b[off + 3].toInt() and 0xFF).toLong()

private fun putU32(b: ByteArray, off: Int, v: Long) {
    b[off] = (v shr 24).toByte(); b[off + 1] = (v shr 16).toByte()
    b[off + 2] = (v shr 8).toByte(); b[off + 3] = v.toByte()
}

private fun boxBytes(type: String, payload: ByteArray): ByteArray {
    val out = ByteArray(8 + payload.size)
    putU32(out, 0, out.size.toLong())
    type.toByteArray(Charsets.US_ASCII).copyInto(out, 4, 0, 4)
    payload.copyInto(out, 8)
    return out
}

private fun concat(parts: List<ByteArray>): ByteArray {
    val bos = ByteArrayOutputStream()
    for (p in parts) bos.write(p)
    return bos.toByteArray()
}

/** Parse child boxes inside [buf] starting at [from] (relative offsets). */
private fun children(buf: ByteArray, from: Int, to: Int): List<Mp4Box> {
    val list = ArrayList<Mp4Box>()
    var pos = from
    while (pos + 8 <= to) {
        var size = u32(buf, pos)
        var header = 8
        if (size == 1L) {
            if (pos + 16 > to) break
            size = (u32(buf, pos + 8) shl 32) or u32(buf, pos + 12)
            header = 16
        } else if (size == 0L) size = (to - pos).toLong()
        if (size < header || pos + size > to) break
        val type = String(buf, pos + 4, 4, Charsets.US_ASCII)
        list.add(Mp4Box(type, pos.toLong(), size, header))
        pos += size.toInt()
    }
    return list
}

private fun slice(buf: ByteArray, box: Mp4Box): ByteArray =
    buf.copyOfRange(box.start.toInt(), (box.start + box.size).toInt())

private fun covrBox(jpeg: ByteArray): ByteArray {
    val dataPayload = ByteArray(8 + jpeg.size)
    putU32(dataPayload, 0, 13) // data type 13 = JPEG
    putU32(dataPayload, 4, 0)  // locale
    jpeg.copyInto(dataPayload, 8)
    return boxBytes("covr", boxBytes("data", dataPayload))
}

private fun hdlrBox(): ByteArray {
    // full box + pre_defined + handler 'mdir' + 3 reserved + name\0
    val payload = ByteArray(4 + 4 + 4 + 12 + 1)
    "mdir".toByteArray(Charsets.US_ASCII).copyInto(payload, 8, 0, 4)
    return boxBytes("hdlr", payload)
}

/** Rebuild moov bytes with covr inserted (replacing any existing covr),
 *  preserving every other box verbatim. */
private fun moovWithCover(moov: ByteArray, jpeg: ByteArray): ByteArray {
    val moovKids = children(moov, 8, moov.size)
    val udta = moovKids.firstOrNull { it.type == "udta" }
    val udtaKids = if (udta != null)
        children(moov, udta.start.toInt() + udta.header, (udta.start + udta.size).toInt())
    else emptyList()
    val meta = udtaKids.firstOrNull { it.type == "meta" }
    // meta is a full box: 4 bytes version/flags before its children.
    val metaKids = if (meta != null)
        children(moov, meta.start.toInt() + meta.header + 4, (meta.start + meta.size).toInt())
    else emptyList()
    val ilst = metaKids.firstOrNull { it.type == "ilst" }
    val ilstKids = if (ilst != null)
        children(moov, ilst.start.toInt() + ilst.header, (ilst.start + ilst.size).toInt())
    else emptyList()

    val newIlst = boxBytes("ilst",
        concat(ilstKids.filter { it.type != "covr" }.map { slice(moov, it) } + covrBox(jpeg)))
    val metaParts = ArrayList<ByteArray>()
    metaParts.add(ByteArray(4)) // version/flags
    if (metaKids.none { it.type == "hdlr" }) metaParts.add(hdlrBox())
    for (k in metaKids) if (k.type != "ilst") metaParts.add(slice(moov, k))
    metaParts.add(newIlst)
    val newMeta = boxBytes("meta", concat(metaParts))
    val newUdta = boxBytes("udta",
        concat(udtaKids.filter { it.type != "meta" }.map { slice(moov, it) } + newMeta))
    return boxBytes("moov",
        concat(moovKids.filter { it.type != "udta" }.map { slice(moov, it) } + newUdta))
}

/** Shift stco/co64 entries by [delta] (moov grew before mdat). */
private fun shiftChunkOffsets(buf: ByteArray, from: Int, to: Int, delta: Long) {
    for (box in children(buf, from, to)) {
        val body = box.start.toInt() + box.header
        val end = (box.start + box.size).toInt()
        when (box.type) {
            "stco" -> {
                if (body + 8 > end) continue
                val count = u32(buf, body + 4).toInt()
                for (i in 0 until count) {
                    val off = body + 8 + i * 4
                    if (off + 4 > end) break
                    putU32(buf, off, u32(buf, off) + delta)
                }
            }
            "co64" -> {
                if (body + 8 > end) continue
                val count = u32(buf, body + 4).toInt()
                for (i in 0 until count) {
                    val off = body + 8 + i * 8
                    if (off + 8 > end) break
                    val v = (u32(buf, off) shl 32) or u32(buf, off + 4)
                    putU32(buf, off, (v + delta) shr 32)
                    putU32(buf, off + 4, v + delta)
                }
            }
            // container boxes worth descending into
            "trak", "mdia", "minf", "stbl", "edts", "dinf", "mvex", "moof", "traf" ->
                shiftChunkOffsets(buf, body, end, delta)
        }
    }
}

/** Inject [jpeg] as the MP4's embedded cover. Returns false (file left
 *  untouched where possible) on any structural surprise; never throws. */
fun injectMp4Cover(mp4: File, jpeg: ByteArray): Boolean {
    if (jpeg.isEmpty() || !mp4.isFile || mp4.length() < 16) return false
    return try {
        RandomAccessFile(mp4, "r").use { raf ->
            val fileLen = raf.length()
            val top = ArrayList<Mp4Box>()
            var pos = 0L
            val head = ByteArray(16)
            while (pos + 8 <= fileLen) {
                raf.seek(pos)
                raf.readFully(head, 0, 8)
                var size = u32(head, 0)
                var header = 8
                if (size == 1L) {
                    raf.readFully(head, 8, 8)
                    size = (u32(head, 8) shl 32) or u32(head, 12)
                    header = 16
                } else if (size == 0L) size = fileLen - pos
                if (size < header || pos + size > fileLen) break
                top.add(Mp4Box(String(head, 4, 4, Charsets.US_ASCII), pos, size, header))
                pos += size
            }
            val moov = top.firstOrNull { it.type == "moov" } ?: return false
            if (moov.size > 64L * 1024 * 1024) return false
            val moovBytes = ByteArray(moov.size.toInt())
            raf.seek(moov.start); raf.readFully(moovBytes)
            val newMoov = moovWithCover(moovBytes, jpeg)
            val moovIsLast = moov.start + moov.size >= fileLen
            if (moovIsLast) {
                // In-place tail rewrite: chunk offsets point into mdat
                // before moov, so growing moov shifts nothing.
                raf.close()
                RandomAccessFile(mp4, "rw").use { rw ->
                    rw.setLength(moov.start)
                    rw.seek(moov.start)
                    rw.write(newMoov)
                    rw.fd.sync()
                }
                true
            } else {
                val delta = newMoov.size.toLong() - moov.size
                if (delta != 0L) shiftChunkOffsets(newMoov, 8, newMoov.size, delta)
                val tmp = File(mp4.parentFile, mp4.name + ".cover.tmp")
                try {
                    BufferedOutputStream(FileOutputStream(tmp)).use { out ->
                        val buf = ByteArray(1 shl 20)
                        for (box in top) {
                            if (box.type == "moov") { out.write(newMoov); continue }
                            raf.seek(box.start)
                            var remain = box.size
                            while (remain > 0) {
                                val n = raf.read(buf, 0, minOf(buf.size.toLong(), remain).toInt())
                                if (n <= 0) throw IllegalStateException("short read")
                                out.write(buf, 0, n); remain -= n
                            }
                        }
                    }
                    raf.close()
                    if (!tmp.renameTo(mp4)) {
                        tmp.copyTo(mp4, overwrite = true); tmp.delete()
                    }
                    true
                } catch (e: Exception) {
                    try { tmp.delete() } catch (_: Exception) { }
                    throw e
                }
            }
        }
    } catch (_: Exception) {
        false
    }
}
