package com.example.telegramstorage.ui.detail

import com.example.telegramstorage.ui.Undo
import com.example.telegramstorage.ui.haptics.Haptics
import com.example.telegramstorage.ui.categoryItem
import com.example.telegramstorage.ui.showPickerSheet
import com.example.telegramstorage.ui.shareFile
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.PointF
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.webkit.MimeTypeMap
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.telegramstorage.R
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.SourceTag
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.data.ThumbnailLoader
import com.example.telegramstorage.data.messageLink
import com.example.telegramstorage.databinding.ActivityFileDetailBinding
import com.example.telegramstorage.ui.TouchFeedback
import com.example.telegramstorage.ui.UiText
import com.example.telegramstorage.ui.displayText
import com.example.telegramstorage.ui.viewer.ViewerActivity
import com.google.android.material.bottomsheet.BottomSheetBehavior
import dagger.hilt.android.AndroidEntryPoint
import java.text.DateFormat
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@AndroidEntryPoint
class FileDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityFileDetailBinding
    @Inject
    lateinit var repository: TelegramRepository
    @Inject
    lateinit var thumbnailLoader: ThumbnailLoader
    @Inject
    lateinit var vaultKeyManager: com.example.telegramstorage.vault.VaultKeyManager

    private var file: TelegramFile? = null
    private var downloadedPath: String? = null
    private lateinit var sheet: BottomSheetBehavior<View>
    private var wasDownloading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFileDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyInsets()

        binding.backButton.setOnClickListener { finish() }
        binding.moreButton.setOnClickListener { showMoreMenu(it) }
        binding.shareButton.setOnClickListener { file?.let { shareFile(it) } }
        binding.editChannelButton.setOnClickListener { file?.let { chooseChannel(it) } }
        binding.editSourceButton.setOnClickListener { file?.let { chooseSource(it) } }
        binding.favouriteButton.setOnClickListener {
            file?.let { f ->
                com.example.telegramstorage.data.Favourites.toggle(this, f)
                renderFavourite(f)
            }
        }
        binding.deleteButton.setOnClickListener { file?.let { trashWithUndo(it) } }
        binding.copyHashButton.setOnClickListener { copyHash() }

        if (savedInstanceState == null) TouchFeedback.recentTouch()?.let { growFrom(it) }

        val fileId = intent.getLongExtra("file_id", -1L)
        if (fileId == -1L) {
            Toast.makeText(this, R.string.error_unknown, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // Load file metadata.
        lifecycleScope.launch {
            repository.findById(fileId)?.let { f ->
                file = f
                repository.markOpened(f.id) // opening it here is what stops a file being "dusty"
                bindFile(f)
                watchDownloadProgress(f)
                // A download started before the screen was recreated (e.g. rotation) is still running.
                repository.activeDownload(f.id)?.let { awaitDownload(it, openAfter = false) }
            }
        }

        binding.cancelDownloadButton.setOnClickListener { file?.let { repository.cancelDownload(it.id) } }

        binding.downloadButton.setOnClickListener { download(openAfter = false) }

        // Open works in one tap: if the file isn't on the phone yet, download it first.
        binding.openButton.setOnClickListener {
            val path = downloadedPath
            if (path != null && repository.isAvailable(path)) openFile(path) else download(openAfter = true)
        }

        // Tap the big preview of a photo or video to view it in the app (zoom / play).
        val openViewer = View.OnClickListener {
            val f = file ?: return@OnClickListener
            if (f.isMedia) startActivity(Intent(this, ViewerActivity::class.java).putExtra("file_id", f.id))
        }
        binding.fileThumbnail.setOnClickListener(openViewer)
        binding.detailPlay.setOnClickListener(openViewer)

        binding.viewTelegramButton.setOnClickListener {
            val f = file ?: return@setOnClickListener
            val url = messageLink(f.channelId, f.messageId)
            if (url == null) {
                Toast.makeText(this, R.string.detail_cannot_open, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.detail_cannot_open, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** The screen fades in while it grows out of the spot that was tapped. */
    private fun growFrom(touch: PointF) {
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.tab_fade_in, R.anim.tab_hold)
        val root = binding.root
        OneShotPreDrawListener.add(root) {
            val origin = IntArray(2)
            root.getLocationOnScreen(origin)
            root.pivotX = touch.x - origin[0]
            root.pivotY = touch.y - origin[1]
            root.scaleX = 0.9f
            root.scaleY = 0.9f
            root.animate().scaleX(1f).scaleY(1f).setDuration(250L)
                .setInterpolator(DecelerateInterpolator(1.5f)).start()
        }
    }

    /**
     * Edge-to-edge on the dark screen: the header clears the status bar, the graphite panel is a bottom sheet that peeks
     * above the navigation bar and is dragged up (all details) or down (just the title and the actions).
     */
    private fun applyInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        sheet = BottomSheetBehavior.from(binding.detailPanel)
        sheet.state = BottomSheetBehavior.STATE_COLLAPSED
        val panelBottom = binding.detailPanel.paddingBottom
        val peekBase = resources.getDimensionPixelSize(R.dimen.detail_peek)
        ViewCompat.setOnApplyWindowInsetsListener(binding.detailRoot) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            binding.detailHeader.updatePadding(top = bars.top)
            binding.detailRoot.updatePadding(left = bars.left, right = bars.right)
            binding.detailPanel.updatePadding(bottom = panelBottom + bars.bottom)
            sheet.peekHeight = peekBase + bars.bottom
            binding.detailScroll.updatePadding(bottom = peekBase + bars.bottom) // the cards never hide behind the sheet
            fillWithPreview()
            insets
        }
        binding.detailRoot.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) fillWithPreview()
        }
        com.example.telegramstorage.ui.widget.TouchTargets.expand(binding.panelHandle) // a 4dp grip, a 48dp target
        binding.panelHandle.setOnClickListener {
            sheet.state = if (sheet.state == BottomSheetBehavior.STATE_EXPANDED) {
                BottomSheetBehavior.STATE_COLLAPSED
            } else {
                BottomSheetBehavior.STATE_EXPANDED
            }
        }
        // Back closes an open sheet first, then leaves the screen.
        val closeSheet = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                sheet.state = BottomSheetBehavior.STATE_COLLAPSED
            }
        }
        onBackPressedDispatcher.addCallback(this, closeSheet)
        sheet.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onStateChanged(bottomSheet: View, newState: Int) {
                closeSheet.isEnabled = newState == BottomSheetBehavior.STATE_EXPANDED
                if (newState == BottomSheetBehavior.STATE_EXPANDED || newState == BottomSheetBehavior.STATE_COLLAPSED) Haptics.snap(bottomSheet)
            }

            override fun onSlide(bottomSheet: View, slideOffset: Float) = Unit
        })
    }

    /** The preview takes all the room above the sheet, so no empty band is left between them. */
    private fun fillWithPreview() {
        binding.detailRoot.post {
            val density = resources.displayMetrics.density
            val overlap = (24 * density).toInt() // runs under the sheet's rounded corners
            val height = (binding.detailRoot.height - sheet.peekHeight + overlap).coerceAtLeast((240 * density).toInt())
            val params = binding.detailPreview.layoutParams
            if (params.height != height) {
                params.height = height
                binding.detailPreview.layoutParams = params
            }
        }
    }

    /** The "more" button: the same extra actions as a Home row (download, share link, keep forever, delete). */
    private fun showMoreMenu(anchor: View) {
        val f = file ?: return
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.recent_item_menu, popup.menu)
        popup.menu.findItem(R.id.action_keep).setTitle(if (f.keepForever) R.string.recent_unkeep else R.string.selection_keep)
        popup.menu.removeItem(R.id.action_favourite) // the star in the header does this here
        popup.menu.add(0, R.id.action_move_private, 100, R.string.move_private_action)
        popup.menu.add(0, R.id.action_move_vault, 101, R.string.move_vault_action)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_download -> download(openAfter = false)
                R.id.action_share_file -> shareFile(f)
                R.id.action_keep -> toggleKeep(f)
                R.id.action_delete -> trashWithUndo(f)
                R.id.action_move_private -> confirmMoveToPrivate(f)
                R.id.action_move_vault -> startMoveToVault(f)
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popup.show()
    }

    /** Asks once: the normal copy is deleted for good (not trashed) after the Private copy is confirmed. */
    private fun confirmMoveToPrivate(f: TelegramFile) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.move_private_title)
            .setMessage(R.string.move_private_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.move_private_confirm) { _, _ -> moveToPrivate(f) }
            .show()
    }

    private fun moveToPrivate(f: TelegramFile) {
        setBusy(true)
        // Generic text only: no file name in the toast or the undo bar.
        lifecycleScope.launch {
            try {
                repository.moveToPrivate(f)
                Toast.makeText(applicationContext, R.string.move_private_done, Toast.LENGTH_LONG).show()
                finish() // the row is gone from the list; Room invalidates the paged query
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setBusy(false)
                Toast.makeText(this@FileDetailActivity, e.displayText().resolve(this@FileDetailActivity), Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---- Move to Vault ---------------------------------------------------------------------------

    private var vaultMoveTarget: TelegramFile? = null

    private val vaultGateLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        val target = vaultMoveTarget
        vaultMoveTarget = null
        if (result.resultCode == RESULT_OK && target != null &&
            vaultKeyManager.state.value == com.example.telegramstorage.vault.VaultLockState.UNLOCKED
        ) {
            moveToVault(target)
        }
    }

    /** Needs an unlocked Vault: set it up or unlock it first, then continue with the same file. */
    private fun startMoveToVault(f: TelegramFile) {
        vaultMoveTarget = f
        when (vaultKeyManager.state.value) {
            com.example.telegramstorage.vault.VaultLockState.UNLOCKED -> {
                vaultMoveTarget = null
                moveToVault(f)
            }
            com.example.telegramstorage.vault.VaultLockState.NOT_SET_UP ->
                vaultGateLauncher.launch(com.example.telegramstorage.vault.VaultRoutes.setup(this))
            else -> vaultGateLauncher.launch(com.example.telegramstorage.vault.VaultRoutes.unlock(this))
        }
    }

    /**
     * Download, encrypt into the Vault, then delete the normal copy. The normal copy goes only after
     * the Vault upload returned, so a failure before that leaves the file where it was. If only the
     * final delete fails the file is in both places: the message says so and the normal copy can be
     * trashed by hand.
     */
    private fun moveToVault(f: TelegramFile) {
        setBusy(true)
        lifecycleScope.launch {
            var inVault = false
            try {
                val path = repository.fetchForViewing(f)
                com.example.telegramstorage.ui.vault.browser.moveExistingFileIntoVault(
                    applicationContext, Uri.fromFile(java.io.File(path)), f.category, f.fileName, hideOriginal = false,
                )
                inVault = true
                repository.deleteFiles(listOf(f))
                Toast.makeText(applicationContext, R.string.move_vault_done, Toast.LENGTH_LONG).show()
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setBusy(false)
                val reason = e.displayText().resolve(this@FileDetailActivity)
                val text = if (inVault) getString(R.string.move_vault_delete_failed, reason) else reason
                Toast.makeText(this@FileDetailActivity, text, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun toggleKeep(f: TelegramFile) {
        lifecycleScope.launch {
            repository.setKeepForever(listOf(f), !f.keepForever)
            val updated = f.copy(keepForever = !f.keepForever)
            file = updated
            renderChips(updated)
        }
    }

    /** No "Are you sure?": the file goes to the 30-day trash now and the screen behind offers Undo. */
    private fun trashWithUndo(f: TelegramFile) {
        Haptics.warning(binding.root)
        delete(f)
    }

    /** The Channel row's pencil: pick another category and move the file to that channel. */
    /** Pick a source from the usual ones, type another name, or remove it. The tag is also written to the Telegram caption. */
    private fun chooseSource(f: TelegramFile) {
        val presets = SourceTag.PRESETS
        val items = presets + getString(R.string.source_custom) + getString(R.string.source_remove)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.source_dialog_title)
            .setItems(items.toTypedArray()) { _, which ->
                when {
                    which < presets.size -> saveSource(f, presets[which])
                    which == presets.size -> askCustomSource(f)
                    else -> saveSource(f, null)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun askCustomSource(f: TelegramFile) {
        val input = android.widget.EditText(this).apply {
            hint = getString(R.string.source_custom_hint)
            setSingleLine()
            filters = arrayOf(android.text.InputFilter.LengthFilter(SourceTag.MAX_LENGTH))
            setText(f.sourceTag.orEmpty())
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val holder = android.widget.FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.source_dialog_title)
            .setView(holder)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> saveSource(f, SourceTag.clean(input.text.toString())) }
            .show()
    }

    private fun saveSource(f: TelegramFile, tag: String?) {
        // The row changes at once; the caption edit in Telegram follows and must finish even if the screen closes.
        val clean = SourceTag.clean(tag)
        file = f.copy(sourceTag = clean)
        binding.detailSource.text = clean ?: getString(R.string.detail_source_none)
        lifecycleScope.launch {
            val remote = withContext(NonCancellable) { repository.setSourceTag(f, clean) }
            Toast.makeText(
                this@FileDetailActivity,
                if (remote) R.string.source_saved else R.string.source_saved_local,
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun chooseChannel(f: TelegramFile) {
        val targets = FileCategory.values().filter { it != f.category }
        showPickerSheet(
            getString(R.string.move_dialog_title),
            getString(R.string.move_dialog_message),
            targets.map { categoryItem(it) },
        ) { moveTo(f, targets[it]) }
    }

    private fun moveTo(f: TelegramFile, target: FileCategory) {
        setBusy(true)
        lifecycleScope.launch {
            try {
                // The copy-then-delete must finish even if the screen is closed meanwhile.
                val moved = withContext(NonCancellable) { repository.moveFiles(listOf(f), target) }
                Toast.makeText(
                    this@FileDetailActivity,
                    UiText.plural(R.plurals.selection_moved, moved).resolve(this@FileDetailActivity),
                    Toast.LENGTH_SHORT,
                ).show()
                finish() // the moved file is a new row, so this screen would show a stale one
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setBusy(false)
                Toast.makeText(
                    this@FileDetailActivity,
                    UiText.of(R.string.selection_move_failed, e.displayText()).resolve(this@FileDetailActivity),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun copyHash() {
        val hash = file?.contentHash ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.detail_label_hash), hash))
        Toast.makeText(this, R.string.detail_hash_copied, Toast.LENGTH_SHORT).show()
    }

    private fun delete(f: TelegramFile) {
        setBusy(true)
        lifecycleScope.launch {
            try {
                repository.moveToTrash(listOf(f))
                Undo.showNext(getString(R.string.undo_moved_one, f.fileName)) { repository.undoTrash(listOf(f)) }
                finish() // the list updates itself: Room invalidates the paged query
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setBusy(false)
                Toast.makeText(this@FileDetailActivity, e.displayText().resolve(this@FileDetailActivity), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** An action is a tappable icon + label; disabled ones are dimmed. */
    private fun setActionEnabled(action: View, enabled: Boolean) {
        action.isEnabled = enabled
        action.alpha = if (enabled) 1f else 0.4f
    }

    private fun setBusy(busy: Boolean) {
        setActionEnabled(binding.downloadButton, !busy)
        setActionEnabled(binding.openButton, !busy)
        setActionEnabled(binding.deleteButton, !busy)
        binding.downloadProgress.visibility = if (busy) View.VISIBLE else View.GONE
        if (busy) binding.downloadProgress.isIndeterminate = true
    }

    private fun download(openAfter: Boolean) {
        val f = file ?: return
        awaitDownload(repository.startDownload(f), openAfter)
    }

    /** Shows the running download's progress; hides it again when the download ends. */
    private fun watchDownloadProgress(f: TelegramFile) {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.downloads.collect { running -> showDownloadProgress(running[f.id]) }
            }
        }
    }

    /** [percent]: null = no download, -1 = running but size unknown, 0..100 = progress. */
    private fun showDownloadProgress(percent: Int?) {
        val running = percent != null
        // The progress and cancel button live in the sheet: open it when a download starts so they are visible.
        if (running && !wasDownloading) sheet.state = BottomSheetBehavior.STATE_EXPANDED
        wasDownloading = running
        setActionEnabled(binding.downloadButton, !running)
        setActionEnabled(binding.openButton, !running)
        binding.cancelDownloadButton.visibility = if (running) View.VISIBLE else View.GONE
        binding.downloadStatus.visibility = if (running) View.VISIBLE else View.GONE
        binding.downloadProgress.visibility = if (running) View.VISIBLE else View.GONE
        if (percent == null) return
        if (percent < 0) {
            binding.downloadProgress.isIndeterminate = true
            binding.downloadStatus.setText(R.string.detail_downloading)
        } else {
            binding.downloadProgress.isIndeterminate = false
            binding.downloadProgress.setProgressCompat(percent, true)
            binding.downloadStatus.text = getString(R.string.detail_downloading_percent, percent)
        }
    }

    private fun awaitDownload(job: Deferred<String>, openAfter: Boolean) {
        lifecycleScope.launch {
            try {
                val path = job.await()
                downloadedPath = path
                file?.let { bindStats(it) }
                if (openAfter) {
                    openFile(path)
                } else {
                    Toast.makeText(
                        this@FileDetailActivity,
                        UiText.of(R.string.detail_download_complete, repository.displayLocation(path)).resolve(this@FileDetailActivity),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            } catch (e: CancellationException) {
                // This screen going away must not look like a cancelled download; only the job being cancelled does.
                if (!isActive) throw e
                Toast.makeText(this@FileDetailActivity, R.string.detail_download_cancelled, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@FileDetailActivity, e.displayText().resolve(this@FileDetailActivity), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openFile(path: String) {
        if (!repository.isAvailable(path)) {
            Toast.makeText(this, R.string.error_unknown, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = repository.contentUriFor(path)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeFor())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.detail_cannot_open, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: getString(R.string.detail_cannot_open), Toast.LENGTH_LONG).show()
        }
    }

    /** Stored MIME type if it is specific, otherwise guessed from the file name's extension. */
    private fun mimeFor(): String {
        val stored = file?.mimeType
        if (!stored.isNullOrBlank() && stored != "application/octet-stream") return stored
        val ext = file?.fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }

    /** TDLib chat ids for channels are -100<id>; t.me/c/ links use just <id>. */
    private fun publicChannelId(chatId: Long): Long {
        val prefix = 1_000_000_000_000L
        return if (chatId < -prefix) -chatId - prefix else kotlin.math.abs(chatId)
    }

    private fun bindFile(f: TelegramFile) {
        // Already downloaded earlier? Remember the path so Open is instant.
        f.localPath?.takeIf { repository.isAvailable(it) }?.let { downloadedPath = it }
        binding.detailName.text = f.fileName
        binding.detailFullName.text = f.fileName
        binding.detailChannel.text = f.category.label(resources)
        binding.detailSource.text = f.sourceTag ?: getString(R.string.detail_source_none)
        val kind = when (f.category) {
            FileCategory.IMAGES -> R.string.detail_kind_image
            FileCategory.VIDEOS -> R.string.detail_kind_video
            FileCategory.PDFS -> R.string.detail_kind_pdf
            FileCategory.DOCUMENTS -> R.string.detail_kind_document
            FileCategory.OTHER -> R.string.detail_kind_other
        }
        binding.detailKind.text = getString(R.string.detail_in_channel, getString(kind), f.category.label(resources))
        showPreview(f)
        renderChips(f)
        renderFavourite(f)
        bindStats(f)

        val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        binding.detailUploaded.text = fmt.format(f.uploadedAt)
        binding.rowTaken.visibility = if (f.takenAt != null) View.VISIBLE else View.GONE
        f.takenAt?.let { binding.detailTaken.text = fmt.format(it) }
        val hash = f.contentHash
        binding.rowHash.visibility = if (hash != null) View.VISIBLE else View.GONE
        if (hash != null) binding.detailHash.text = DetailFormat.shortHash(hash)
    }

    /** Chips under the name: extension, size, and that it is stored in Telegram (plus "Kept forever"). */
    private fun renderFavourite(f: TelegramFile) {
        val on = com.example.telegramstorage.data.Favourites.contains(this, f)
        binding.favouriteButton.setImageResource(if (on) R.drawable.ic_star_filled else R.drawable.ic_line_star)
        binding.favouriteButton.contentDescription = getString(if (on) R.string.favourite_remove else R.string.favourite_add)
    }

    private fun renderChips(f: TelegramFile) {
        val row = binding.chipRow
        row.removeAllViews()
        DetailFormat.extension(f.fileName)?.let { addChip(row, it, ok = false) }
        addChip(row, android.text.format.Formatter.formatShortFileSize(this, f.fileSize), ok = false)
        addChip(row, getString(R.string.detail_backed_up), ok = true)
        if (f.keepForever) addChip(row, getString(R.string.detail_kept), ok = false)
    }

    private fun addChip(row: LinearLayout, text: String, ok: Boolean) {
        val d = resources.displayMetrics.density
        row.addView(
            TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (30 * d).toInt())
                    .apply { if (row.childCount > 0) marginStart = (6 * d).toInt() }
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
                setTextAppearance(R.style.V2_Text_Tile)
                textSize = 12f
                setBackgroundResource(if (ok) R.drawable.bg_detail_chip_ok else R.drawable.bg_detail_chip)
                setTextColor(getColor(if (ok) R.color.detail_ok_text else R.color.detail_text))
                this.text = text
            },
        )
    }

    /** The size row, and resolution (a photo that is on the phone) or else the file format. */
    private fun bindStats(f: TelegramFile) {
        binding.statSizeValue.text = android.text.format.Formatter.formatShortFileSize(this, f.fileSize)

        // Until the original is known, show the file format.
        binding.statSecondLabel.setText(R.string.detail_stat_type)
        binding.statSecondValue.text = mimeFor()

        val local = downloadedPath?.takeIf { f.category == FileCategory.IMAGES && repository.isAvailable(it) } ?: return
        lifecycleScope.launch {
            val size = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                repository.openLocal(local)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
                opts.outWidth to opts.outHeight
            }
            if (size.first > 0 && size.second > 0) {
                binding.statSecondLabel.setText(R.string.detail_stat_resolution)
                binding.statSecondValue.text = getString(R.string.detail_resolution_value, size.first, size.second)
            }
        }
    }

    private fun showBitmap(bitmap: android.graphics.Bitmap) {
        binding.fileThumbnail.setImageBitmap(bitmap)
        binding.detailBackdrop.setImageBitmap(bitmap)
    }

    /** Big preview: the already-downloaded original if we have it, otherwise the small thumbnail. */
    private fun showPreview(f: TelegramFile) {
        binding.detailPlay.visibility = if (f.category == FileCategory.VIDEOS) View.VISIBLE else View.GONE
        if (!f.isMedia) {
            binding.fileThumbnail.setImageResource(R.drawable.ic_file)
            binding.fileThumbnail.scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            return
        }
        thumbnailLoader.mini(f)?.let { showBitmap(it) }
        lifecycleScope.launch {
            val local = downloadedPath?.takeIf { f.category == FileCategory.IMAGES && repository.isAvailable(it) }
            val bmp = if (local != null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }
                    repository.openLocal(local)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
                }
            } else null
            (bmp ?: thumbnailLoader.load(f, 640))?.let { showBitmap(it) }
        }
    }

}
