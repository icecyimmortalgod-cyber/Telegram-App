package com.example.telegramstorage.data

import org.drinkless.tdlib.TdApi

/** The main file inside a TDLib message content (document, video, or the largest photo size), or null. */
internal fun mainFileOf(content: TdApi.MessageContent?): TdApi.File? = when (content) {
    is TdApi.MessageDocument -> content.document?.document
    is TdApi.MessageVideo -> content.video?.video
    is TdApi.MessagePhoto -> photoSizes(content).lastOrNull()?.photo
    else -> null
}

/** Photo sizes sorted smallest to largest. */
internal fun photoSizes(content: TdApi.MessagePhoto): List<TdApi.PhotoSize> =
    content.photo?.sizes
        ?.filterNotNull()
        ?.sortedBy { it.width.toLong() * it.height.toLong() }
        .orEmpty()
