package com.example.telegramstorage.ui.main

import com.example.telegramstorage.ui.categoryItem
import com.example.telegramstorage.ui.showPickerSheet
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.PagingDataAdapter
import androidx.paging.insertSeparators
import androidx.paging.map
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.telegramstorage.R
import com.example.telegramstorage.data.DustPolicy
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.ListSpec
import com.example.telegramstorage.data.MonthBucket
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.ThumbnailLoader
import com.example.telegramstorage.databinding.FragmentCategoryBinding
import com.example.telegramstorage.ui.Haptics
import com.example.telegramstorage.ui.IdempotencyGuard
import com.example.telegramstorage.ui.SkeletonDrawable
import com.google.android.material.card.MaterialCardView
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@AndroidEntryPoint
class CategoryFragment : Fragment() {

    private var _binding: FragmentCategoryBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: FileAdapter
    private lateinit var category: FileCategory

    private val viewModel: CategoryViewModel by viewModels()
    private val search: SearchViewModel by activityViewModels()

    @Inject lateinit var thumbnailLoader: ThumbnailLoader

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        category = FileCategory.valueOf(
            requireArguments().getString("category", FileCategory.IMAGES.name)
        )
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentCategoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listEmpty = false // a recreated view starts with the list until the first load finishes

        adapter = FileAdapter(
            requireContext(), thumbnailLoader, viewLifecycleOwner.lifecycleScope, category,
            onSelectionChanged = { count -> updateActionMode(count) },
        ) { file ->
            val intent = android.content.Intent(requireContext(), com.example.telegramstorage.ui.detail.FileDetailActivity::class.java)
            intent.putExtra("file_id", file.id)
            startActivity(intent)
        }

