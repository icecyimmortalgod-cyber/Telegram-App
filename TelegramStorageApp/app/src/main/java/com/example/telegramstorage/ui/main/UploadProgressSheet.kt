package com.example.telegramstorage.ui.main

import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.telegramstorage.R
import com.example.telegramstorage.databinding.SheetUploadsBinding
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.release.UploadPolicy
import com.example.telegramstorage.upload.UploadQueueModel
import com.example.telegramstorage.upload.UploadQueueModel.State
import com.example.telegramstorage.upload.UploadTracker
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import com.example.telegramstorage.ui.showFromTap
import com.example.telegramstorage.ui.widget.LiquidPillView

/**
 * The upload queue: one summary (percent, speed, time left, files done) and a list of what is
 * uploading now, what waits in the queue, what failed and what is done. Covers manual uploads,
 * shared files and auto backup.
 */
class UploadProgressSheet : BottomSheetDialogFragment() {

    private val viewModel: CategoryViewModel by activityViewModels()

    private var binding: SheetUploadsBinding? = null
    private lateinit var adapter: UploadsAdapter

    override fun getTheme(): Int = R.style.V2_BottomSheet

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val b = SheetUploadsBinding.inflate(inflater, container, false)
        binding = b
        adapter = UploadsAdapter(
            onCancel = { id -> viewModel.cancelUpload(id) },
            onHeaderAction = { action ->
                when (action) {
                    UploadsAdapter.Action.RETRY -> viewModel.retryFailed()
                    UploadsAdapter.Action.CLEAR -> UploadTracker.clearDone()
                }
            },
        )
        b.uploadsList.layoutManager = LinearLayoutManager(requireContext())
        b.uploadsList.adapter = adapter
        b.uploadsList.itemAnimator = null // rows update many times a second; no flicker
        b.uploadsCancelAll.setOnClickListener {
            val dialog = MaterialAlertDialogBuilder(requireContext(), R.style.V2_Dialog)
                .setTitle(R.string.upload_cancel_all)
                .setMessage(R.string.upload_cancel_all_confirm)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.upload_cancel_all) { _, _ ->
                    viewModel.cancelUploads()
                    dismiss()
                }
                .showFromTap()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setTextColor(requireContext().getColor(R.color.v2_error))
        }
        return b.root
    }

    override fun onStart() {
        super.onStart()
        // Open fully: this is the place to watch the whole queue. It wears the glass panel, and on Android 12+
        // the screen behind blurs once the sheet has arrived (blurring while it moves drops frames).
        (dialog as? BottomSheetDialog)?.let { d ->
            d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundResource(R.drawable.bg_sheet_glass)
            d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            d.behavior.skipCollapsed = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                d.window?.let { window ->
                    window.decorView.postDelayed({
                        if (d.isShowing) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                            window.attributes = window.attributes.also {
                                it.blurBehindRadius = (24 * resources.displayMetrics.density).toInt()
                            }
                        }
                    }, SHEET_ENTER_MS)
                }
            }
        }
    }

    @OptIn(FlowPreview::class)
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(viewModel.activeUploads, viewModel.failedUploads, UploadTracker.items) { active, failed, tracked ->
                    UploadQueueModel.build(active, failed, tracked)
                }.sample(RENDER_INTERVAL_MS).collect { render(it) }
            }
        }
    }

    override fun onDestroyView() {
        binding?.uploadsList?.adapter = null
        binding = null
        super.onDestroyView()
    }

    private fun render(model: UploadQueueModel.Model) {
        val b = binding ?: return
        val ctx = requireContext()
        val s = model.summary

        b.uploadsEmpty.visibility = if (model.isEmpty) View.VISIBLE else View.GONE
        b.uploadsSummary.visibility = if (s.totalFiles > 0) View.VISIBLE else View.GONE
        b.uploadsCancelAll.visibility = if (model.uploading.isNotEmpty() || model.waiting.isNotEmpty()) View.VISIBLE else View.GONE

        b.uploadsPercent.text = if (s.percent >= 0) getString(R.string.upload_summary_percent, s.percent) else getString(R.string.upload_summary_unknown)
        b.uploadsFilesDone.text = getString(R.string.upload_summary_files, s.doneFiles, s.totalFiles)
        b.uploadsPill.bind(
            SUMMARY_KEY,
            when {
                s.percent >= 100 -> LiquidPillView.Mode.DONE
                s.percent >= 0 -> LiquidPillView.Mode.PROGRESS
                else -> LiquidPillView.Mode.INDETERMINATE
            },
            s.percent,
        )
        b.uploadsSpeed.text = if (s.speedBps > 0) getString(R.string.progress_speed, Formatter.formatShortFileSize(ctx, s.speedBps)) else getString(R.string.upload_summary_unknown)
        b.uploadsEta.text = when {
            s.etaSeconds >= 0 -> formatEta(s.etaSeconds)
            model.uploading.any { it.state == State.UPLOADING } -> getString(R.string.upload_summary_calculating)
            else -> getString(R.string.upload_summary_unknown)
        }
        b.uploadsSize.text = if (s.totalBytes > 0) {
            getString(R.string.upload_size_of, Formatter.formatShortFileSize(ctx, s.sentBytes), Formatter.formatShortFileSize(ctx, s.totalBytes))
        } else {
            resources.getQuantityString(R.plurals.storage_files, s.totalFiles, s.totalFiles)
        }
        val hasPending = model.uploading.isNotEmpty() || model.waiting.isNotEmpty()
        val waitingCharging = hasPending && !UploadPolicy.canUpload(ctx)
        val waitingWifi = hasPending && !waitingCharging && !NetworkPolicy.canUpload(ctx)
        b.uploadsNote.visibility = if (waitingCharging || waitingWifi) View.VISIBLE else View.GONE
        if (waitingCharging) {
            b.uploadsNote.text = getString(R.string.upload_charging_required)
        } else if (waitingWifi) {
            b.uploadsNote.text = getString(R.string.progress_waiting_wifi)
        }

        val entries = ArrayList<UploadsAdapter.Entry>()
        fun section(titleText: String, rows: List<UploadQueueModel.Row>, action: UploadsAdapter.Action? = null, actionLabel: Int = 0) {
            if (rows.isEmpty()) return
            entries += UploadsAdapter.Entry.Header(titleText, if (action != null) getString(actionLabel) else null, action)
            rows.forEach { entries += UploadsAdapter.Entry.FileRow(it, detailOf(it), percentOf(it)) }
        }
        // Every section says how many files it holds, so it is clear what is done, what is still to go and what failed.
        section("${getString(R.string.upload_section_uploading)} (${model.uploading.size})", model.uploading)
        section("${getString(R.string.upload_section_queue)} (${model.waiting.size})", model.waiting.take(MAX_WAITING_ROWS))
        section("${getString(R.string.upload_section_failed)} (${model.failed.size})", model.failed, UploadsAdapter.Action.RETRY, R.string.banner_retry)
        section("${getString(R.string.upload_section_done)} (${model.done.size})", model.done, UploadsAdapter.Action.CLEAR, R.string.upload_clear)
        adapter.submitList(entries)
    }

    private fun percentOf(r: UploadQueueModel.Row): String = when {
        r.state == State.UPLOADING && r.percent >= 0 -> getString(R.string.upload_summary_percent, r.percent)
        else -> ""
    }

    private fun detailOf(r: UploadQueueModel.Row): String {
        val ctx = requireContext()
        val size = if (r.sizeBytes > 0) Formatter.formatShortFileSize(ctx, r.sizeBytes) else null
        return when (r.state) {
            State.UPLOADING -> {
                val parts = ArrayList<String>()
                if (r.sizeBytes > 0) {
                    parts += getString(R.string.upload_size_of, Formatter.formatShortFileSize(ctx, r.sentBytes), Formatter.formatShortFileSize(ctx, r.sizeBytes))
                }
                if (r.speedBps > 0) parts += getString(R.string.progress_speed, Formatter.formatShortFileSize(ctx, r.speedBps))
                if (r.etaSeconds > 0) parts += getString(R.string.progress_eta, formatEta(r.etaSeconds))
                parts.joinToString(" · ")
            }
            State.PREPARING -> listOfNotNull(getString(R.string.upload_preparing_file), size).joinToString(" · ")
            State.STARTING -> getString(R.string.upload_starting_file)
            State.WAITING -> listOfNotNull(getString(R.string.upload_queue_position, r.position), size).joinToString(" · ")
            State.FAILED -> listOfNotNull(r.error?.takeIf { it.isNotBlank() }, size).joinToString(" · ")
            State.DONE -> getString(R.string.upload_done_file, size ?: "")
        }
    }

    private fun formatEta(seconds: Long): String = when {
        seconds < 60 -> getString(R.string.progress_seconds, seconds)
        seconds < 3600 -> getString(R.string.progress_minutes, (seconds + 59) / 60)
        else -> getString(R.string.progress_hours_minutes, seconds / 3600, (seconds % 3600 + 59) / 60)
    }

    companion object {
        const val TAG = "upload_progress"
        private const val RENDER_INTERVAL_MS = 120L
        private const val MAX_WAITING_ROWS = 200
        private const val SUMMARY_KEY = -1L
        private const val SHEET_ENTER_MS = 300L
    }
}
