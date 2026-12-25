package com.example.telegramstorage.ui.release

import com.example.telegramstorage.ui.Undo
import com.example.telegramstorage.ui.haptics.Haptics
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.content.res.ColorStateList
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.ui.settings.SettingsRowView
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputLayout
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.data.TelegramRepository.VerificationResult
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.release.DeviceRiskScanner
import com.example.telegramstorage.release.LibraryMetadataStore
import com.example.telegramstorage.release.RecoveryBundleCodec
import com.example.telegramstorage.release.RecycleBinStore
import com.example.telegramstorage.release.RemoteLockProtocol
import com.example.telegramstorage.release.RemoteLockSecretStore
import com.example.telegramstorage.release.UploadPolicy
import com.example.telegramstorage.ui.applySystemBarPadding
import com.example.telegramstorage.ui.detail.FileDetailActivity
import com.example.telegramstorage.vault.UnlockResult
import com.example.telegramstorage.vault.VaultCrypto
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.VaultPolicy
import com.example.telegramstorage.vault.VaultStore
import com.example.telegramstorage.vault.hardenPassphraseInput
import com.example.telegramstorage.vault.secureVaultWindow
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.telegramstorage.ui.showFromTap

/** Combined Releases 3–5 tools: recovery/security, reliability, and daily library organization. */
@AndroidEntryPoint
class ReleaseHubActivity : AppCompatActivity() {
    @Inject lateinit var repository: TelegramRepository
    @Inject lateinit var metadata: LibraryMetadataStore
    @Inject lateinit var recycleBin: RecycleBinStore
    @Inject lateinit var keyManager: VaultKeyManager
    @Inject lateinit var vaultStore: VaultStore
    @Inject lateinit var vaultCrypto: VaultCrypto
    @Inject lateinit var remoteSecrets: RemoteLockSecretStore

    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var searchBox: View
    private var visibleLimit = PAGE_SIZE
    private lateinit var status: TextView
    private lateinit var search: EditText
    private lateinit var fileListContainer: LinearLayout
    private lateinit var guestRow: SettingsRowView
    private var allFiles: List<TelegramFile> = emptyList()
    private var showFavoritesOnly = false
    private var searchDebounceJob: Job? = null

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) lifecycleScope.launch { exportRecoveryBundle(uri) }
    }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) askRecoverySecrets(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scroll = ScrollView(this).apply { isFillViewport = true }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(32))
        }
        scroll.addView(content)
        scroll.applySystemBarPadding()
        secureVaultWindow()
        setContentView(scroll)

        content.addView(
            ImageButton(this).apply {
                setImageResource(R.drawable.ic_line_back)
                imageTintList = ColorStateList.valueOf(getColor(R.color.v2_text))
                setBackgroundResource(R.drawable.bg_detail_btn)
                contentDescription = getString(R.string.cd_back)
                setPadding(dp(14), dp(14), dp(14), dp(14))
                scaleType = ImageView.ScaleType.FIT_CENTER
                setOnClickListener { finish() }
            },
            LinearLayout.LayoutParams(dp(48), dp(48)),
        )
        content.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(16), 0, dp(4))
                addView(
                    ImageView(this@ReleaseHubActivity).apply {
                        setImageResource(R.drawable.ic_line_shield)
                        imageTintList = ColorStateList.valueOf(getColor(R.color.v2_private))
                        setBackgroundResource(R.drawable.bg_lock_badge)
                        setPadding(dp(11), dp(11), dp(11), dp(11))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                    LinearLayout.LayoutParams(dp(48), dp(48)),
                )
                addView(
                    TextView(this@ReleaseHubActivity).apply {
                        text = "Recovery and security"
                        textSize = 24f
                        setTextColor(getColor(R.color.v2_text))
                        setTypeface(null, android.graphics.Typeface.BOLD)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) },
                )
            },
            matchWrap(),
        )
        status = addText("Loading your library\u2026", 14f, false)

        section("Protect your Vault", isPrivate = true)
        card(privateCard = true).apply {
            iconRow(R.drawable.ic_line_shield, true, "Security health check", "Vault state, encryption self-test, device warnings", ::runHealthCheck)
            iconRow(R.drawable.ic_line_lock, true, "Change passphrase", "Your files are not re-encrypted", ::showChangePassphraseDialog)
            guestRow = iconRow(R.drawable.ic_line_fingerprint, true, "Guest mode", null, ::toggleGuestMode)
            iconRow(R.drawable.ic_line_hash, true, "Pair remote lock", "Share one code between your phones", ::pairRemoteLock)
            iconRow(R.drawable.ic_line_send, true, "Lock my other phones", "Sends a signed command to Saved Messages", ::sendRemoteLock)
        }
        renderGuestMode()

        section("Back up and restore", isPrivate = true)
        card(privateCard = true).apply {
            iconRow(R.drawable.ic_line_cloud, true, "Back up Vault index", "Encrypted copy in your Telegram", ::confirmBackupVaultToTelegram)
            iconRow(R.drawable.ic_line_download, true, "Restore from Telegram", "Needs your recovery code", ::restoreVaultFromTelegram)
            iconRow(R.drawable.ic_line_doc, true, "Save offline recovery file", "Encrypted file you keep yourself", ::confirmOfflineExport)
            iconRow(R.drawable.ic_line_copy, true, "Move to a new phone", "Export or import a recovery bundle", ::showRecoveryActions)
            iconRow(R.drawable.ic_line_sparkle, true, "Test the backup", "Checks the Vault index without changing anything", ::restoreDrill)
        }

        section("Look after your files")
        card().apply {
            iconRow(R.drawable.ic_line_trash, false, "Recycle bin", "Files are kept for 30 days", ::showRecycleBin)
            iconRow(R.drawable.ic_line_star, false, "Verify stored files", "Downloads and checks each file", ::verifyFiles)
            iconRow(R.drawable.ic_line_copy, false, "Find duplicates", "Review copies before removing any", ::reviewDuplicates)
            iconRow(R.drawable.ic_line_image, false, "Free up preview cache", "Clears downloaded previews from this phone", ::freePreviewCache)
            iconRow(R.drawable.ic_line_folder, false, "Large files", "How splitting works today", ::showSplitStatus)
            val charging = SwitchMaterial(this@ReleaseHubActivity).apply {
                text = "Upload only while charging"
                setTextColor(getColor(R.color.v2_text))
                textSize = 16f
                minHeight = dp(64)
                setPadding(dp(18), 0, dp(18), 0)
                isChecked = UploadPolicy.chargingOnly(this@ReleaseHubActivity)
                setOnCheckedChangeListener { _, checked ->
                    UploadPolicy.setChargingOnly(this@ReleaseHubActivity, checked)
                    com.example.telegramstorage.upload.UploadWorker.schedule(this@ReleaseHubActivity, replace = false)
                    com.example.telegramstorage.backup.AutoBackup.onNetworkPolicyChanged(this@ReleaseHubActivity)
                }
            }
            addDivided(charging)
        }

        section("Your files")
        card().apply {
            row("Show all files", null) { showList(favoritesOnly = false) }
            row("Show favorites", null) { showList(favoritesOnly = true) }
            iconRow(R.drawable.ic_line_hash, false, "Albums and tags", null, ::showAlbumsAndTags)
        }
        val (box, searchInput) = field("Search names, tags and albums", InputType.TYPE_CLASS_TEXT)
        searchBox = box
        search = searchInput.apply { setSingleLine(true) }
        content.addView(searchBox, matchWrap().apply { topMargin = dp(12) })
        search.addTextChangedListener(SimpleTextWatcher {
            searchDebounceJob?.cancel()
            searchDebounceJob = lifecycleScope.launch {
                delay(200L)
                visibleLimit = PAGE_SIZE
                renderFiles()
            }
        })
        fileListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(fileListContainer, matchWrap())
    }

    override fun onResume() {
        super.onResume()
        if (::fileListContainer.isInitialized) lifecycleScope.launch {
            allFiles = withContext(Dispatchers.IO) { repository.allFiles().first() }
            purgeExpiredItems()
            val binCount = withContext(Dispatchers.IO) { recycleBin.all().size }
            status.text = "${allFiles.size} files · $binCount in recycle bin"
            renderFiles()
        }
    }

    private fun addText(value: String, size: Float, bold: Boolean): TextView = TextView(this).also {
        it.text = value
        it.textSize = size
        it.setTextColor(getColor(if (bold) R.color.v2_text else R.color.v2_muted))
        if (bold) it.setTypeface(null, android.graphics.Typeface.BOLD)
        it.setPadding(0, dp(4), 0, dp(4))
        content.addView(it, matchWrap())
    }

    private fun section(name: String, isPrivate: Boolean = false) {
        val label = addText(name, 16f, true)
        label.setPadding(dp(4), dp(24), 0, dp(8))
        if (isPrivate) label.setTextColor(getColor(R.color.v2_private))
    }

    /** A glass panel that holds one group of rows. */
    private fun card(privateCard: Boolean = false) = LinearLayout(this).also {
        it.orientation = LinearLayout.VERTICAL
        it.setBackgroundResource(if (privateCard) R.drawable.bg_card_private else R.drawable.bg_card_v2)
        content.addView(it, matchWrap())
    }

    private fun LinearLayout.addDivided(child: View) {
        if (childCount > 0) {
            addView(
                View(context).apply { setBackgroundColor(getColor(R.color.v2_divider_hair)) },
                LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(if ((child as? SettingsRowView)?.hasIcon == true) 70 else 18); marginEnd = dp(18) },
            )
        }
        addView(child, matchWrap())
    }

    /** A row with a leading icon tile; lilac when it belongs to the Vault, peach otherwise. */
    private fun LinearLayout.iconRow(icon: Int, isPrivate: Boolean, title: String, subtitle: String?, run: () -> Unit) =
        row(title, subtitle, run).also { it.setIcon(icon, isPrivate) }

    private fun LinearLayout.row(title: String, subtitle: String?, run: () -> Unit) = SettingsRowView(context).also {
        it.title = title
        it.text = subtitle
        it.setOnClickListener { run() }
        addDivided(it)
    }

    private fun renderGuestMode() {
        val on = getSharedPreferences("guest_mode", MODE_PRIVATE).getBoolean("enabled", false)
        guestRow.text = if (on) "On \u00b7 the Vault shortcut is hidden" else "Off \u00b7 locks the Vault and hides its shortcut"
    }

    /** A rounded text field; [secret] ones get a show/hide eye. */
    private fun field(hint: String, type: Int, secret: Boolean = false): Pair<TextInputLayout, EditText> {
        val themed = ContextThemeWrapper(this, R.style.ThemeOverlay_V2_Dialog)
        val box = LayoutInflater.from(themed).inflate(R.layout.dialog_field, null) as TextInputLayout
        box.hint = hint
        val input = box.editText!!
        input.inputType = type
        if (secret) box.endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        return box to input
    }

    private fun secretField(hint: String) =
        field(hint, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, secret = true)

    /** The body of a dialog with fields, lined up with the dialog's title. */
    private fun dialogBody(vararg fields: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(12), dp(24), 0)
        fields.forEachIndexed { index, view -> addView(view, matchWrap().apply { if (index > 0) topMargin = dp(12) }) }
    }

    private fun matchWrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** The list sits below the fold, so clear any search, redraw and scroll down to it. */
    private fun showList(favoritesOnly: Boolean) {
        showFavoritesOnly = favoritesOnly
        visibleLimit = PAGE_SIZE
        search.text?.clear()
        searchDebounceJob?.cancel()
        renderFiles { scroll.post { scroll.smoothScrollTo(0, searchBox.top) } }
    }

    private fun renderFiles(onDone: () -> Unit = {}) {
        if (!::fileListContainer.isInitialized) return
        val q = search.text?.toString()?.trim().orEmpty()
        lifecycleScope.launch {
            val filtered = withContext(Dispatchers.IO) {
                allFiles.filter { f ->
                    (q.isEmpty() || f.fileName.contains(q, true) ||
                        metadata.tags(f.id).any { it.contains(q, true) } ||
                        metadata.album(f.id)?.contains(q, true) == true) &&
                        (!showFavoritesOnly || metadata.isFavorite(f.id))
                }
            }
            fileListContainer.removeAllViews()
            if (filtered.isEmpty()) {
                val empty = TextView(this@ReleaseHubActivity).apply {
                    text = if (showFavoritesOnly) "No favorites yet" else "No matching files"
                    setPadding(0, dp(10), 0, dp(10))
                }
                fileListContainer.addView(empty, matchWrap())
                onDone()
                return@launch
            }
            filtered.take(visibleLimit).forEach { file ->
                val isFav = metadata.isFavorite(file.id)
                val isVerified = metadata.verifiedAt(file.id) != null
                val card = LinearLayout(this@ReleaseHubActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), dp(12), dp(16), dp(4))
                    setBackgroundResource(R.drawable.bg_detail_tile)
                }
                val title = TextView(this@ReleaseHubActivity).apply {
                    text = "${if (isFav) "★ " else "☆ "}${if (isVerified) "✓ " else ""}${file.fileName}\n${android.text.format.Formatter.formatShortFileSize(this@ReleaseHubActivity, file.fileSize.coerceAtLeast(0L))} · ${file.category.label(resources)}"
                    textSize = 14f
                    setTextColor(getColor(R.color.v2_text))
                    setOnClickListener {
                        startActivity(Intent(this@ReleaseHubActivity, FileDetailActivity::class.java).putExtra("file_id", file.id))
                    }
                }
                card.addView(title, matchWrap())
                val controls = LinearLayout(this@ReleaseHubActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                }
                smallButton(if (isFav) "Unstar" else "Favorite") {
                    metadata.setFavorite(file.id, !metadata.isFavorite(file.id))
                    renderFiles()
                }.also { controls.addView(it) }
                smallButton("Tag / album") { editLabels(file) }.also { controls.addView(it) }
                smallButton("Trash") { trash(file) }.also { controls.addView(it) }
                card.addView(controls, matchWrap())
                fileListContainer.addView(card, matchWrap().apply { topMargin = dp(8) })
            }
            if (filtered.size > visibleLimit) {
                val left = filtered.size - visibleLimit
                fileListContainer.addView(
                    smallButton("Show more ($left left)") {
                        visibleLimit += PAGE_SIZE
                        renderFiles()
                    },
                    matchWrap(),
                )
            }
            onDone()
        }
    }

    private fun smallButton(label: String, run: () -> Unit) = MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
        text = label
        textSize = 14f
        isAllCaps = false
        setTextColor(getColor(R.color.v2_accent))
        minHeight = dp(48)
        minWidth = dp(48)
        setPadding(dp(10), 0, dp(10), 0)
        setOnClickListener { run() }
    }

    private fun editLabels(file: TelegramFile) {
        val (tagsBox, tags) = field("Tags, separated by commas", InputType.TYPE_CLASS_TEXT)
        tags.setText(metadata.tags(file.id).joinToString(", "))
        val (albumBox, album) = field("Album name (optional)", InputType.TYPE_CLASS_TEXT)
        album.setText(metadata.album(file.id).orEmpty())
        val box = dialogBody(tagsBox, albumBox)
        MaterialAlertDialogBuilder(this).setTitle("Organize file").setView(box)
            .setPositiveButton("Save") { _, _ ->
                metadata.setTags(file.id, tags.text.toString().split(',').map(String::trim))
                metadata.setAlbum(file.id, album.text.toString())
                renderFiles()
            }.setNegativeButton("Cancel", null).showFromTap()
    }

    /** Optimistic: the row leaves the list first, then it is saved; a failure puts it back. Undo is a snackbar, not a dialog. */
    private fun trash(file: TelegramFile) {
        Haptics.warning(window.decorView)
        val before = allFiles
        allFiles = allFiles.filterNot { it.id == file.id }
        renderFiles()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { recycleBin.put(file) }
                try {
                    repository.hideFromLibrary(file)
                } catch (e: Exception) {
                    // Roll back the bin entry if hiding from the library fails (P7-15).
                    withContext(Dispatchers.IO) { recycleBin.remove(file.id) }
                    throw e
                }
                val binCount = withContext(Dispatchers.IO) { recycleBin.all().size }
                status.text = "${allFiles.size} files · $binCount in recycle bin"
                Undo.show(this@ReleaseHubActivity, getString(R.string.undo_moved_one, file.fileName)) {
                    repository.undoTrash(listOf(file))
                    allFiles = before
                    renderFiles()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                allFiles = before
                renderFiles()
                Haptics.error(window.decorView)
                toast("Could not move file: ${e.message}")
            }
        }
    }

    private fun showRecycleBin() {
        lifecycleScope.launch {
            val items = withContext(Dispatchers.IO) { recycleBin.all() }
            if (items.isEmpty()) {
                toast("Recycle bin is empty")
                return@launch
            }
            val labels = items.map { "${it.file.fileName} · expires ${Date(it.expiresAt)}" }.toTypedArray()
            MaterialAlertDialogBuilder(this@ReleaseHubActivity).setTitle("Recycle bin · 30 days")
                .setItems(labels) { _, which ->
                    val item = items[which]
                    MaterialAlertDialogBuilder(this@ReleaseHubActivity).setTitle(item.file.fileName)
                        .setItems(arrayOf("Restore", "Delete permanently")) { _, action ->
                            if (action == 0) {
                                lifecycleScope.launch {
                                    try {
                                        repository.restoreFromRecycleBin(item.file)
                                        withContext(Dispatchers.IO) { recycleBin.remove(item.file.id) }
                                        allFiles = withContext(Dispatchers.IO) { repository.allFiles().first() }
                                        renderFiles()
                                        val binCount = withContext(Dispatchers.IO) { recycleBin.all().size }
                                        status.text = "${allFiles.size} files · $binCount in recycle bin"
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        toast("Restore failed: ${e.message}")
                                    }
                                }
                            } else {
                                // Require confirmation before permanent deletion (P7-30).
                                MaterialAlertDialogBuilder(this@ReleaseHubActivity)
                                    .setTitle("Delete permanently?")
                                    .setMessage("This removes \"${item.file.fileName}\" from Telegram and cannot be undone.")
                                    .setNegativeButton("Cancel", null)
                                    .setPositiveButton("Delete") { _, _ ->
                                        lifecycleScope.launch {
                                            try {
                                                repository.deleteFile(item.file)
                                                withContext(Dispatchers.IO) { recycleBin.remove(item.file.id) }
                                                allFiles = withContext(Dispatchers.IO) { repository.allFiles().first() }
                                                renderFiles()
                                                val binCount = withContext(Dispatchers.IO) { recycleBin.all().size }
                                                status.text = "${allFiles.size} files · $binCount in recycle bin"
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                toast("Delete failed: ${e.message}")
                                            }
                                        }
                                    }.showFromTap()
                            }
                        }.setNegativeButton("Cancel", null).showFromTap()
                }.setNegativeButton("Close", null).showFromTap()
        }
    }

    private suspend fun purgeExpiredItems() {
        val expired = withContext(Dispatchers.IO) { recycleBin.expired() }
        expired.forEach { item ->
            try {
                repository.deleteFile(item.file)
                withContext(Dispatchers.IO) { recycleBin.remove(item.file.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                /* keep until deletion is confirmed */
            }
        }
    }

    private fun reviewDuplicates() {
        // Respect Wi-Fi-only policy or warn on metered data before downloading up to 500 MiB (P7-16).
        if (NetworkPolicy.isWifiOnly(this) && !NetworkPolicy.isOnUnmeteredWifi(this)) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Scan duplicates on mobile data?")
                .setMessage("Duplicate verification downloads candidate files to compare hashes. Continue without unmetered Wi-Fi?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Continue") { _, _ -> runDuplicateScan() }
                .showFromTap()
            return
        }
        runDuplicateScan()
    }

    private fun runDuplicateScan() {
        lifecycleScope.launch {
            // Group-aware candidate selection: keep whole groups together instead of cutting a group in half (P7-16).
            val candidateGroups = allFiles
                .filter { it.fileSize in 1L..(50L * 1024 * 1024) }
                .groupBy { Triple(it.fileName.lowercase(), it.fileSize, it.category) }
                .values
                .filter { it.size > 1 }
            val candidates = mutableListOf<TelegramFile>()
            for (group in candidateGroups) {
                if (candidates.isNotEmpty() && candidates.size + group.size > 10) break
                candidates.addAll(group)
                if (candidates.size >= 10) break
            }
            if (candidates.size < 2) {
                toast("No same-name/same-size candidates found within the scan limit (10 files, 50 MiB each).")
                return@launch
            }
            status.text = "Checking ${candidates.size} possible duplicate files…"
            val hashes = linkedMapOf<String, MutableList<TelegramFile>>()
            candidates.forEach { file ->
                try {
                    val hash = repository.computeRemoteHash(file)
                    hashes.getOrPut(hash) { mutableListOf() }.add(file)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // skip unreachable candidate
                }
            }
            // Keep the oldest copy first and mark newer copies as extras to trash (P7-16).
            val groups = hashes.values.filter { it.size > 1 }.map { it.sortedBy(TelegramFile::uploadedAt) }
            status.text = "Duplicate scan complete · ${groups.size} confirmed groups"
            if (groups.isEmpty()) {
                toast("No confirmed duplicates found among the checked candidates.")
                return@launch
            }
            val labels = groups.map { "${it.size} copies · ${it.first().fileName}" }.toTypedArray()
            MaterialAlertDialogBuilder(this@ReleaseHubActivity).setTitle("Confirmed duplicate groups")
                .setItems(labels) { _, index ->
                    val group = groups[index]
                    MaterialAlertDialogBuilder(this@ReleaseHubActivity).setTitle("Review copies")
                        .setMessage(
                            "Keeping the oldest copy and moving ${group.size - 1} newer duplicate(s) to the recycle bin:\n\n" +
                                group.joinToString("\n\n") {
                                    "${it.fileName} · ${android.text.format.Formatter.formatShortFileSize(this@ReleaseHubActivity, it.fileSize.coerceAtLeast(0L))}"
                                },
                        )
                        .setPositiveButton("Move extra copies to recycle bin") { _, _ ->
                            lifecycleScope.launch {
                                var moved = 0
                                var failed = 0
                                for (file in group.drop(1)) {
                                    try {
                                        withContext(Dispatchers.IO) { recycleBin.put(file) }
                                        try {
                                            repository.hideFromLibrary(file)
                                            moved++
                                        } catch (e: Exception) {
                                            withContext(Dispatchers.IO) { recycleBin.remove(file.id) }
                                            throw e
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        failed++
                                    }
                                }
                                allFiles = withContext(Dispatchers.IO) { repository.allFiles().first() }
                                renderFiles()
                                val binCount = withContext(Dispatchers.IO) { recycleBin.all().size }
                                status.text = "${allFiles.size} files · $binCount in recycle bin"
                                toast(
                                    if (failed == 0) "Moved $moved duplicate(s) to recycle bin"
                                    else "Moved $moved duplicate(s); $failed failed",
                                )
                            }
                        }.setNegativeButton("Keep all", null).showFromTap()
                }.setNegativeButton("Close", null).showFromTap()
        }
    }

    private fun showAlbumsAndTags() {
        val albums = allFiles.mapNotNull { metadata.album(it.id) }.distinct().sorted()
        val tagged = allFiles.count { metadata.tags(it.id).isNotEmpty() }
        val favorites = allFiles.count { metadata.isFavorite(it.id) }
        MaterialAlertDialogBuilder(this).setTitle("Your library organization")
            .setMessage("Favorites: $favorites\nFiles with tags: $tagged\nAlbums: ${albums.size}\n\n${albums.joinToString("\n").ifBlank { "No albums yet. Use Tag / album on a file to create one." }}")
            .setPositiveButton("Show albums") { _, _ ->
                if (albums.isNotEmpty()) {
                    MaterialAlertDialogBuilder(this).setTitle("Albums").setItems(albums.toTypedArray()) { _, which ->
                        val albumFiles = allFiles.filter { metadata.album(it.id) == albums[which] }
                        val names = albumFiles.map { it.fileName }.toTypedArray()
                        MaterialAlertDialogBuilder(this).setTitle(albums[which]).setItems(names) { _, ix ->
                            startActivity(Intent(this, FileDetailActivity::class.java).putExtra("file_id", albumFiles[ix].id))
                        }.showFromTap()
                    }.showFromTap()
                } else {
                    toast("Create an album by assigning a name to a file.")
                }
            }.setNegativeButton("Close", null).showFromTap()
    }

    private fun verifyFiles() {
        MaterialAlertDialogBuilder(this).setTitle("Verify stored files")
            .setMessage("This may download many Telegram files and use significant data and time. Recompressed media photos and files without an original hash will be skipped.")
            .setNegativeButton("Cancel", null).setPositiveButton("Start") { _, _ -> runVerification() }.showFromTap()
    }

    private fun runVerification() {
        lifecycleScope.launch {
            var good = 0
            var bad = 0
            var unavailable = 0
            status.text = "Verifying remote files…"
            allFiles.forEach { file ->
                if (file.contentHash.isNullOrBlank()) {
                    unavailable++
                    return@forEach
                }
                try {
                    // Use tri-state remote verification so per-message MessagePhoto detection works regardless of current UploadFormat setting (P7-17).
                    when (repository.verifyRemoteFileResult(file)) {
                        VerificationResult.VERIFIED -> {
                            metadata.markVerified(file.id)
                            good++
                        }
                        VerificationResult.MISMATCH -> {
                            metadata.markUnverified(file.id)
                            bad++
                        }
                        VerificationResult.NOT_VERIFIABLE -> {
                            metadata.markChecked(file.id)
                            unavailable++
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    bad++
                }
            }
            status.text = "Verification complete · $good verified · $bad failed/unavailable · $unavailable without comparable hash"
            toast(status.text.toString())
        }
    }

    private fun restoreDrill() {
        lifecycleScope.launch {
            try {
                if (keyManager.state.value != VaultLockState.UNLOCKED) {
                    toast("Unlock Vault first")
                    return@launch
                }
                val sealed = vaultStore.exportSealedSnapshot()
                try {
                    // Read-only verification without mutating the live store (P7-14).
                    val verifiedCount = vaultStore.verifySealedSnapshot(sealed)
                    toast("Restore drill passed · $verifiedCount Vault entries authenticated")
                } finally {
                    sealed.fill(0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Restore drill failed: ${e.message}")
            }
        }
    }

    private fun exportRecoveryBundle(uri: Uri) {
        lifecycleScope.launch {
            try {
                if (keyManager.state.value != VaultLockState.UNLOCKED) {
                    toast("Unlock Vault before exporting")
                    return@launch
                }
                val header = keyManager.exportRecoveryHeader() ?: throw IllegalStateException("Vault header unavailable")
                var index: ByteArray? = null
                var bundle: ByteArray? = null
                try {
                    val sealedIndex = vaultStore.exportSealedSnapshot()
                    index = sealedIndex
                    val encodedBundle = RecoveryBundleCodec.encode(header, sealedIndex)
                    bundle = encodedBundle
                    // Use "wt" mode so overwriting an existing file truncates trailing bytes on Android 10+ (P7-31).
                    withContext(Dispatchers.IO) {
                        contentResolver.openOutputStream(uri, "wt")?.use { it.write(encodedBundle) }
                            ?: error("Could not create export file")
                    }
                    toast("Encrypted recovery bundle saved. Keep it offline and keep your recovery code separately.")
                } finally {
                    header.fill(0)
                    index?.fill(0)
                    bundle?.fill(0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Export failed: ${e.message}")
            }
        }
    }

    private fun confirmOfflineExport() {
        requirePassphraseConfirmation(
            title = "Confirm Vault passphrase",
            message = "Re-enter your Vault passphrase to export an encrypted offline recovery bundle.",
        ) {
            exportLauncher.launch("vault-recovery.vrb")
        }
    }

    private fun confirmBackupVaultToTelegram() {
        requirePassphraseConfirmation(
            title = "Back up encrypted Vault index",
            message = "Re-enter your Vault passphrase to upload an encrypted copy of your Vault index and wrapped key header to your private Vault channel.",
        ) {
            backupVaultToTelegram()
        }
    }

    private fun backupVaultToTelegram() {
        lifecycleScope.launch {
            try {
                if (keyManager.state.value != VaultLockState.UNLOCKED) {
                    toast("Unlock Vault before backing up")
                    return@launch
                }
                val header = keyManager.exportRecoveryHeader() ?: throw IllegalStateException("Vault header unavailable")
                var index: ByteArray? = null
                var bundle: ByteArray? = null
                try {
                    val sealedIndex = vaultStore.exportSealedSnapshot()
                    index = sealedIndex
                    val encodedBundle = RecoveryBundleCodec.encode(header, sealedIndex)
                    bundle = encodedBundle
                    repository.uploadVaultBackupBundle(encodedBundle)
                    toast("Encrypted Vault index backed up to your private Telegram Vault channel. Keep your recovery code offline.")
                } finally {
                    header.fill(0)
                    index?.fill(0)
                    bundle?.fill(0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Telegram backup failed: ${e.message}")
            }
        }
    }

    private fun restoreVaultFromTelegram() {
        lifecycleScope.launch {
            status.text = "Searching your private Telegram Vault channel for a backup…"
            try {
                val bundleBytes = repository.downloadLatestVaultBackupBundle()
                if (bundleBytes == null) {
                    status.text = "${allFiles.size} files"
                    toast("No encrypted Vault backup found in Telegram")
                    return@launch
                }
                status.text = "${allFiles.size} files"
                askRecoverySecretsForBytes(bundleBytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = "${allFiles.size} files"
                toast("Could not fetch Telegram backup: ${e.message}")
            }
        }
    }

    private fun requirePassphraseConfirmation(
        title: String,
        message: String,
        onVerified: () -> Unit,
    ) {
        if (keyManager.state.value != VaultLockState.UNLOCKED) {
            toast("Unlock Vault first")
            return
        }
        val (passBox, pass) = secretField("Vault passphrase")
        pass.hardenPassphraseInput(blockClipboard = true)
        val box = dialogBody(passBox)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setView(box)
            .setPositiveButton("Continue") { _, _ ->
                val passChars = CharArray(pass.text.length).also { pass.text.getChars(0, pass.text.length, it, 0) }
                pass.text.clear()
                lifecycleScope.launch {
                    try {
                        when (val result = keyManager.unlockWithPassphrase(passChars)) {
                            UnlockResult.Success -> onVerified()
                            UnlockResult.WrongPassphrase -> toast("Incorrect Vault passphrase")
                            is UnlockResult.Throttled -> toast("Wait ${(result.waitMs / 1000L).coerceAtLeast(1L)}s before trying again")
                            is UnlockResult.Failure -> toast(result.message)
                            else -> toast("Passphrase verification failed")
                        }
                    } finally {
                        passChars.fill('\u0000')
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.showFromTap()
    }

    private fun showChangePassphraseDialog() {
        if (!keyManager.isSetUp()) {
            toast("Set up the Vault first")
            return
        }
        val (currentBox, currentInput) = secretField("Current passphrase")
        val (newBox, newInput) = secretField("New passphrase (min ${VaultPolicy.MIN_PASSPHRASE_LENGTH} characters)")
        val (confirmBox, confirmInput) = secretField("Confirm new passphrase")
        listOf(currentInput, newInput, confirmInput).forEach { it.hardenPassphraseInput(blockClipboard = true) }
        val box = dialogBody(currentBox, newBox, confirmBox)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Change Vault passphrase")
            .setMessage("Re-wraps your Vault master key under the new passphrase without re-encrypting stored files. Your recovery code remains valid.")
            .setView(box)
            .setPositiveButton("Update") { _, _ ->
                val curChars = CharArray(currentInput.text.length).also { currentInput.text.getChars(0, currentInput.text.length, it, 0) }
                val newChars = CharArray(newInput.text.length).also { newInput.text.getChars(0, newInput.text.length, it, 0) }
                val confirmChars = CharArray(confirmInput.text.length).also { confirmInput.text.getChars(0, confirmInput.text.length, it, 0) }
                currentInput.text.clear()
                newInput.text.clear()
                confirmInput.text.clear()
                if (newChars.size < VaultPolicy.MIN_PASSPHRASE_LENGTH) {
                    curChars.fill('\u0000')
                    newChars.fill('\u0000')
                    confirmChars.fill('\u0000')
                    toast("New passphrase must be at least ${VaultPolicy.MIN_PASSPHRASE_LENGTH} characters")
                    return@setPositiveButton
                }
                if (!newChars.contentEquals(confirmChars)) {
                    curChars.fill('\u0000')
                    newChars.fill('\u0000')
                    confirmChars.fill('\u0000')
                    toast("New passphrases do not match")
                    return@setPositiveButton
                }
                confirmChars.fill('\u0000')
                lifecycleScope.launch {
                    try {
                        when (val result = keyManager.changePassphrase(curChars, newChars)) {
                            UnlockResult.Success -> toast("Vault passphrase updated without re-encrypting files")
                            UnlockResult.WrongPassphrase -> toast("Current passphrase is incorrect")
                            is UnlockResult.Throttled -> toast("Wait ${(result.waitMs / 1000L).coerceAtLeast(1L)}s before trying again")
                            is UnlockResult.Failure -> toast(result.message)
                            else -> toast("Could not update passphrase")
                        }
                    } finally {
                        curChars.fill('\u0000')
                        newChars.fill('\u0000')
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.showFromTap()
    }

    private fun showRecoveryActions() {
        MaterialAlertDialogBuilder(this).setTitle("New-phone recovery")
            .setMessage("On the old phone, export an encrypted recovery bundle or back up the encrypted Vault index to Telegram while Vault is unlocked. On the new phone, import it and enter both your Vault passphrase and recovery code.")
            .setPositiveButton("Import bundle file") { _, _ -> importLauncher.launch(arrayOf("application/octet-stream", "application/*", "*/*")) }
            .setNeutralButton("Export bundle") { _, _ -> confirmOfflineExport() }
            .setNegativeButton("Close", null).showFromTap()
    }

    private fun askRecoverySecrets(uri: Uri) {
        askRecoverySecretsInternal(uri = uri, preloadedBytes = null)
    }

    private fun askRecoverySecretsForBytes(bundleBytes: ByteArray) {
        askRecoverySecretsInternal(uri = null, preloadedBytes = bundleBytes)
    }

    private fun askRecoverySecretsInternal(uri: Uri?, preloadedBytes: ByteArray?) {
        val (passBox, pass) = secretField("Vault passphrase (or a new one)")
        pass.hardenPassphraseInput(blockClipboard = true)
        // Password + no-suggestions + no-personalized-learning flags (allow paste from password manager for recovery code).
        val (codeBox, code) = secretField("Recovery code")
        code.hardenPassphraseInput(blockClipboard = false)
        val box = dialogBody(passBox, codeBox)
        // Warn explicitly that restoring replaces any existing local Vault key on this phone (P7-13).
        val warning = if (keyManager.isSetUp()) {
            "Warning: restoring will replace any existing Vault key on this phone if recovery is permitted. The recovery code unwraps the backup key."
        } else {
            "The recovery code unwraps the Vault key. Enter your existing passphrase or choose a new one for this phone."
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Restore Vault")
            .setMessage(warning)
            .setView(box)
            .setPositiveButton("Restore") { _, _ ->
                val passChars = CharArray(pass.text.length).also { pass.text.getChars(0, pass.text.length, it, 0) }
                val codeChars = CharArray(code.text.length).also { code.text.getChars(0, code.text.length, it, 0) }
                pass.text.clear()
                code.text.clear()
                lifecycleScope.launch {
                    var bytes: ByteArray? = preloadedBytes
                    var bundle: com.example.telegramstorage.release.RecoveryBundle? = null
                    try {
                        if (bytes == null && uri != null) {
                            bytes = withContext(Dispatchers.IO) { readBoundedRecoveryFile(uri) }
                        }
                        val decoded = RecoveryBundleCodec.decode(bytes ?: error("Cannot read recovery bundle"))
                        bundle = decoded
                        val result = keyManager.restoreFromRecoveryHeader(decoded.wrappedKeyHeader, passChars, codeChars)
                        if (result == UnlockResult.Success) {
                            val count = vaultStore.importSealedSnapshot(decoded.sealedIndex)
                            toast("Vault restored · $count entries recovered")
                        } else {
                            toast("Restore failed: ${result.javaClass.simpleName}")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        toast("Restore failed: ${e.message}")
                    } finally {
                        passChars.fill('\u0000')
                        codeChars.fill('\u0000')
                        bytes?.fill(0)
                        bundle?.wrappedKeyHeader?.fill(0)
                        bundle?.sealedIndex?.fill(0)
                    }
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                preloadedBytes?.fill(0)
            }
            .setOnCancelListener {
                preloadedBytes?.fill(0)
            }
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.showFromTap()
    }

    private fun pairRemoteLock() {
        val alreadyPaired = remoteSecrets.pairingCode() != null
        val (codeBox, code) = secretField("Pairing code from your other phone")
        code.hardenPassphraseInput(blockClipboard = false)
        val box = dialogBody(codeBox)
        val promptDialog = MaterialAlertDialogBuilder(this).setTitle("Remote lock pairing")
            .setMessage((if (alreadyPaired) "This phone is already paired. " else "Not paired yet. ") + "Use the same pairing code on every device. It is stored encrypted on this phone; never post it in a public chat.")
            .setView(box)
            .setNeutralButton("Generate new code") { _, _ ->
                if (alreadyPaired) {
                    // Confirm before overwriting an existing pairing code (P7-11).
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Replace existing pairing code?")
                        .setMessage("Generating a new code will stop previously paired devices from locking this phone until they import the new code.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Replace") { _, _ -> generateAndShowPairingCode() }
                        .showFromTap()
                } else {
                    generateAndShowPairingCode()
                }
            }
            .setPositiveButton("Save code") { _, _ ->
                val entered = code.text.toString()
                code.text.clear()
                runCatching { remoteSecrets.setPairingCode(entered) }
                    .onSuccess { toast("Remote lock pairing saved") }
                    .onFailure { toast("Invalid pairing code") }
            }
            .setNegativeButton("Cancel", null)
            .create()
        promptDialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        promptDialog.showFromTap()
    }

    private fun generateAndShowPairingCode() {
        val generated = RemoteLockProtocol.newPairingCode()
        remoteSecrets.setPairingCode(generated)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("Pairing code · show once")
            .setMessage(generated)
            .setPositiveButton("Done", null)
            .create()
        // Protect the dialog's own window from screenshots and screen recordings (P7-11).
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.showFromTap()
    }

    private fun sendRemoteLock() {
        val code = remoteSecrets.pairingCode()
        if (code == null) {
            toast("Pair this phone with your other device first")
            return
        }
        MaterialAlertDialogBuilder(this).setTitle("Send remote lock?")
            .setMessage("A signed lock command will be sent to Saved Messages. Other online devices with the same pairing code will lock the Vault and wipe decrypted previews.")
            .setNegativeButton("Cancel", null).setPositiveButton("Send lock") { _, _ ->
                lifecycleScope.launch {
                    try {
                        repository.sendRemoteLockCommand(RemoteLockProtocol.createCommand(code))
                        toast("Remote lock command queued in Saved Messages")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        toast("Could not send command: ${e.message}")
                    }
                }
            }.showFromTap()
    }

    private fun toggleGuestMode() {
        val prefs = getSharedPreferences("guest_mode", MODE_PRIVATE)
        val next = !prefs.getBoolean("enabled", false)
        prefs.edit().putBoolean("enabled", next).apply()
        if (next) keyManager.lock()
        renderGuestMode()
        toast(if (next) "Guest mode on · Vault shortcut hidden" else "Guest mode off")
    }

    private fun runHealthCheck() {
        lifecycleScope.launch {
            val warnings = withContext(Dispatchers.IO) { DeviceRiskScanner.scan(this@ReleaseHubActivity) }
            val state = keyManager.state.value.name
            val unlocked = keyManager.state.value == VaultLockState.UNLOCKED
            val count = if (unlocked) runCatching { vaultStore.count() }.getOrNull()?.toString() ?: "unavailable" else "locked"
            val cryptoResult = if (unlocked) runCatching {
                val key = keyManager.currentKey() ?: error("Vault key unavailable")
                val plain = "vault-health-check".toByteArray(Charsets.UTF_8)
                val aad = "release-health-v1".toByteArray(Charsets.UTF_8)
                var sealed: ByteArray? = null
                var opened: ByteArray? = null
                try {
                    sealed = vaultCrypto.sealBlob(plain, key, aad)
                    val resultBytes = vaultCrypto.openBlob(sealed, key, aad)
                    opened = resultBytes
                    check(resultBytes.contentEquals(plain))
                } finally {
                    plain.fill(0)
                    aad.fill(0)
                    sealed?.fill(0)
                    opened?.fill(0)
                }
                "passed"
            }.getOrElse { "failed" } else "not run while locked"
            val signingSha256 = withContext(Dispatchers.IO) { DeviceRiskScanner.signingCertificateSha256(this@ReleaseHubActivity) }
            val report = buildString {
                append("Vault state: $state\nVault entries: $count\nCrypto self-test: $cryptoResult\nStrong biometric available: ${keyManager.biometricAvailable()}\n")
                if (!signingSha256.isNullOrBlank()) {
                    append("APK signing SHA-256:\n$signingSha256\n")
                }
                if (warnings.isEmpty()) append("No obvious device-risk indicators found.")
                else append("\nWarnings:\n• ").append(warnings.joinToString("\n• "))
                append("\n\nThese checks are best-effort; they cannot certify a device as malware-free or untampered.")
            }
            MaterialAlertDialogBuilder(this@ReleaseHubActivity).setTitle("Security health check").setMessage(report).setPositiveButton("OK", null).showFromTap()
        }
    }

    private fun freePreviewCache() {
        lifecycleScope.launch {
            try {
                val bytes = repository.clearPreviewCache() ?: 0L
                toast("Preview cache cleared · ${android.text.format.Formatter.formatShortFileSize(this@ReleaseHubActivity, bytes)}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Could not clear cache: ${e.message}")
            }
        }
    }

    private fun showSplitStatus() {
        MaterialAlertDialogBuilder(this).setTitle("Large-file splitting")
            .setMessage("A streaming split/reassembly helper is included and has a unit test. It is not yet connected to Telegram multipart upload/download manifests, so normal uploads still follow Telegram's existing per-file size limit.")
            .setPositiveButton("OK", null).showFromTap()
    }

    private fun readBoundedRecoveryFile(uri: Uri): ByteArray {
        val maxBytes = 64L * 1024 * 1024 + 32_768L
        val output = java.io.ByteArrayOutputStream()
        contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            try {
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= maxBytes) { "Recovery bundle is too large" }
                    output.write(buffer, 0, n)
                }
            } finally {
                buffer.fill(0)
            }
        } ?: error("Cannot read recovery bundle")
        return output.toByteArray()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}

private const val PAGE_SIZE = 150

private class SimpleTextWatcher(private val changed: () -> Unit) : android.text.TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = changed()
    override fun afterTextChanged(s: android.text.Editable?) = Unit
}
