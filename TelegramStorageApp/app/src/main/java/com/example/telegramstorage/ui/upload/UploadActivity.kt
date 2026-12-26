package com.example.telegramstorage.ui.upload

import com.example.telegramstorage.ui.SingleClick
import com.example.telegramstorage.ui.haptics.Haptics
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import com.example.telegramstorage.upload.RemoveAfterUpload
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.telegramstorage.R
import com.example.telegramstorage.api.AuthService
import com.example.telegramstorage.api.AuthState
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.UploadFormat
import com.example.telegramstorage.databinding.ActivityUploadBinding
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.ui.applySystemBarInsets
import com.example.telegramstorage.ui.auth.LoginActivity
import com.example.telegramstorage.ui.main.CategoryViewModel
import com.example.telegramstorage.ui.main.UploadState
import com.example.telegramstorage.ui.settings.SettingsActivity
import com.example.telegramstorage.vault.VaultKeyManager
import com.example.telegramstorage.vault.VaultLockState
import com.example.telegramstorage.vault.VaultRoutes
import com.example.telegramstorage.vault.keys.VaultAutoLock
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@AndroidEntryPoint
class UploadActivity : AppCompatActivity() {

    private lateinit var binding: ActivityUploadBinding
    private val viewModel: CategoryViewModel by viewModels()
    private val selectionViewModel: UploadSelectionViewModel by viewModels()

    @Inject
    lateinit var authService: AuthService

