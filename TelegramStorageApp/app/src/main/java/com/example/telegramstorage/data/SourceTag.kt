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

    /** Tags offered when a person picks one by hand. */
    val PRESETS = listOf(CAMERA, SCREENSHOTS, RECORDINGS, SNAPCHAT, WHATSAPP, INSTAGRAM, TELEGRAM, DOWNLOADS, DOCUMENTS)

    /** Stands for "files with no tag" in a list filter. Never stored. */
    const val UNTAGGED = "\u0000untagged"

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
        listOf("whatsapp image", "whatsapp video", "whatsapp audio", "whatsapp doc") to WHATSAPP,
    )

    /** WhatsApp saves "IMG-20260101-WA0007.jpg". */
    private val whatsappName = Regex("^(img|vid|aud|doc|ptt)-\\d{8}-wa\\d+", RegexOption.IGNORE_CASE)

    /** Phone cameras name files "IMG_2026...", "VID_...", "PXL_...", "DSC01234", "MVIMG_...". Only a last-resort hint. */
    private val cameraName = Regex("^(img|vid|pxl|mvimg|dsc|dscn|pano|burst)[_-]?\\d", RegexOption.IGNORE_CASE)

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
        if (whatsappName.containsMatchIn(name)) return WHATSAPP
        if (path == "documents" || path.startsWith("documents/")) return DOCUMENTS
        return leafLabel(folder) ?: if (cameraName.containsMatchIn(name)) CAMERA else null
    }

    /** A guess from the file name alone, for files uploaded before tags existed. Null when the name says nothing. */
    fun fromFileName(fileName: String?): String? = resolve(null, fileName)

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
     * [caption] with its "Source: ..." line replaced by [tag] (or removed when [tag] is null). The new line goes
     * just before the "SHA-256: ..." line when there is one, otherwise at the end. Other lines are kept as they are.
     */
    fun captionWithSource(caption: String?, tag: String?): String {
        val lines = caption.orEmpty().lines().filter { it.isNotBlank() && !it.startsWith("Source: ") }.toMutableList()
        val clean = clean(tag)
        if (clean != null) {
            val at = lines.indexOfFirst { it.startsWith("SHA-256: ") }
            val line = "Source: $clean"
            if (at >= 0) lines.add(at, line) else lines.add(line)
        }
        return lines.joinToString("\n")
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
