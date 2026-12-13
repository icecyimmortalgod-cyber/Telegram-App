package com.example.telegramstorage.ui.main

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
import android.os.SystemClock
import android.text.format.Formatter
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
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
import com.example.telegramstorage.data.messageLink
import com.example.telegramstorage.databinding.ActivityMainBinding
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.security.AppLock
import com.example.telegramstorage.ui.calendar.CalendarActivity
import com.example.telegramstorage.ui.detail.FileDetailActivity
import com.example.telegramstorage.ui.settings.SettingsActivity
import com.example.telegramstorage.ui.storage.StorageActivity
import com.example.telegramstorage.upload.UploadTracker
import com.example.telegramstorage.vault.VaultRoutes
import com.example.telegramstorage.vault.keys.VaultAutoLock
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.hypot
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
        setupBottomBar()
        openUploadIfAsked(intent)

        // Progress ring + chip around the plus, for every upload source.
        binding.uploadChip.setOnClickListener {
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
        categories.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { category ->
                val folder = GlassFolderView(this)
                folder.category = category
                folder.title = category.label(resources)
                folder.subtitle = getString(R.string.upload_sheet_own_channel)
                folder.isClickable = true
                folder.isFocusable = true
                folder.setOnClickListener {
                    sheet.dismiss()
                    startPick(category)
                }
                row.addView(folder, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(px(4), px(4), px(4), px(4))
                })
            }
            if (pair.size == 1) row.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f))
            column.addView(row)
        }
        column.addView(TextView(this).apply {
            TextViewCompat.setTextAppearance(this, R.style.Text_Row)
            setText(R.string.upload_sheet_private)
            gravity = Gravity.CENTER
            minHeight = px(56)
            Glass.apply(this, 28f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                sheet.dismiss()
                startActivity(VaultRoutes.browser(this@MainActivity, pickPrivate = true))
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(12)
        })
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

    private fun launchNavActivity(cls: Class<*>) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNavLaunchAt < NAV_DEBOUNCE_MS) return
        lastNavLaunchAt = now
        startActivity(Intent(this, cls).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /** Bottom bar: Home (this screen), Cloud (Storage), Calendar and Settings. Dust stays one tap away on the header's sparkle button and the home card. */
    private fun setupBottomBar() {
        binding.bottomBar.root.source = binding.blurSource
        binding.bottomBar.navHome.isSelected = true
        binding.bottomBar.navHome.setOnClickListener {
            binding.searchInput.setText("")
            binding.homeScroll.smoothScrollTo(0, 0)
        }
        binding.bottomBar.navStorage.setOnClickListener { launchNavActivity(StorageActivity::class.java) }
        binding.bottomBar.navCalendar.setOnClickListener { launchNavActivity(CalendarActivity::class.java) }
        binding.bottomBar.navAccount.setOnClickListener { launchNavActivity(SettingsActivity::class.java) }
    }

    /** The "See all" next to Categories: pick a category (the folder list the old Folders button opened). */
    private fun showFolders() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.cd_nav_folders)
            .setItems(categories.map { it.label(resources) }.toTypedArray()) { _, which ->
                startActivity(CategoryActivity.intent(this, categories[which]))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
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
        search.dustMonths.value = DustPolicy.months(this) // ... and so may the dust time
        renderUploadUi()
        homeCardViewModel.refresh() // Wi-Fi only, the dust time and the date may have changed
        home.refresh() // the dust time may have changed, so the dust numbers are rebuilt
    }

    /** The dust button and the card's Review button: that category's file list with the Dusty filter on, on the category with the most dust. */
    private fun reviewDust() {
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
        Glass.apply(binding.dustButton, 12f, insetHorizontalDp = 6f, insetVerticalDp = 4f)
        Glass.apply(binding.searchBar, 23f) // a full pill (46dp tall)
        Glass.apply(binding.storageCard, 22f)
        binding.storageCard.clipToOutline = true
        Glass.apply(binding.dustCard, 22f)
        binding.dustCard.clipToOutline = true
        binding.dustCard.setOnClickListener { reviewDust() }
        binding.categoriesSeeAll.setOnClickListener { showFolders() }
        binding.dustButton.setOnClickListener { reviewDust() }
        binding.storageCard.setOnClickListener { launchNavActivity(StorageActivity::class.java) }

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
            folder.setOnClickListener { startActivity(CategoryActivity.intent(this, category)) }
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
        binding.totalSize.text = totalText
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
        categories.take(3).forEachIndexed { index, category ->
            binding.statsRow.addView(statTile(category, state, index))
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
            setOnClickListener { startActivity(CategoryActivity.intent(context, category)) }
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

    /** The recent list (running upload on top), or the empty state when nothing is stored at all. */
    private fun renderRecent() {
        val loaded = lastState
        val items = listOfNotNull<RecentItem>(uploadingNow) + (loaded?.recent?.map { RecentItem.File(it) } ?: emptyList())
        recentAdapter.submitList(items)
        val empty = loaded != null && items.isEmpty() && loaded.totalFiles == 0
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
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_download -> downloadFile(file)
                R.id.action_share_link -> shareLink(file)
                R.id.action_keep -> viewModel.toggleKeepForever(listOf(file))
                R.id.action_delete -> confirmDelete(file)
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popup.show()
    }

    private fun downloadFile(file: TelegramFile) {
        Toast.makeText(this, R.string.detail_downloading, Toast.LENGTH_SHORT).show()
        viewModel.downloadFile(file)
    }

    private fun shareLink(file: TelegramFile) {
        val url = messageLink(file.channelId, file.messageId)
        if (url == null) {
            Toast.makeText(this, R.string.detail_cannot_open, Toast.LENGTH_SHORT).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, url)
        startActivity(Intent.createChooser(send, getString(R.string.recent_share_link)))
    }

    private fun confirmDelete(file: TelegramFile) {
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.detail_delete_confirm, file.fileName))
            .setPositiveButton(R.string.detail_delete) { _, _ -> viewModel.deleteFiles(listOf(file)) }
            .setNegativeButton(R.string.cancel, null)
            .show()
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
