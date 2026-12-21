package io.openorcha.mobile.ui

import io.openorcha.mobile.data.QaReads

/**
 * The screenshot files of Quality, kept by frame id while the app is open. A picture comes
 * through the signed-in client only (the same address as every other call) and is asked for
 * one time; a picture that was opened before still shows when the laptop cannot be reached.
 * The least recently used pictures leave when the held bytes pass [maxBytes].
 */
class QaFrameStore(private val reads: QaReads, private val maxBytes: Long = 48L * 1024 * 1024) {
    private val lock = Any()
    private val held = LinkedHashMap<String, ByteArray>(16, 0.75f, true)
    private var size = 0L

    fun cached(fid: String): ByteArray? = synchronized(lock) { held[fid] }

    /** The file of frame [fid]: from memory, else one GET /api/qa/frames/{fid}. A failure is not kept. */
    suspend fun bytes(fid: String): ByteArray {
        cached(fid)?.let { return it }
        val fresh = reads.frame(fid)
        synchronized(lock) {
            held.put(fid, fresh)?.let { size -= it.size }
            size += fresh.size
            val oldest = held.entries.iterator()
            while (size > maxBytes && held.size > 1 && oldest.hasNext()) {
                val entry = oldest.next()
                if (entry.key == fid) continue
                size -= entry.value.size
                oldest.remove()
            }
        }
        return fresh
    }
}
