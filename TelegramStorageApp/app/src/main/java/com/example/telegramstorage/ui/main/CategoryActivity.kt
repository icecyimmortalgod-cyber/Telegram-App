package com.example.telegramstorage.ui.main

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.example.telegramstorage.R
import com.example.telegramstorage.data.DustPolicy
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.SourceTag
import com.example.telegramstorage.databinding.ActivityCategoryBinding
import com.google.android.material.chip.Chip
import dagger.hilt.android.AndroidEntryPoint

/**
 * One category full-screen with a back arrow. It hosts the existing [CategoryFragment], so the list,
 * selection, move, keep and delete behaviour is unchanged.
 */
@AndroidEntryPoint
class CategoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCategoryBinding
    private val search: SearchViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val category = runCatching { FileCategory.valueOf(intent.getStringExtra(EXTRA_CATEGORY).orEmpty()) }
            .getOrNull()
        if (category == null) {
            finish()
            return
        }
        binding = ActivityCategoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Edge-to-edge: the gradient shows behind transparent system bars.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        setUpTypeChips(category)
        intent.getStringExtra(EXTRA_SOURCE)?.let { supportActionBar?.subtitle = sourceTitle(it) }

        search.dustMonths.value = DustPolicy.months(this)
        if (savedInstanceState == null) {
            // Only on first open; a rotation keeps whatever the user has since chosen.
            search.dusty.value = intent.getBooleanExtra(EXTRA_DUSTY, false)
            search.source.value = intent.getStringExtra(EXTRA_SOURCE)
            show(category)
        }
    }

    private fun show(category: FileCategory) {
        supportFragmentManager.beginTransaction()
            .replace(binding.categoryContainer.id, CategoryFragment.create(category))
            .commit()
    }

    /** One chip per file type; the dusty filter stays as it is when switching. */
    private fun setUpTypeChips(current: FileCategory) {
        supportActionBar?.title = current.label(resources)
        FileCategory.values().forEach { category ->
            val chip = layoutInflater.inflate(R.layout.item_type_chip, binding.typeChips, false) as Chip
            chip.id = View.generateViewId()
            chip.text = category.label(resources)
            binding.typeChips.addView(chip)
            if (category == current) chip.isChecked = true
            chip.setOnClickListener {
                if (intent.getStringExtra(EXTRA_CATEGORY) == category.name) return@setOnClickListener
                intent.putExtra(EXTRA_CATEGORY, category.name) // a rotation comes back to this type
                supportActionBar?.title = category.label(resources)
                show(category)
            }
        }
    }

    private fun sourceTitle(tag: String) =
        if (tag == SourceTag.UNTAGGED) getString(R.string.source_untagged) else tag

    override fun onResume() {
        super.onResume()
        // The dust time may have been changed in Settings.
        search.dustMonths.value = DustPolicy.months(this)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    companion object {
        private const val EXTRA_CATEGORY = "category"
        private const val EXTRA_DUSTY = "dusty"
        private const val EXTRA_SOURCE = "source"

        /** Intent that opens [category] showing only files from [source] (a tag, or SourceTag.UNTAGGED). */
        fun intent(context: Context, category: FileCategory, source: String): Intent =
            intent(context, category).putExtra(EXTRA_SOURCE, source)

        /** Intent that opens [category]; with [dusty] true the Dusty filter starts switched on. */
        fun intent(context: Context, category: FileCategory, dusty: Boolean = false): Intent =
            Intent(context, CategoryActivity::class.java)
                .putExtra(EXTRA_CATEGORY, category.name)
                .putExtra(EXTRA_DUSTY, dusty)
    }
}