    @Inject lateinit var vaultKeyManager: VaultKeyManager

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val safe = filterAllowedUris(uris)
        if (safe.isNotEmpty()) {
            selectionViewModel.setSelection(safe, fromShare = false)
        }
    }

    private fun renderSelection(ui: UploadSelectionViewModel.SelectionUi) {
        if (ui.items.isNotEmpty()) {
            binding.selectedFileLabel.text = ui.fileLabel
            binding.categoryText.text = ui.categoryLabel
            binding.selectedPreview.visibility = if (ui.preview != null) View.VISIBLE else View.GONE
            binding.pickPlaceholder.visibility = if (ui.preview != null) View.GONE else View.VISIBLE
            binding.selectedPreview.setImageBitmap(ui.preview)
        }
        refreshUploadButton()
        refreshQualityNote()
    }

    /** Shows which single destination is chosen. Private wins if state restore ever leaves both on. */
    private fun renderDestination() {
        val toPrivate = binding.privateSwitch.isPrivateChecked
        val vault = binding.vaultProtectSwitch.isProtectChecked && !toPrivate
        binding.destNormalRadio.isChecked = !toPrivate && !vault
        binding.destPrivateRadio.isChecked = toPrivate
        binding.destVaultRadio.isChecked = vault
    }

    /** The one-time "Telegram recompresses photos" note: only for a selection with photos, and only until it was acknowledged. */
    private fun refreshQualityNote() {
        val hasPhotos = selectionViewModel.selection.value.items.any { it.second == FileCategory.IMAGES }
        // One banner at a time: the Wi-Fi notice has priority over the one-time quality note.
        binding.qualityNotice.visibility =
            if (binding.wifiNotice.visibility != View.VISIBLE && UploadFormat.shouldShowQualityNote(this, hasPhotos)) View.VISIBLE
            else View.GONE
    }

    override fun onResume() {
        super.onResume()
        // The setting may have been switched in Settings while this screen was in the background.
        refreshQualityNote()
    }

    /** Files handed over by "Share" (ACTION_SEND / ACTION_SEND_MULTIPLE); empty for a normal launch. */
    private fun sharedUris(intent: Intent): List<Uri> {
        val streams = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return emptyList()
        }
        val raw = if (streams.isNotEmpty()) {
            streams
        } else {
            val clip = intent.clipData ?: return emptyList()
            (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
        }
        return filterAllowedUris(raw)
    }

    /** Rejects file:// URIs and external references to our own FileProvider authority. */
    private fun filterAllowedUris(uris: List<Uri>): List<Uri> {
        val ownProvider = "$packageName.fileprovider".lowercase()
        return uris.filter { uri ->
            uri.scheme?.equals("content", ignoreCase = true) == true &&
                uri.authority?.equals(ownProvider, ignoreCase = true) != true
        }
    }

    private val vaultSetupLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && vaultKeyManager.state.value == VaultLockState.UNLOCKED) {
            selectionViewModel.startProtectedUpload()
        } else {
            resetUploadingUi()
        }
    }
    private val vaultUnlockLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && vaultKeyManager.state.value == VaultLockState.UNLOCKED) {
            selectionViewModel.startProtectedUpload()
        } else {
            resetUploadingUi()
        }
    }

    private var uploading = false

    private fun resetUploadingUi() {
        uploading = false
        binding.uploadProgress.visibility = View.GONE
        showStatus("")
        refreshUploadButton()
    }

    private fun showStatus(message: String, failed: Boolean = false) {
        val colour = if (failed) R.color.v2_error else R.color.v2_secondary
        binding.uploadStatus.setTextColor(ContextCompat.getColor(this, colour))
        binding.uploadStatus.text = message
        if (failed) Haptics.error(binding.uploadStatus)
    }

    /** Upload is allowed once a file is picked AND network/charging policies permit uploading. */
    private fun refreshUploadButton() {
        val ok = NetworkPolicy.canUpload(this)
        binding.wifiNotice.visibility = if (ok) View.GONE else View.VISIBLE
        refreshQualityNote()
        val ui = selectionViewModel.selection.value
        val vaultBusy = selectionViewModel.vaultProtectState.value is UploadSelectionViewModel.VaultProtectState.Running
        binding.uploadButton.isEnabled = ui.items.isNotEmpty() && !ui.loading && ok && !uploading && !vaultBusy
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityUploadBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.root)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        binding.pickFileButton.setOnClickListener {
            com.example.telegramstorage.security.AppLock.expectReturn() // returning from the picker must not lock
            VaultAutoLock.expectReturn()
            pickFiles.launch(arrayOf("*/*"))
        }

        // Private and Vault are different destinations: turning one on turns the other off.
        // While Private is on the screen is hidden from the recent-apps view and screenshots.
        binding.privateSwitch.setOnPrivateChangedListener { on ->
            if (on) binding.vaultProtectSwitch.isProtectChecked = false
            applyPrivateScreenFlag(on)
            // The option only exists while Private is on, and only where Android lets the app ask to delete.
            binding.removeAfterCheck.visibility = if (on && RemoveAfterUpload.isSupported()) View.VISIBLE else View.GONE
            if (!on) binding.removeAfterCheck.isChecked = false
            renderDestination()
        }
        binding.vaultProtectSwitch.setOnProtectChangedListener { on ->
            if (on) binding.privateSwitch.isPrivateChecked = false
            renderDestination()
        }
        // The visible "Where should it go?" group drives the two switches above: exactly one place is chosen.
        binding.destNormalRow.setOnClickListener {
            binding.privateSwitch.isPrivateChecked = false
            binding.vaultProtectSwitch.isProtectChecked = false
            renderDestination()
        }
        binding.destPrivateRow.setOnClickListener {
            binding.privateSwitch.isPrivateChecked = true // turns Vault off through its listener
            renderDestination()
        }
        binding.destVaultRow.setOnClickListener {
            binding.vaultProtectSwitch.isProtectChecked = true // turns Private off through its listener
            renderDestination()
        }
        renderDestination()

        binding.qualityNoticeDismiss.setOnClickListener {
            UploadFormat.markQualityNoteSeen(this)
            refreshQualityNote()
        }
        binding.qualityNoticeSettings.setOnClickListener {
            // Going to Settings counts as having read it: it is not shown again.
            UploadFormat.markQualityNoteSeen(this)
            refreshQualityNote()
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.uploadButton.setOnClickListener {
            if (SingleClick.isRepeat(it) || selectionViewModel.selection.value.items.isEmpty()) return@setOnClickListener
            // Android 13+: ask once so the background upload can show its progress notification.
            // The upload runs either way.
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                pendingStart = true
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                startUpload()
            }
        }

        if (savedInstanceState == null && selectionViewModel.selection.value.items.isEmpty()) {
            val shared = sharedUris(intent)
            if (shared.isNotEmpty()) {
                selectionViewModel.setSelection(shared, fromShare = true)
                requireLoginForShare()
            } else if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
                Toast.makeText(this, R.string.error_cannot_open_file, Toast.LENGTH_LONG).show()
            }
        }

        refreshUploadButton()
        if (binding.privateSwitch.isPrivateChecked) applyPrivateScreenFlag(true)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                selectionViewModel.selection.collect { renderSelection(it) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                NetworkPolicy.wifiFlow(this@UploadActivity).collect { refreshUploadButton() }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                selectionViewModel.vaultProtectState.collect { state ->
                    when (state) {
                        UploadSelectionViewModel.VaultProtectState.Idle -> Unit
                        UploadSelectionViewModel.VaultProtectState.Running -> {
                            uploading = true
                            binding.uploadProgress.visibility = View.VISIBLE
                            binding.uploadProgress.isIndeterminate = true
                            showStatus(getString(R.string.uploading))
                            refreshUploadButton()
                        }
                        UploadSelectionViewModel.VaultProtectState.Done -> {
                            selectionViewModel.clearVaultProtectState()
                            Toast.makeText(this@UploadActivity, R.string.upload_vault_protected, Toast.LENGTH_LONG).show()
                            finish()
                        }
                        is UploadSelectionViewModel.VaultProtectState.Failed -> {
                            selectionViewModel.clearVaultProtectState()
                            uploading = false
                            binding.uploadProgress.visibility = View.GONE
                            showStatus(state.message, failed = true)
                            refreshUploadButton()
                        }
                    }
                }
            }
        }

        // Observe the hand-off to the background queue.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uploadState.collect { state ->
                    when (state) {
                        UploadState.Idle -> Unit
                        UploadState.Queued -> {
                            viewModel.uploadStateHandled()
                            Toast.makeText(this@UploadActivity, R.string.upload_queued_background, Toast.LENGTH_LONG).show()
                            finish()
                        }
                        is UploadState.Failure -> {
                            viewModel.uploadStateHandled()
                            binding.uploadProgress.visibility = View.GONE
                            uploading = false
                            refreshUploadButton()
                            val reason = state.error.resolve(this@UploadActivity)
                            showStatus(getString(R.string.upload_failed, reason), failed = true)
                        }
                    }
                }
            }
        }
    }

    /**
     * A file shared before logging in would be queued and then fail. If the user is explicitly
     * logged out, send them to the login screen instead. Transient/initializing/error states are
     * not treated as "logged out".
     */
    private fun requireLoginForShare() {
        lifecycleScope.launch {
            authService.start()
            val state = withTimeoutOrNull(15_000L) { authService.state.first { it !is AuthState.Initializing } }
            val loggedOut = state is AuthState.NeedsApiCredentials ||
                state is AuthState.WaitPhone ||
                state is AuthState.WaitCode ||
                state is AuthState.WaitPassword ||
                (state is AuthState.Failed && state.canReset)
            if (loggedOut) {
                Toast.makeText(this@UploadActivity, R.string.upload_login_first, Toast.LENGTH_LONG).show()
                startActivity(Intent(this@UploadActivity, LoginActivity::class.java))
                finish()
            }
        }
    }

    private var pendingStart = false

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (pendingStart) startUpload()
            pendingStart = false
        }

    private fun startUpload() {
        val ui = selectionViewModel.selection.value
        if (ui.items.isEmpty()) return
        uploading = true
        binding.uploadButton.isEnabled = false
        binding.uploadProgress.visibility = View.VISIBLE
        binding.uploadProgress.isIndeterminate = true
        showStatus(getString(R.string.uploading))
        if (binding.privateSwitch.isPrivateChecked) {
            val picked = ui.items.map { it.first }
            if (binding.removeAfterCheck.isChecked) RemoveAfterUpload.arm(this, picked) else RemoveAfterUpload.disarm(this, picked)
            viewModel.uploadAll(ui.items, shared = ui.fromShare, toPrivate = true)
            return
        }
        if (!binding.vaultProtectSwitch.isProtectChecked) {
            viewModel.uploadAll(ui.items, shared = ui.fromShare)
            return
        }
        when (vaultKeyManager.state.value) {
            VaultLockState.NOT_SET_UP -> vaultSetupLauncher.launch(VaultRoutes.setup(this))
            VaultLockState.LOCKED, VaultLockState.PANICKED -> vaultUnlockLauncher.launch(VaultRoutes.unlock(this))
            VaultLockState.UNLOCKED -> selectionViewModel.startProtectedUpload()
        }
    }

    private var secureSetByPrivate = false

    /** FLAG_SECURE while the Private switch is on; AppLock's own "hide preview" flag is re-applied when it goes off. */
    private fun applyPrivateScreenFlag(on: Boolean) {
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            secureSetByPrivate = true
        } else if (secureSetByPrivate) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            secureSetByPrivate = false
            com.example.telegramstorage.security.AppLock.refreshWindow(this)
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
