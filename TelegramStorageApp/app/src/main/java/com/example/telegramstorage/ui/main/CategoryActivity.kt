package com.example.telegramstorage.ui.main

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.example.telegramstorage.data.DustPolicy
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.databinding.ActivityCategoryBinding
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
        supportActionBar?.title = category.label(resources)

        search.dustMonths.value = DustPolicy.months(this)
        if (savedInstanceState == null) {
            // Only on first open; a rotation keeps whatever the user has since chosen.
            search.dusty.value = intent.getBooleanExtra(EXTRA_DUSTY, false)
            supportFragmentManager.beginTransaction()
                .replace(binding.categoryContainer.id, CategoryFragment.create(category))
                .commit()
        }
    }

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

        /** Intent that opens [category]; with [dusty] true the Dusty filter starts switched on. */
        fun intent(context: Context, category: FileCategory, dusty: Boolean = false): Intent =
            Intent(context, CategoryActivity::class.java)
                .putExtra(EXTRA_CATEGORY, category.name)
                .putExtra(EXTRA_DUSTY, dusty)
    }
}
