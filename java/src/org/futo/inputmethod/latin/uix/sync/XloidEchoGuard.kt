package org.futo.inputmethod.latin.uix.sync

/**
 * Decides whether a clip is new or an echo. Clips received and clips sent are remembered
 * separately, so copying A, then B, then A again on one device still syncs all three.
 */
internal class XloidEchoGuard(
    private val ttlMs: Long,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val received = mutableMapOf<String, Long>()
    private val sent = mutableMapOf<String, Long>()
    private var current: String? = null

    /** A clip from another device is now on this clipboard. */
    @Synchronized
    fun markReceived(digest: String) {
        current = digest
        received[digest] = now() + ttlMs
    }

    /** Something was copied here and is being sent. */
    @Synchronized
    fun markSent(digest: String) {
        current = digest
        sent[digest] = now() + ttlMs
    }

    /** Checks and records in one step, so two events for the same clip cannot both send it. */
    @Synchronized
    fun trySend(digest: String): Boolean {
        prune()
        if (digest == current || digest in received) return false
        markSent(digest)
        return true
    }

    /** Checks and records in one step. False when the clip is already here or is our own. */
    @Synchronized
    fun tryApply(digest: String): Boolean {
        prune()
        if (digest == current || digest in sent) return false
        markReceived(digest)
        return true
    }

    private fun prune() {
        val time = now()
        received.values.removeAll { it <= time }
        sent.values.removeAll { it <= time }
    }

    companion object {
        /** Remote Desktop and other clipboard bridges change line endings on the way. */
        fun normalizeText(text: String): String =
            text.replace("\r\n", "\n").replace('\r', '\n').trimEnd('\u0000')
    }
}