        // Photos and videos: Google Photos-style square grid with day headers.
        // Everything else: a clean list.
        val layoutManager = if (category == FileCategory.IMAGES || category == FileCategory.VIDEOS) {
            GridLayoutManager(requireContext(), GRID_COLUMNS).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int) = if (adapter.isHeader(position)) GRID_COLUMNS else 1
                }
            }
        } else {
            LinearLayoutManager(requireContext())
        }
        binding.fileRecycler.layoutManager = layoutManager
        binding.fileRecycler.adapter = adapter

        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ -> binding.fileRecycler.canScrollVertically(-1) }
        binding.swipeRefresh.setColorSchemeResources(R.color.v2_accent)
        binding.swipeRefresh.setProgressBackgroundColorSchemeResource(R.color.v2_card)
        binding.swipeRefresh.setOnRefreshListener { viewModel.refresh(category) }

        observeFiles()
    }

    override fun onDestroyView() {
        bucketsJob?.cancel()
        bucketsJob = null
        actionMode?.finish()
        actionMode = null
        binding.fileRecycler.adapter = null
        _binding = null
        super.onDestroyView()
    }

    private var listEmpty = false

    // ---- Multi-select (long-press a file, tap more, then delete) ----

    private var actionMode: ActionMode? = null

    private val actionModeCallback = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: android.view.Menu): Boolean {
            mode.menuInflater.inflate(R.menu.selection_menu, menu)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: android.view.Menu) = false

        override fun onActionItemClicked(mode: ActionMode, item: android.view.MenuItem): Boolean {
            when (item.itemId) {
                R.id.action_delete -> confirmDeleteSelected()
                R.id.action_keep -> {
                    viewModel.toggleKeepForever(adapter.selectedFiles())
                    mode.finish()
                }
                R.id.action_move -> chooseMoveTarget()
                else -> return false
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            actionMode = null
            adapter.clearSelection()
        }
    }

    /** Starts, updates or ends the selection bar to match how many files are selected. */
    private fun updateActionMode(count: Int) {
        if (count == 0) {
            actionMode?.finish()
            return
        }
        if (actionMode == null) {
            actionMode = (requireActivity() as AppCompatActivity).startSupportActionMode(actionModeCallback)
        }
        actionMode?.title = resources.getQuantityString(R.plurals.selection_count, count, count)
    }

    private fun chooseMoveTarget() {
        val files = adapter.selectedFiles()
        if (files.isEmpty()) return
        val targets = FileCategory.values().filter { it != category }
        requireContext().showPickerSheet(
            getString(R.string.move_dialog_title),
            getString(R.string.move_dialog_message),
            targets.map { requireContext().categoryItem(it) },
        ) {
            viewModel.moveFiles(files, targets[it])
            actionMode?.finish()
        }
    }

    private fun confirmDeleteSelected() {
        val files = adapter.selectedFiles()
        if (files.isEmpty()) return
        val key = "batch_delete:${files.joinToString(",") { it.id.toString() }}"
        if (!IdempotencyGuard.runOnce(key)) return
        Haptics.gestureStart(binding.root)
        viewModel.deleteFiles(files, notify = false)
        actionMode?.finish()
        val msg = resources.getQuantityString(R.plurals.selection_deleted, files.size)
        Snackbar.make(binding.root, msg, Snackbar.LENGTH_LONG)
            .setAction(R.string.snackbar_undo) {
                Haptics.confirm(binding.root)
                viewModel.restoreFiles(files)
            }
            .show()
    }

    override fun onStop() {
        actionMode?.finish() // a selection should not outlive the screen (or a swipe to another tab's fragment)
        super.onStop()
    }

    /** Shows the empty view ("Tap Upload..." or "No matches" while searching) or the list. */
    private fun updateEmptyState() {
        val b = _binding ?: return
        val query = search.query.value.trim()
        if (search.dusty.value && query.isEmpty()) {
            b.emptyTitle.setText(R.string.dust_empty_title)
            b.emptyHint.setText(R.string.dust_empty_hint)
            b.emptyView.visibility = if (listEmpty) View.VISIBLE else View.GONE
            b.fileRecycler.visibility = if (listEmpty) View.GONE else View.VISIBLE
            return
        }
        when (emptyStateFor(query)) {
            EmptyState.NO_FILES -> {
                b.emptyTitle.setText(R.string.empty_title)
                b.emptyHint.setText(R.string.no_files)
            }
            EmptyState.NO_MATCHES -> {
                b.emptyTitle.setText(R.string.search_no_matches_title)
                b.emptyHint.text = getString(R.string.search_no_matches_hint, query)
            }
        }
        b.emptyView.visibility = if (listEmpty) View.VISIBLE else View.GONE
        b.fileRecycler.visibility = if (listEmpty) View.GONE else View.VISIBLE
    }

    private fun observeFiles() {
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.refreshing.collect { binding.swipeRefresh.isRefreshing = it } }
                launch {
                    viewModel.messages.collect {
                        android.widget.Toast.makeText(requireContext(), it.resolve(requireContext()), android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        adapter.addLoadStateListener { state ->
            val b = _binding ?: return@addLoadStateListener
            val initialLoading = state.refresh is LoadState.Loading && adapter.itemCount == 0 && !b.swipeRefresh.isRefreshing
            b.progress.visibility = if (initialLoading) View.VISIBLE else View.GONE
            // Only judge "empty" once the first page has finished loading.
            listEmpty = state.refresh is LoadState.NotLoading && adapter.itemCount == 0
            updateEmptyState()
            if (state.refresh is LoadState.NotLoading) {
                if (pendingScrollTop) {
                    pendingScrollTop = false
                    b.fileRecycler.scrollToPosition(0)
                }
                // Files were added, deleted or kept: the months on the rail may have changed.
                lastSpec?.let { spec -> requestBuckets(spec) }
            }
        }
        // The wording depends on the search box, which can change without the list reloading yet.
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { search.query.collect { updateEmptyState() } }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.pagedFiles(category, search.specs(category)).collectLatest {
                    adapter.submitFiles(it, dayHeaders = !search.biggestFirst.value)
                }
            }
        }
        setUpFilters()
        setUpTimeline()
    }

    // ---- Dusty filter, sort, timeline ----

    private var buckets: List<MonthBucket> = emptyList()
    private var lastSpec: ListSpec? = null
    private var pendingScrollTop = false
    private var bucketsJob: Job? = null
    private val ymFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM", Locale.US)
    private val monthDisplayFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM yyyy", Locale.getDefault())

    private fun setUpFilters() {
        binding.dustyChip.setOnCheckedChangeListener { _, checked -> search.dusty.value = checked }
        binding.biggestChip.setOnCheckedChangeListener { _, checked -> search.biggestFirst.value = checked }
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    search.dusty.collect {
                        if (binding.dustyChip.isChecked != it) binding.dustyChip.isChecked = it
                        updateEmptyState()
                    }
                }
                launch {
                    search.biggestFirst.collect {
                        if (binding.biggestChip.isChecked != it) binding.biggestChip.isChecked = it
                    }
                }
            }
        }
    }

    private fun setUpTimeline() {
        // Dragging the rail: start the list at that month (rows above it load when scrolling up).
        binding.timelineRail.onScrub = { index ->
            val newOffset = buckets.take(index).sumOf { it.n }
            if (newOffset != viewModel.startOffset.value) {
                pendingScrollTop = true
                viewModel.startOffset.value = newOffset
            } else {
                binding.fileRecycler.scrollToPosition(0)
            }
        }
        binding.fileRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy != 0) followRail()
            }
        })
        viewLifecycleOwner.lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                search.specs(category).collectLatest { spec ->
                    lastSpec = spec
                    // A different filter starts from the newest again; coming back to the screen keeps the position.
                    val key = Triple(spec.query, spec.dustyOnly, spec.biggestFirst)
                    if (viewModel.lastFilterKey != key) {
                        viewModel.lastFilterKey = key
                        viewModel.startOffset.value = 0
                        pendingScrollTop = true
                    }
                    requestBuckets(spec)
                }
            }
        }
    }

    /** Keeps at most one bucket query in flight so rapid list refreshes cannot pile up stale work. */
    private fun requestBuckets(spec: ListSpec) {
        bucketsJob?.cancel()
        bucketsJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                loadBuckets(spec)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the previous rail state if a transient DB error occurs.
            }
        }
    }

    private suspend fun loadBuckets(spec: ListSpec) {
        // The timeline only means something in date order.
        val months = if (spec.biggestFirst) emptyList() else viewModel.monthBuckets(spec)
        buckets = months
        renderDustCard(spec.dustyOnly, months.sumOf { it.dusty }, counted = !spec.biggestFirst)
        _binding?.timelineRail?.setMonths(months.map { monthLabel(it.ym) }, IntArray(months.size) { months[it].dusty })
    }

    /** The summary above the dusty list; the empty state takes over when there is nothing dusty. */
    private fun renderDustCard(dustyOnly: Boolean, count: Int, counted: Boolean) {
        val b = _binding ?: return
        b.dustCard.visibility = if (dustyOnly && (!counted || count > 0)) View.VISIBLE else View.GONE
        b.dustTitle.text =
            if (counted) resources.getQuantityString(R.plurals.dust_card_count, count, count)
            else getString(R.string.dust_card_title)
        b.dustHint.text = getString(R.string.dust_card_hint, DustPolicy.months(requireContext()))
    }

    private fun monthLabel(ym: String): String = try {
        YearMonth.parse(ym, ymFormatter).format(monthDisplayFormatter)
    } catch (_: Exception) {
        ym
    }

    /** The list scrolled by itself: put the rail's handle on the month of the first visible file. */
    private fun followRail() {
        val b = _binding ?: return
        val lm = b.fileRecycler.layoutManager as? LinearLayoutManager ?: return
        val first = lm.findFirstVisibleItemPosition()
        if (first < 0) return
        val zone = ZoneId.systemDefault()
        for (p in first until minOf(first + 4, adapter.itemCount)) {
            val file = (adapter.peek(p) as? Row.Item)?.file ?: continue
            val ym = YearMonth.from(Instant.ofEpochMilli(file.displayDate.time).atZone(zone)).format(ymFormatter)
            val idx = buckets.indexOfFirst { it.ym == ym }
            if (idx >= 0) b.timelineRail.follow(idx)
            return
        }
    }

    companion object {
        private const val GRID_COLUMNS = 3

        fun create(category: FileCategory): CategoryFragment {
            val fragment = CategoryFragment()
            val args = Bundle().apply { putString("category", category.name) }
            fragment.arguments = args
            return fragment
        }
    }
}

