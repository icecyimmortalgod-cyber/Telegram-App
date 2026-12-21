package com.example.telegramstorage.ui.main

import android.content.res.ColorStateList
import android.text.format.Formatter
import android.view.View
import com.example.telegramstorage.R
import com.example.telegramstorage.databinding.ViewHomeCardBinding

/**
 * Shows a [HomeCardState] on the card: the buddy's face, one line of text, and at most one button.
 * It never changes any file; the buttons only call the lambdas the screen gives it.
 */
class HomeCardController(
    private val binding: ViewHomeCardBinding,
    private val onRetry: () -> Unit,
    private val onDismissFailed: () -> Unit,
    private val onReview: () -> Unit,
    private val onDismissNudge: () -> Unit,
    private val onOpenProgress: () -> Unit,
) {
    private val context get() = binding.root.context
    private val res get() = context.resources

    /** Failure: error colours. Info (waiting for Wi-Fi, dust nudge): teal chip colours. Otherwise glass. */
    private fun applyStyle(state: HomeCardState) {
        val textColor: Int
        when (state) {
            is HomeCardState.Worried -> {
                Glass.solid(binding.root, R.color.v2_error_bg, 16f)
                textColor = context.getColor(R.color.v2_error)
            }
            HomeCardState.Sleepy, is HomeCardState.Cluttered -> {
                Glass.solid(binding.root, R.color.v2_sunken, 16f)
                textColor = context.getColor(R.color.v2_accent)
            }
            else -> {
                Glass.apply(binding.root, 16f)
                textColor = context.getColor(R.color.v2_text)
            }
        }
        binding.homeCardText.setTextColor(textColor)
        binding.homeCardButton.setTextColor(
            if (state is HomeCardState.Worried || state is HomeCardState.Cluttered || state == HomeCardState.Sleepy) textColor
            else context.getColor(R.color.v2_accent),
        )
        binding.homeCardClose.imageTintList = ColorStateList.valueOf(textColor)
    }

    fun render(state: HomeCardState) {
        val text: String
        val mood: CloudBuddyView.Mood
        var buttonLabel: Int? = null
        var onButton: (() -> Unit)? = null
        var onClose: (() -> Unit)? = null
        var tapOpensProgress = false

        when (state) {
            is HomeCardState.Worried -> {
                text = res.getQuantityString(R.plurals.home_card_worried, state.failed, state.failed)
                mood = CloudBuddyView.Mood.WORRIED
                buttonLabel = R.string.home_card_retry
                onButton = onRetry
                onClose = onDismissFailed
            }
            is HomeCardState.Busy -> {
                text = res.getQuantityString(R.plurals.home_card_busy, state.files, state.files)
                mood = CloudBuddyView.Mood.BUSY
                tapOpensProgress = true
            }
            HomeCardState.Sleepy -> {
                text = context.getString(R.string.home_card_sleepy)
                mood = CloudBuddyView.Mood.SLEEPY
            }
            is HomeCardState.Cluttered -> {
                val plural = when (state.months) {
                    6 -> R.plurals.home_card_dust_6
                    24 -> R.plurals.home_card_dust_24
                    else -> R.plurals.home_card_dust_12
                }
                text = res.getQuantityString(plural, state.files, state.files, Formatter.formatShortFileSize(context, state.bytes))
                mood = CloudBuddyView.Mood.CLUTTERED
                buttonLabel = R.string.home_card_review
                onButton = onReview
                onClose = onDismissNudge
            }
            is HomeCardState.Celebrating -> {
                text = when (val r = state.reason) {
                    is Celebration.Uploaded -> res.getQuantityString(R.plurals.home_card_uploaded, r.files, r.files)
                    is Celebration.Freed -> context.getString(R.string.home_card_freed, Formatter.formatShortFileSize(context, r.bytes))
                }
                mood = CloudBuddyView.Mood.CELEBRATING
            }
            HomeCardState.Happy -> {
                text = context.getString(R.string.home_card_happy)
                mood = CloudBuddyView.Mood.HAPPY
            }
        }

        // "All tidy" needs no attention: the banner is hidden. Everything else shows it.
        val tidy = state == HomeCardState.Happy
        binding.root.visibility = if (tidy) View.GONE else View.VISIBLE
        applyStyle(state)

        binding.buddy.setMood(mood)
        binding.homeCardText.text = text

        binding.homeCardButton.visibility = if (buttonLabel != null) View.VISIBLE else View.GONE
        if (buttonLabel != null) binding.homeCardButton.setText(buttonLabel)
        binding.homeCardButton.setOnClickListener(onButton?.let { action -> View.OnClickListener { action() } })

        binding.homeCardClose.visibility = if (onClose != null) View.VISIBLE else View.GONE
        binding.homeCardClose.setOnClickListener(onClose?.let { action -> View.OnClickListener { action() } })

        // While uploading, tapping the card opens the progress sheet.
        binding.root.isClickable = tapOpensProgress
        binding.root.setOnClickListener(if (tapOpensProgress) View.OnClickListener { onOpenProgress() } else null)
        binding.root.contentDescription =
            if (tapOpensProgress) "$text. ${context.getString(R.string.home_card_open_progress)}" else null
    }
}
