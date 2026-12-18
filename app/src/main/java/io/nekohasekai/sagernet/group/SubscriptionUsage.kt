package io.nekohasekai.sagernet.group

/** Missing usage is unknown. A reported zero and an exhausted quota both carry information. */
internal data class SubscriptionUsage(
    val used: Long?,
    val total: Long?,
    val expires: Long?
) {
    val remaining = if (used != null && total != null) (total - used).coerceAtLeast(0) else null
    val percent = if (used != null && total != null && total > 0)
        (used.toDouble() / total * 100).coerceIn(0.0, 100.0).toInt() else null

    companion object {
        private fun sum(first: Long, second: Long): Long? =
            if (first <= Long.MAX_VALUE - second) first + second else null

        fun parse(header: String?, bytesUsed: Long = 0, bytesRemaining: Long = 0, expiry: Int = 0): SubscriptionUsage {
            val fields = header.orEmpty().split(';', ',').associate {
                it.substringBefore('=').trim().lowercase() to
                    it.substringAfter('=', "").trim().toLongOrNull()?.takeIf { n -> n >= 0 }
            }
            val used = when {
                "upload" in fields || "download" in fields -> {
                    val up = fields.getOrDefault("upload", 0L)
                    val down = fields.getOrDefault("download", 0L)
                    if (up != null && down != null) sum(up, down) else null
                }
                bytesUsed > 0 || bytesRemaining > 0 -> bytesUsed.coerceAtLeast(0)
                else -> null
            }
            val total = if ("total" in fields) fields["total"]?.takeIf { it > 0 }
                else if (bytesRemaining > 0 && used != null) sum(used, bytesRemaining) else null
            val seconds = fields["expire"] ?: expiry.toLong()
            val expires = seconds.takeIf { it in 1..(Long.MAX_VALUE / 1000) }?.times(1000)
            return SubscriptionUsage(used, total, expires)
        }
    }
}
