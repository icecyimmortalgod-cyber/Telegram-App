package com.example.telegramstorage.ui.main

import com.example.telegramstorage.ui.categoryItem
import com.example.telegramstorage.ui.showPickerSheet
import com.example.telegramstorage.ui.shareFile
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetBehavior
import androidx.core.widget.NestedScrollView
import android.view.WindowManager
import android.view.Gravity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.widget.Space
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.widget.TextViewCompat
import kotlin.math.roundToInt
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.paging.LoadState
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.telegramstorage.R
import com.example.telegramstorage.data.DustPolicy
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.data.ThumbnailLoader
import com.example.telegramstorage.databinding.ActivityMainBinding
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.security.AppLock
import com.example.telegramstorage.ui.Haptics
import com.example.telegramstorage.ui.IdempotencyGuard
import com.example.telegramstorage.ui.PickerItem
import com.example.telegramstorage.ui.detail.FileDetailActivity
import com.example.telegramstorage.ui.settings.SettingsActivity
import com.example.telegramstorage.upload.UploadTracker
import com.example.telegramstorage.vault.VaultRoutes
import com.example.telegramstorage.vault.keys.VaultAutoLock
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: CategoryViewModel by viewModels()
    private val search: SearchViewModel by viewModels()
    private val homeCardViewModel: HomeCardViewModel by viewModels()
    private val home: HomeViewModel by viewModels()

    @Inject lateinit var repository: TelegramRepository
    @Inject lateinit var thumbnailLoader: ThumbnailLoader
    private var prewarmedIdle = false
    private var animatedStatsRow = false

    private val categories = listOf(
        FileCategory.IMAGES, FileCategory.VIDEOS, FileCategory.PDFS,
        FileCategory.DOCUMENTS, FileCategory.OTHER
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            pendingCategory = savedInstanceState.getString(STATE_PENDING_CATEGORY)
                ?.let { runCatching { FileCategory.valueOf(it) }.getOrNull() }
            askedNotificationPermission = savedInstanceState.getBoolean(STATE_ASKED_NOTIF, false)
        }
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        search.dustMonths.value = DustPolicy.months(this)

        applyInsets()
        setupHeaderAndSearch()
        buildTiles()
        setupLists()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                home.state.collect { render(it) }
            }
        }

        // The smart home card (cloud buddy): one thing at a time, see HomeCardPolicy for the order.
        val homeCard = HomeCardController(
            binding = binding.homeCard,
            onRetry = { homeCardViewModel.retryFailed() },
            onDismissFailed = { confirmDismissFailed() },
            onReview = { reviewDust() },
            onDismissNudge = { homeCardViewModel.dismissNudge() },
            onOpenProgress = { showUploadProgressSheet() },
        )
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                homeCardViewModel.state.collect { cardState ->
                    homeCard.render(cardState)
                    if (cardState is HomeCardState.Cluttered) {
                        homeCardViewModel.markNudgeShown()
                    }
                }
            }
        }

        setupBottomBar() // before the arc, so Back closes an open arc first

        // Thumb arc: tap or long-press + drag thumb to any file type or Private Vault.
        arc = UploadArc(
            activity = this,
            overlay = binding.arcOverlay,
            host = binding.uploadHost,
            categories = categories,
            onPick = { startPick(it) },
            onJump = { startActivity(CategoryActivity.intent(this, it)) },
            onPickPrivate = { startActivity(VaultRoutes.browser(this, pickPrivate = true)) },
        )
        setupUploadFabGesture()
        openUploadIfAsked(intent)

        // Progress ring + chip around the plus, for every upload source.
        Haptics.attachPressFeedback(binding.uploadChip, downScale = 0.94f)
        binding.uploadChip.setOnClickListener {
            Haptics.tap(it)
            showUploadProgressSheet()
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { UploadTracker.state.collect { snapshot = it; renderUploadUi() } }
                launch { viewModel.activeCount.collect { activeUploads = it; renderUploadUi() } }
                launch { NetworkPolicy.wifiFlow(this@MainActivity).collect { renderUploadUi() } }
                launch {
                    viewModel.uploadState.collect { uploadState ->
                        when (uploadState) {
                            UploadState.Idle -> Unit
                            UploadState.Queued -> viewModel.uploadStateHandled()
                            is UploadState.Failure -> {
                                viewModel.uploadStateHandled()
                                Toast.makeText(
                                    this@MainActivity,
                                    uploadState.error.resolve(this@MainActivity),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PENDING_CATEGORY, pendingCategory?.name)
        outState.putBoolean(STATE_ASKED_NOTIF, askedNotificationPermission)
    }

    private fun showUploadProgressSheet() {
        if (supportFragmentManager.isStateSaved) return
        if (supportFragmentManager.findFragmentByTag(UploadProgressSheet.TAG) != null) return
        UploadProgressSheet().show(supportFragmentManager, UploadProgressSheet.TAG)
    }

    private fun confirmDismissFailed() {
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.dismiss_failed_confirm)
            .setPositiveButton(R.string.banner_dismiss) { _, _ -> homeCardViewModel.dismissFailed() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---- Upload button ----

    /** Coming back from another screen's upload button (see [intent]): open the thumb arc once the layout is there. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openUploadIfAsked(intent)
    }

    private fun openUploadIfAsked(from: Intent) {
        if (!from.getBooleanExtra(EXTRA_OPEN_UPLOAD, false)) return
        from.removeExtra(EXTRA_OPEN_UPLOAD) // a rotation must not open it again
        binding.uploadHost.post { showTypeList() }
    }

    private lateinit var arc: UploadArc
    private var snapshot: UploadTracker.Snapshot? = null
    private var activeUploads = 0
    private var pendingCategory: FileCategory? = null
    private var askedNotificationPermission = false
    private var lastNavLaunchAt = 0L

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val category = pendingCategory
        pendingCategory = null
        if (category != null && uris.isNotEmpty()) {
            val items = uris.map { uri -> uri to resolvePickedCategory(uri, category) }
            viewModel.uploadAll(items)
        }
    }

    /**
     * Respects the user's chosen category, while guarding against document providers that ignore
     * the requested MIME filter and hand back an unrelated type (e.g. a video when PDFs was chosen).
     */
    private fun resolvePickedCategory(uri: Uri, chosen: FileCategory): FileCategory {
        if (chosen == FileCategory.OTHER) return chosen
        val mime = contentResolver.getType(uri)?.trim().orEmpty()
        if (mime.isEmpty() || mime == "application/octet-stream" || mime == "*/*") return chosen
        val detected = FileCategory.fromMimeType(mime)
        return if (detected == chosen || detected == FileCategory.OTHER) chosen else detected
    }

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        launchPicker() // the upload runs either way; the permission only shows its notification
    }

    /** What the system picker should show for [category] (the picker lists only these kinds of file). */
    private fun mimesFor(category: FileCategory): Array<String> = when (category) {
        FileCategory.IMAGES -> arrayOf("image/*")
        FileCategory.VIDEOS -> arrayOf("video/*")
        FileCategory.PDFS -> arrayOf("application/pdf")
        FileCategory.DOCUMENTS -> arrayOf(
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/rtf", "application/epub+zip", "text/*",
        )
        FileCategory.OTHER -> arrayOf("*/*")
    }

    private fun startPick(category: FileCategory) {
        if (!IdempotencyGuard.runOnce("pick:${category.name}")) return
        pendingCategory = category
        if (Build.VERSION.SDK_INT >= 33 && !askedNotificationPermission &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotificationPermission = true
            AppLock.expectReturn()
            VaultAutoLock.expectReturn()
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchPicker()
        }
    }

    private fun launchPicker() {
        val category = pendingCategory ?: return
        AppLock.expectReturn() // returning from the picker must not lock
        VaultAutoLock.expectReturn()
        pickFiles.launch(mimesFor(category))
    }

    private fun touchExplorationOn(): Boolean =
        (getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)?.isTouchExplorationEnabled == true

    private fun setupUploadFabGesture() {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop.toFloat()
        var downRawX = 0f
        var downRawY = 0f
        var draggingArc = false
        var longPressRunnable: Runnable? = null

        binding.uploadFab.setOnTouchListener { v, event ->
            if (touchExplorationOn()) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    draggingArc = false
                    val trigger = Runnable {
                        draggingArc = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        if (!arc.isOpen) arc.open(UploadHand.CENTER, fromDrag = true)
                        arc.updateDrag(downRawX, downRawY)
                    }
                    longPressRunnable = trigger
                    v.postDelayed(trigger, 200L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = hypot(event.rawX - downRawX, event.rawY - downRawY)
                    if (!draggingArc && moved >= touchSlop) {
                        longPressRunnable?.let { v.removeCallbacks(it) }
                        longPressRunnable = null
                        draggingArc = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        if (!arc.isOpen) arc.open(UploadHand.CENTER, fromDrag = true)
                    }
                    if (draggingArc) {
                        arc.updateDrag(event.rawX, event.rawY)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    longPressRunnable?.let { v.removeCallbacks(it) }
                    longPressRunnable = null
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (draggingArc) {
                        draggingArc = false
                        arc.finishDrag()
                    } else {
                        v.performClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressRunnable?.let { v.removeCallbacks(it) }
                    longPressRunnable = null
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (draggingArc) {
                        draggingArc = false
                        arc.close()
                    }
                    true
                }
                else -> false
            }
        }

        binding.uploadFab.setOnClickListener {
            when {
                arc.isOpen -> arc.close()
                else -> showTypeList() // a tap opens the folder sheet; press and drag still fans the thumb arc
            }
        }
    }

    /** The "Upload to" sheet: one glass folder per file type, then the Private Vault. */
    private fun showTypeList() {
        val d = resources.displayMetrics.density
        fun px(dp: Int) = (dp * d).toInt()
        val sheet = BottomSheetDialog(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(20), px(20), px(24))
        }
        column.addView(TextView(this).apply {
            TextViewCompat.setTextAppearance(this, R.style.Text_Section)
            setText(R.string.upload_sheet_title)
            setPadding(0, 0, 0, px(12))
        })
        // Five file types, then the Private Vault as a folder of its own (null stands for the vault).
        (categories.map<FileCategory, FileCategory?> { it } + null).chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { category ->
                val folder = GlassFolderView(this)
                folder.isClickable = true
                folder.isFocusable = true
                if (category == null) {
                    folder.vault = true
                    folder.title = getString(R.string.upload_sheet_vault_title)
                    folder.subtitle = getString(R.string.upload_sheet_vault_sub)
                    folder.setOnClickListener {
                        sheet.dismiss()
                        startActivity(VaultRoutes.browser(this@MainActivity, pickPrivate = true))
                    }
                } else {
                    folder.category = category
                    folder.title = category.label(resources)
                    folder.subtitle = getString(R.string.upload_sheet_own_channel)
                    folder.setOnClickListener {
                        sheet.dismiss()
                        startPick(category)
                    }
                }
                row.addView(folder, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(px(4), px(4), px(4), px(4))
                })
            }
            if (pair.size == 1) row.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f))
            column.addView(row)
        }
        sheet.setContentView(NestedScrollView(this).apply {
            background = getDrawable(R.drawable.bg_detail_panel)
            addView(column)
        })
        // The panel drawable draws the rounded top; the sheet's own white box must not show behind it.
        sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            sheet.window?.let { window ->
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.attributes = window.attributes.also { it.blurBehindRadius = px(24) }
            }
        }
        sheet.show()
    }

    /**
     * Edge-to-edge: the gradient runs behind transparent system bars, so the header, bottom bar and raised
     * upload button are moved by the bar sizes; the keyboard shrinks the search results instead of covering them.
     */
    private fun applyInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val d = resources.displayMetrics.density
        val padStart = (16 * d).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val keyboard = ime > bars.bottom
            binding.contentColumn.updatePadding(
                left = padStart + bars.left, top = bars.top, right = padStart + bars.right,
                bottom = if (keyboard) ime else 0,
            )
            val pill = resources.getDimensionPixelSize(R.dimen.nav_pill_margin)
            binding.bottomBar.root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                leftMargin = pill + bars.left
                rightMargin = pill + bars.right
                bottomMargin = pill + bars.bottom
            }
            val res = resources
            binding.uploadHost.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = res.getDimensionPixelSize(R.dimen.fab_host_bottom_margin) + bars.bottom
            }
            binding.uploadChip.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = res.getDimensionPixelSize(R.dimen.upload_chip_bottom_margin) + bars.bottom
            }
            binding.homeScroll.updatePadding(bottom = res.getDimensionPixelSize(R.dimen.home_scroll_bottom_padding) + bars.bottom)
            binding.searchContainer.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = if (keyboard) (8 * d).toInt()
                else res.getDimensionPixelSize(R.dimen.search_results_bottom_margin) + bars.bottom
            }
            // The bar sits behind the keyboard; hide it (and the raised button) while typing so nothing floats over the keys.
            val bottomUi = if (keyboard) View.GONE else View.VISIBLE
            binding.bottomBar.root.visibility = bottomUi
            binding.uploadHost.visibility = bottomUi
            insets
        }
    }

    private fun launchNavActivity(tab: Tab) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavLaunchAt < NAV_DEBOUNCE_MS) return
        lastNavLaunchAt = now
        openTab(tab)
    }

    /** Bottom bar: Home (this screen), Cloud (Storage), Calendar and Settings. Dust stays one tap away on the home card. */
    private fun setupBottomBar() {
        binding.bottomBar.root.source = binding.blurSource
        setupBottomNav(binding.bottomBar, Tab.HOME) {
            binding.searchInput.setText("")
            binding.homeScroll.smoothScrollTo(0, 0)
        }
    }

    /** The "See all" next to Categories: pick a category (the folder list the old Folders button opened). */
    private fun showFolders() {
        showPickerSheet(getString(R.string.cd_nav_folders), items = categories.map { categoryItem(it) }) {
            startActivity(CategoryActivity.intent(this, categories[it]))
        }
    }

    /** Ring fill, the chip colours (info colours while waiting for Wi-Fi), and the chip text. */
    private fun renderUploadUi() {
        val busy = activeUploads > 0
        val waitingForWifi = busy && !NetworkPolicy.canUpload(this)
        val percent = snapshot?.takeIf { it.step == UploadTracker.Step.SENDING }?.percent ?: -1
        binding.uploadRing.setState(percent, waitingForWifi, busy)
        binding.uploadChip.visibility = if (busy) View.VISIBLE else View.GONE
        binding.uploadChip.text = when {
            waitingForWifi -> getString(R.string.chip_waiting_wifi)
            percent >= 0 -> "$percent%"
            else -> getString(R.string.chip_preparing)
        }
        binding.uploadChip.backgroundTintList =
            ColorStateList.valueOf(getColor(if (waitingForWifi) R.color.chip_bg else R.color.fab_bg))
        binding.uploadChip.setTextColor(
            getColor(if (waitingForWifi) R.color.chip_text else R.color.fab_icon),
        )
    }

    override fun onResume() {
        super.onResume()
        selectTab(binding.bottomBar, Tab.HOME)
        search.dustMonths.value = DustPolicy.months(this) // ... and so may the dust time
        renderUploadUi()
        homeCardViewModel.refresh() // Wi-Fi only, the dust time and the date may have changed
        home.refresh() // the dust time may have changed, so the dust numbers are rebuilt
    }

    /** The card's Review button: that category's file list with the Dusty filter on, on the category with the most dust. */
    private fun reviewDust() {
        if (!IdempotencyGuard.runOnce("review_dust")) return
        Haptics.tap(binding.dustCard)
        lifecycleScope.launch {
            val category = homeCardViewModel.review()
            if (category == null) {
                Toast.makeText(this@MainActivity, R.string.dust_empty_title, Toast.LENGTH_SHORT).show()
                return@launch
            }
            startActivity(CategoryActivity.intent(this@MainActivity, category, dusty = true))
        }
    }

    // ---- Home content ----

    private val folders = mutableMapOf<FileCategory, GlassFolderView>()

    private fun setupHeaderAndSearch() {
        Glass.apply(binding.favouritesButton, 12f, insetHorizontalDp = 6f, insetVerticalDp = 4f)
        Glass.apply(binding.searchBar, 23f) // a full pill (46dp tall)
        Glass.apply(binding.storageCard, 22f)
        binding.storageCard.clipToOutline = true
        Glass.apply(binding.dustCard, 22f)
        binding.dustCard.clipToOutline = true
        Haptics.attachPressFeedback(binding.favouritesButton, downScale = 0.92f)
        Haptics.attachPressFeedback(binding.storageCard, downScale = 0.97f)
        Haptics.attachPressFeedback(binding.dustCard, downScale = 0.97f)
        binding.dustCard.setOnClickListener { reviewDust() }
        binding.categoriesSeeAll.setOnClickListener {
            Haptics.tap(it)
            showFolders()
        }
        binding.favouritesButton.setOnClickListener {
            Haptics.tap(it)
            startActivity(Intent(this, com.example.telegramstorage.ui.favourites.FavouritesActivity::class.java))
        }
        binding.storageCard.setOnClickListener {
            Haptics.tap(it)
            launchNavActivity(Tab.STORAGE)
        }

        if (binding.searchInput.text.isNullOrEmpty() && search.query.value.isNotEmpty()) {
            binding.searchInput.setText(search.query.value)
        }
        binding.searchInput.doAfterTextChanged { search.query.value = it?.toString().orEmpty() }
        binding.searchInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                true
            } else {
                false
            }
        }
    }

    private fun buildTiles() {
        val gap = resources.getDimensionPixelSize(R.dimen.space_gap)
        val width = (141 * resources.displayMetrics.density).toInt()
        categories.forEachIndexed { index, category ->
            val folder = GlassFolderView(this)
            folder.category = category
            folder.title = category.label(resources)
            folder.subtitle = resources.getQuantityString(R.plurals.storage_files, 0, 0)
            folder.setOnClickListener {
                Haptics.tap(folder)
                startActivity(CategoryActivity.intent(this, category))
            }
            val params = LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT)
            params.marginStart = if (index == 0) 0 else gap
            folders[category] = folder
            binding.tileRow.addView(folder, params)
        }
    }

    private fun render(state: HomeState?) {
        if (state == null) return
        val totalText = Formatter.formatShortFileSize(this, state.totalBytes.coerceAtLeast(0L))
        val subText = getString(
            R.string.home_storage_sub,
            resources.getQuantityString(R.plurals.home_files_in_telegram, state.totalFiles, state.totalFiles),
            getString(R.string.home_dust_size, Formatter.formatShortFileSize(this, state.dustBytes.coerceAtLeast(0L))),
        )
        binding.totalSize.setNumericText(totalText)
        binding.storageSub.text = subText
        renderDesignCards(state, totalText)
        binding.storageCard.contentDescription = listOf(
            getString(R.string.home_storage_used),
            totalText,
            subText,
            getString(R.string.cd_dust_gauge, (state.dustFraction * 100).toInt()),
            getString(R.string.cd_storage_card),
        ).joinToString(". ")
        for ((category, folder) in folders) {
            val count = state.counts[category] ?: 0
            folder.subtitle = resources.getQuantityString(R.plurals.storage_files, count, count)
        }
        lastState = state
        renderRecent()
        prewarmRecentThumbnails(state.recent)
    }

    private fun renderDesignCards(state: HomeState, totalText: String) {
        val months = DustPolicy.months(this)
        binding.storageTape.show(
            categories.map { it to (state.bytes[it] ?: 0L) },
            categories.map { it.label(resources) },
        )
        binding.dustCard.visibility = if (state.totalBytes > 0L) View.VISIBLE else View.GONE
        binding.dustTitle.text = getString(R.string.home_dust_title, months)
        binding.dustBar.fraction = state.dustFraction
        binding.dustBytes.text = Formatter.formatShortFileSize(this, state.dustBytes.coerceAtLeast(0L))
        binding.dustTotal.text = totalText
        binding.statsRow.removeAllViews()
        val shouldStagger = !animatedStatsRow
        animatedStatsRow = true
        val staggerInterp = PathInterpolator(0.22f, 1f, 0.36f, 1f)
        categories.take(3).forEachIndexed { index, category ->
            val tile = statTile(category, state, index)
            if (shouldStagger) {
                tile.alpha = 0f
                tile.translationY = 12f * resources.displayMetrics.density
                tile.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(index * 28L)
                    .setDuration(220L)
                    .setInterpolator(staggerInterp)
                    .start()
            }
            binding.statsRow.addView(tile)
        }
    }

    private fun statTile(category: FileCategory, state: HomeState, index: Int): View {
        val d = resources.displayMetrics.density
        val percent = (HomeState.gaugeFraction(state.bytes[category] ?: 0L, state.totalBytes) * 100).roundToInt()
        val name = TextView(this).apply {
            TextViewCompat.setTextAppearance(this, R.style.Text_Body)
            text = category.label(resources)
            setTextColor(getColor(R.color.peach_pale))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val value = TextView(this).apply {
            TextViewCompat.setTextAppearance(this, R.style.Text_StorageTotal)
            text = getString(R.string.home_percent, percent)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt(), (12 * d).toInt())
            minimumHeight = (96 * d).toInt()
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(ColorUtils.setAlphaComponent(category.designColor(context), 56), 0x05FFFFFF),
            ).apply {
                cornerRadius = 20 * d
                setStroke(d.toInt().coerceAtLeast(1), getColor(R.color.glass_edge))
            }
            addView(name)
            addView(Space(context), LinearLayout.LayoutParams(0, 0, 1f))
            addView(value)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                if (index > 0) marginStart = (8 * d).toInt()
            }
            contentDescription = "${name.text}, ${value.text}"
            isClickable = true
            isFocusable = true
            Haptics.attachPressFeedback(this, downScale = 0.95f)
            setOnClickListener {
                Haptics.tap(this)
                startActivity(CategoryActivity.intent(context, category))
            }
        }
    }

    // ---- Recent activity, search results, row actions ----

    private var lastState: HomeState? = null
    private var uploadingNow: RecentItem.Uploading? = null
    private var searchListEmpty = false
    private var lastSubmittedQuery = ""

    private val recentAdapter = RecentAdapter(onTap = { openFile(it) }, onMenu = { file, anchor -> showFileMenu(file, anchor) })
    private val searchAdapter = SearchAdapter(onTap = { openFile(it) }, onMenu = { file, anchor -> showFileMenu(file, anchor) })

    private fun setupLists() {
        Glass.apply(binding.homeEmpty.root, 20f) // the rows are glass cards themselves; only the empty states need a card
        Glass.apply(binding.searchEmpty.root, 20f)
        binding.recentList.layoutManager = LinearLayoutManager(this)
        binding.recentList.adapter = recentAdapter
        binding.recentList.isNestedScrollingEnabled = false
        binding.searchList.layoutManager = LinearLayoutManager(this)
        binding.searchList.adapter = searchAdapter
        binding.searchClear.setOnClickListener { binding.searchInput.setText("") }

        searchAdapter.addLoadStateListener { loadState ->
            // Judge "no matches" only once the first page has finished loading.
            searchListEmpty = loadState.refresh is LoadState.NotLoading && searchAdapter.itemCount == 0
            renderSearchPanel()
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    search.query.collect { raw ->
                        val trimmed = raw.trim()
                        if (trimmed != lastSubmittedQuery) {
                            lastSubmittedQuery = trimmed
                            searchListEmpty = false
                        }
                        home.setQuery(raw)
                        renderSearchPanel()
                    }
                }
                launch { home.searchResults.collectLatest { searchAdapter.submitData(it) } }
                launch { viewModel.messages.collect { Toast.makeText(this@MainActivity, it.resolve(this@MainActivity), Toast.LENGTH_SHORT).show() } }
                launch {
                    UploadTracker.state.collect { snap ->
                        uploadingNow = snap?.takeIf { it.step != UploadTracker.Step.SAVED }?.let {
                            val name = if (it.fromBackup) getString(R.string.progress_name_backup, it.name) else it.name
                            RecentItem.Uploading(name, it.sizeBytes, if (it.step == UploadTracker.Step.SENDING) it.percent else -1)
                        }
                        renderRecent()
                    }
                }
            }
        }
    }

    /** The recent list (skeleton shimmer on cold start, running upload on top, or empty state). */
    private fun renderRecent() {
        val loaded = lastState
        if (loaded == null) {
            val skeletons = List(3) { RecentItem.Skeleton(it) }
            recentAdapter.submitList(skeletons)
            binding.recentList.visibility = View.VISIBLE
            binding.homeEmpty.root.visibility = View.GONE
            return
        }
        val items = listOfNotNull<RecentItem>(uploadingNow) + loaded.recent.map { RecentItem.File(it) }
        recentAdapter.submitList(items)
        val empty = items.isEmpty() && loaded.totalFiles == 0
        binding.recentList.visibility = if (empty) View.GONE else View.VISIBLE
        binding.homeEmpty.root.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            binding.homeEmpty.emptyTitle.setText(R.string.empty_title)
            binding.homeEmpty.emptyHint.setText(R.string.no_files)
        }
    }

    /** Swaps the dashboard for the search results while the search box has text. */
    private fun renderSearchPanel() {
        val query = search.query.value.trim()
        val searching = query.isNotEmpty()
        binding.homeScroll.visibility = if (searching) View.GONE else View.VISIBLE
        binding.searchPanel.visibility = if (searching) View.VISIBLE else View.GONE
        val showEmpty = searching && searchListEmpty
        binding.searchEmpty.root.visibility = if (showEmpty) View.VISIBLE else View.GONE
        binding.searchList.visibility = if (showEmpty) View.GONE else View.VISIBLE
        if (showEmpty) {
            binding.searchEmpty.emptyTitle.setText(R.string.search_no_matches_title)
            binding.searchEmpty.emptyHint.text = getString(R.string.search_no_matches_hint, query)
        }
    }

    /** Same route as the category list: the file's detail screen. */
    private fun openFile(file: TelegramFile) {
        startActivity(Intent(this, FileDetailActivity::class.java).putExtra("file_id", file.id))
    }

    private fun showFileMenu(file: TelegramFile, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menuInflater.inflate(R.menu.recent_item_menu, popup.menu)
        popup.menu.findItem(R.id.action_keep).setTitle(if (file.keepForever) R.string.recent_unkeep else R.string.selection_keep)
        if (com.example.telegramstorage.data.Favourites.contains(this, file)) {
            popup.menu.findItem(R.id.action_favourite).setTitle(R.string.favourite_remove)
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_favourite -> {
                    Haptics.select(anchor)
                    com.example.telegramstorage.data.Favourites.toggle(this, file)
                }
                R.id.action_download -> downloadFile(file)
                R.id.action_share_file -> {
                    Haptics.tap(anchor)
                    shareFile(file)
                }
                R.id.action_keep -> if (IdempotencyGuard.runOnce("keep:${file.id}")) {
                    Haptics.select(anchor)
                    viewModel.toggleKeepForever(listOf(file))
                }
                R.id.action_delete -> confirmDelete(file)
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popup.show()
    }

    private fun downloadFile(file: TelegramFile) {
        if (!IdempotencyGuard.runOnce("download:${file.id}")) return
        Haptics.tap(binding.root)
        Toast.makeText(this, R.string.detail_downloading, Toast.LENGTH_SHORT).show()
        viewModel.downloadFile(file)
    }

    private fun confirmDelete(file: TelegramFile) {
        if (!IdempotencyGuard.runOnce("trash:${file.id}")) return
        Haptics.gestureStart(binding.root)
        viewModel.deleteFiles(listOf(file), notify = false)
        Snackbar.make(binding.root, R.string.detail_deleted, Snackbar.LENGTH_LONG)
            .setAnchorView(binding.bottomBar.root)
            .setAction(R.string.snackbar_undo) {
                Haptics.confirm(binding.root)
                viewModel.restoreFiles(listOf(file))
            }
            .show()
    }

    /** Hardware-keyboard shortcuts: Ctrl+K / Cmd+K opens quick commands; '/' focuses search. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if ((event.isCtrlPressed || event.isMetaPressed) && event.keyCode == KeyEvent.KEYCODE_K) {
                Haptics.tap(binding.root)
                showCommandMenu()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_SLASH && !binding.searchInput.hasFocus()) {
                Haptics.tap(binding.searchInput)
                binding.searchInput.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(binding.searchInput, InputMethodManager.SHOW_IMPLICIT)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showCommandMenu() {
        val items = listOf(
            PickerItem(getString(R.string.cmd_focus_search), icon = R.drawable.ic_search),
            PickerItem(getString(R.string.cmd_upload), icon = R.drawable.ic_line_plus),
            PickerItem(getString(R.string.cmd_open_vault), icon = R.drawable.ic_line_hash, tint = R.color.pal_peach),
            PickerItem(getString(R.string.cmd_review_dust), icon = R.drawable.ic_line_sparkle),
            PickerItem(getString(R.string.cmd_open_storage), icon = R.drawable.ic_line_cloud),
            PickerItem(getString(R.string.cmd_open_calendar), icon = R.drawable.ic_line_calendar),
            PickerItem(getString(R.string.cmd_open_favourites), icon = R.drawable.ic_line_star),
            PickerItem(getString(R.string.cmd_open_settings), icon = R.drawable.ic_line_sliders),
        )
        showPickerSheet(getString(R.string.quick_commands_title), items = items) { index ->
            when (index) {
                0 -> {
                    binding.searchInput.requestFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(binding.searchInput, InputMethodManager.SHOW_IMPLICIT)
                }
                1 -> showTypeList()
                2 -> startActivity(VaultRoutes.browser(this, pickPrivate = false))
                3 -> reviewDust()
                4 -> launchNavActivity(Tab.STORAGE)
                5 -> launchNavActivity(Tab.FILES)
                6 -> startActivity(Intent(this, com.example.telegramstorage.ui.favourites.FavouritesActivity::class.java))
                7 -> launchNavActivity(Tab.SETTINGS)
            }
        }
    }

    /** Pre-warms tiny blurred previews on main-thread idle so scrolling & detail screens open instantaneously. */
    private fun prewarmRecentThumbnails(recent: List<TelegramFile>) {
        if (prewarmedIdle || recent.isEmpty()) return
        prewarmedIdle = true
        val media = recent.filter { it.isMedia }.take(6)
        if (media.isEmpty()) return
        Looper.myQueue().addIdleHandler {
            lifecycleScope.launch(Dispatchers.Default) {
                media.forEach { thumbnailLoader.mini(it) }
            }
            false
        }
    }

    companion object {
        /** Set by other screens' upload button: Home opens with the upload fan already open. */
        const val EXTRA_OPEN_UPLOAD = "open_upload"
        private const val STATE_PENDING_CATEGORY = "pending_category"
        private const val STATE_ASKED_NOTIF = "asked_notification_permission"
        private const val NAV_DEBOUNCE_MS = 400L

        /** Brings Home to the front (the screens above it close); [openUpload] also opens the upload fan. */
        fun intent(context: Context, openUpload: Boolean = false): Intent =
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_OPEN_UPLOAD, openUpload)
    }
}