/** Rows shown in the list: a day header or a file. */
internal sealed class Row {
    data class Header(val title: String) : Row()
    data class Item(val file: TelegramFile) : Row()
}

/**
 * Photos/videos: square thumbnails grouped by day (like Google Photos).
 * Documents/PDFs/other: simple rows with a coloured type icon.
 */
internal class FileAdapter(
    private val context: android.content.Context,
    private val loader: ThumbnailLoader,
    private val scope: kotlinx.coroutines.CoroutineScope,
    category: FileCategory,
    private val onSelectionChanged: (Int) -> Unit,
    private val onClick: (TelegramFile) -> Unit,
) : PagingDataAdapter<Row, RecyclerView.ViewHolder>(DIFF) {

    /** Files picked for a bulk action, by row id. While any are selected a tap toggles instead of opening. */
    private val selected = LinkedHashMap<Long, TelegramFile>()

    private val sameYearDayFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("EEE, d MMM", Locale.getDefault())
    private val otherYearDayFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())

    fun selectedFiles(): List<TelegramFile> = selected.values.toList()

    fun clearSelection() {
        if (selected.isEmpty()) return
        selected.clear()
        notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
        onSelectionChanged(0)
    }

    private fun toggle(file: TelegramFile) {
        if (selected.remove(file.id) == null) selected[file.id] = file
        notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
        onSelectionChanged(selected.size)
    }

    private fun onTap(file: TelegramFile) {
        if (selected.isNotEmpty()) toggle(file) else onClick(file)
    }

    private fun applySelection(holder: RecyclerView.ViewHolder, file: TelegramFile) {
        val on = file.id in selected
        when (holder) {
            is PhotoHolder -> {
                holder.itemView.scaleX = if (on) 0.88f else 1f
                holder.itemView.scaleY = if (on) 0.88f else 1f
                val mark = if (on) View.VISIBLE else View.GONE
                holder.itemView.findViewById<View>(R.id.selectionBorder).visibility = mark
                holder.itemView.findViewById<View>(R.id.selectionCheck).visibility = mark
                holder.itemView.isSelected = on
                ViewCompat.setStateDescription(
                    holder.itemView,
                    if (on) context.getString(R.string.cd_selected) else null,
                )
            }
            is RowHolder -> (holder.itemView as? MaterialCardView)?.let {
                it.isCheckable = true
                it.isChecked = on
            }
        }
    }

    private val gridMode = category == FileCategory.IMAGES || category == FileCategory.VIDEOS
    private val thumbPx = (context.resources.displayMetrics.widthPixels / 3).coerceAtLeast(160)

    /** peek() never triggers a page load, so this is safe to call from the span-size lookup. */
    fun isHeader(position: Int) = position in 0 until itemCount && peek(position) is Row.Header

    /** Feeds one paged snapshot to the list; grid mode inserts a day header between days. */
    suspend fun submitFiles(data: PagingData<TelegramFile>, dayHeaders: Boolean = true) {
        var rows: PagingData<Row> = data.map { Row.Item(it) }
        if (gridMode && dayHeaders) {
            rows = rows.insertSeparators { before: Row?, after: Row? ->
                val next = (after as? Row.Item)?.file ?: return@insertSeparators null
                val prev = (before as? Row.Item)?.file
                val label = dayLabel(next.displayDate)
                if (prev == null || dayLabel(prev.displayDate) != label) Row.Header(label) else null
            }
        }
        submitData(rows)
    }

    private fun dayLabel(date: java.util.Date): String {
        val zone = ZoneId.systemDefault()
        val local = Instant.ofEpochMilli(date.time).atZone(zone).toLocalDate()
        val today = LocalDate.now(zone)
        val dayDiff = ChronoUnit.DAYS.between(local, today)
        return when {
            dayDiff == 0L -> context.getString(R.string.today)
            dayDiff == 1L -> context.getString(R.string.yesterday)
            local.year == today.year -> local.format(sameYearDayFormatter)
            else -> local.format(otherYearDayFormatter)
        }
    }

    override fun getItemViewType(position: Int): Int = when {
        peek(position) is Row.Header -> TYPE_HEADER
        gridMode -> TYPE_PHOTO
        else -> TYPE_ROW
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(inflater.inflate(R.layout.item_header, parent, false))
            TYPE_PHOTO -> PhotoHolder(inflater.inflate(R.layout.item_photo, parent, false))
            else -> RowHolder(inflater.inflate(R.layout.item_file, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = getItem(position)
        if (row == null) {
            when (holder) {
                is HeaderHolder -> holder.text.text = ""
                is PhotoHolder -> holder.bindPlaceholder()
                is RowHolder -> holder.bindPlaceholder()
            }
            return
        }
        when (row) {
            is Row.Header -> (holder as HeaderHolder).text.text = row.title
            is Row.Item -> {
                if (holder is PhotoHolder) holder.bind(row.file) else (holder as RowHolder).bind(row.file)
                applySelection(holder, row.file)
            }
        }
    }

    /** A selection change only restyles the visible rows; it does not reload their thumbnails. */
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
            return
        }
        (peek(position) as? Row.Item)?.let { applySelection(holder, it.file) }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is PhotoHolder) holder.cancel()
    }

    private inner class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        val text: android.widget.TextView = view.findViewById(R.id.headerText)
    }

    private inner class PhotoHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val image: android.widget.ImageView = view.findViewById(R.id.photo)
        private val badge: View = view.findViewById(R.id.videoBadge)
        private val ageChip: android.widget.TextView = view.findViewById(R.id.ageChip)
        private var job: Job? = null
        private var boundId = -1L

        fun bindPlaceholder() {
            cancel()
            boundId = -1L
            val d = context.resources.displayMetrics.density
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) image.setRenderEffect(null)
            image.alpha = 1f
            image.setImageDrawable(SkeletonDrawable(12f * d))
            itemView.findViewById<View>(R.id.selectionBorder).visibility = View.GONE
            itemView.findViewById<View>(R.id.selectionCheck).visibility = View.GONE
            badge.visibility = View.GONE
            ageChip.visibility = View.GONE
            itemView.scaleX = 1f
            itemView.scaleY = 1f
            itemView.isSelected = false
            itemView.contentDescription = null
            ViewCompat.setStateDescription(itemView, null)
            itemView.setOnClickListener(null)
            itemView.setOnLongClickListener(null)
        }

        fun bind(file: TelegramFile) {
            cancel()
            boundId = file.id
            badge.visibility = if (file.category == FileCategory.VIDEOS) View.VISIBLE else View.GONE
            showAge(file, ageChip)
            itemView.contentDescription = context.getString(R.string.cd_photo_thumbnail, file.fileName)
            itemView.setOnClickListener {
                Haptics.tap(itemView)
                onTap(file)
            }
            itemView.setOnLongClickListener {
                Haptics.longPress(itemView)
                toggle(file)
                true
            }

            val ready = loader.cached(file)
            if (ready != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) image.setRenderEffect(null)
                image.alpha = 1f
                image.setImageBitmap(ready)
                return
            }
            // Instant blurred tiny preview, then smooth crossfade to the full thumbnail.
            val mini = loader.mini(file)
            if (mini != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    image.setRenderEffect(RenderEffect.createBlurEffect(12f, 12f, Shader.TileMode.CLAMP))
                }
                image.alpha = 0.85f
                image.setImageBitmap(mini)
            } else {
                val d = context.resources.displayMetrics.density
                image.setImageDrawable(SkeletonDrawable(12f * d))
            }
            if (file.thumbFileId == null) return
            job = scope.launch {
                val bmp = loader.load(file, thumbPx)
                if (bmp != null && boundId == file.id) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) image.setRenderEffect(null)
                    image.setImageBitmap(bmp)
                    image.alpha = 0.72f
                    image.animate().alpha(1f).setDuration(180L).start()
                }
            }
        }

        fun cancel() {
            job?.cancel()
            job = null
        }
    }

    private inner class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val name: android.widget.TextView = view.findViewById(R.id.fileName)
        private val meta: android.widget.TextView = view.findViewById(R.id.fileSize)
        private val icon: android.widget.ImageView = view.findViewById(R.id.fileIcon)
        private val ageChip: android.widget.TextView = view.findViewById(R.id.ageChip)

        fun bindPlaceholder() {
            val d = context.resources.displayMetrics.density
            name.text = "                "
            name.background = SkeletonDrawable(6f * d)
            meta.text = "          "
            meta.background = SkeletonDrawable(5f * d)
            icon.setImageDrawable(SkeletonDrawable(8f * d))
            ageChip.visibility = View.GONE
            (itemView as? MaterialCardView)?.let {
                it.isCheckable = false
                it.isChecked = false
            }
            itemView.setOnClickListener(null)
            itemView.setOnLongClickListener(null)
        }

        fun bind(file: TelegramFile) {
            name.background = null
            meta.background = null
            name.text = file.fileName
            showAge(file, ageChip)
            val size = android.text.format.Formatter.formatShortFileSize(context, file.fileSize.coerceAtLeast(0L))
            val date = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(file.uploadedAt)
            meta.text = "$size · $date"
            icon.setImageResource(
                when (file.category) {
                    FileCategory.PDFS -> R.drawable.ic_line_pdf
                    FileCategory.DOCUMENTS -> R.drawable.ic_line_doc
                    FileCategory.VIDEOS -> R.drawable.ic_line_video
                    FileCategory.IMAGES -> R.drawable.ic_line_image
                    else -> R.drawable.ic_line_folder
                },
            )
            itemView.setOnClickListener {
                Haptics.tap(itemView)
                onTap(file)
            }
            itemView.setOnLongClickListener {
                Haptics.longPress(itemView)
                toggle(file)
                true
            }
        }
    }

    /**
     * Age label ("1y", "2y", "3y+") for a file untouched for a long time. The preview is not faded, so it stays
     * readable. Files marked keep-forever never show a label.
     */
    private fun showAge(file: TelegramFile, chip: android.widget.TextView) {
        val age = DustPolicy.ageMonths(file.dustReference, System.currentTimeMillis())
        val text = if (file.keepForever) null else DustPolicy.ageChip(age)
        chip.text = text
        chip.visibility = if (text != null) View.VISIBLE else View.GONE
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(a: Row, b: Row) = when {
                a is Row.Item && b is Row.Item -> a.file.id == b.file.id
                a is Row.Header && b is Row.Header -> a.title == b.title
                else -> false
            }
            override fun areContentsTheSame(a: Row, b: Row) = a == b
        }
        const val PAYLOAD_SELECTION = "selection"
        const val TYPE_HEADER = 0
        const val TYPE_PHOTO = 1
        const val TYPE_ROW = 2
    }
}
