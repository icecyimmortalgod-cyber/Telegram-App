package com.example.telegramstorage.data

/**
 * The t.me link of a file's message in its private supergroup/channel, or null if [channelId] is
 * not a supergroup/channel (-100<id>) or [messageId] does not contain a valid server message id.
 *
 * TDLib shifts server message ids left by 20 bits (`messageId = serverId shl 20`), so the public
 * `t.me/c/<channel>/<msg>` URL must shift right by 20 bits to recover the server message id.
 */
internal fun messageLink(channelId: Long, messageId: Long): String? {
    val prefix = 1_000_000_000_000L
    if (channelId >= -prefix) return null
    val publicId = -channelId - prefix
    if (publicId <= 0L) return null
    val serverMessageId = messageId shr 20
    if (serverMessageId <= 0L) return null
    return "https://t.me/c/$publicId/$serverMessageId"
}
