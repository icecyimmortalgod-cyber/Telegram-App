package com.example.telegramstorage.data

/**
 * Where a file came from on the phone ("Camera", "Screenshots", "Snapchat", "Downloads"...), worked out from
 * its folder and file name. Pure logic so it can be unit-tested without Android.
 */
object SourceTag {
    const val CAMERA = "Camera"
    const val SCREENSHOTS = "Screenshots"
    const val RECORDINGS = "Recordings"
    const val SNAPCHAT = "Snapchat"
    const val WHATSAPP = "WhatsApp"
    const val TELEGRAM = "Telegram"
    const val INSTAGRAM = "Instagram"
    const val DOWNLOADS = "Downloads"
    const val DOCUMENTS = "Documents"

    /** Longest tag kept; anything longer is cut so a caption line stays short. */
    const val MAX_LENGTH = 40

    /** Folder keywords in priority order: the first one found anywhere in the path wins. */
    private val folderRules = listOf(
        listOf("screenrecord", "screen record", "screen_record", "screen-record", "recordings", "recorder") to RECORDINGS,
        listOf("screenshot") to SCREENSHOTS,
        listOf("snapchat") to SNAPCHAT,
        listOf("whatsapp") to WHATSAPP,
        listOf("instagram") to INSTAGRAM,
        listOf("telegram") to TELEGRAM,
        listOf("camera", "dcim/100", "dcim/10") to CAMERA,
        listOf("download") to DOWNLOADS,
    )

    /** File-name keywords, used when the folder says nothing useful (for example a plain "Pictures" folder). */
    private val nameRules = listOf(
        listOf("screenrecord", "screen_record", "screen-record", "screen recording") to RECORDINGS,
        listOf("screenshot") to SCREENSHOTS,
        listOf("snapchat") to SNAPCHAT,
    )

    /** Folders too generic to be a useful tag on their own. */
    private val genericFolders = setOf(
        "", "dcim", "pictures", "movies", "music", "storage", "emulated", "0", "primary", "sdcard", "android", "media", "data",
    )

    /**
     * [folder] is a relative path such as "DCIM/Camera/" or "Pictures/Snapchat"; [fileName] may be null.
     * Returns a short label, or null when nothing sensible can be said.
     */
    fun resolve(folder: String?, fileName: String? = null): String? {
        val path = folder.orEmpty().replace('\\', '/').trim().trim('/').lowercase()
        folderRules.firstOrNull { (words, _) -> words.any { path.contains(it) } }?.let { return it.second }
        val name = fileName.orEmpty().lowercase()
        nameRules.firstOrNull { (words, _) -> words.any { name.contains(it) } }?.let { return it.second }
        if (path == "documents" || path.startsWith("documents/")) return DOCUMENTS
        return leafLabel(folder)
    }

    /** The last meaningful folder name, tidied up ("my_scans" becomes "My scans"), or null if it is generic. */
    private fun leafLabel(folder: String?): String? {
        val parts = folder.orEmpty().replace('\\', '/').split('/').map { it.trim() }.filter { it.isNotEmpty() }
        val leaf = parts.lastOrNull { it.lowercase() !in genericFolders } ?: return null
        val tidy = leaf.replace('_', ' ').replace(Regex("\\s+"), " ").trim()
        if (tidy.isEmpty()) return null
        return clean(tidy.replaceFirstChar { it.uppercase() })
    }

    /** One line, no control characters, at most [MAX_LENGTH] characters. Null when nothing is left. */
    fun clean(raw: String?): String? {
        val s = raw.orEmpty().filter { !it.isISOControl() }.trim().take(MAX_LENGTH).trim()
        return s.ifEmpty { null }
    }

    /**
     * Folder part of a Storage Access Framework document id such as "primary:DCIM/Camera/IMG_1.jpg".
     * Returns "DCIM/Camera" (the file name is dropped), or null if the id has no path.
     */
    fun folderOfDocumentId(documentId: String?): String? {
        val id = documentId.orEmpty()
        val path = id.substringAfter(':', "")
        if (path.isEmpty()) return null
        return path.substringBeforeLast('/', "").ifEmpty { null }
    }
}
