package com.example.telegramstorage.ui.settings

import com.example.telegramstorage.ui.PickerItem
import com.example.telegramstorage.ui.categoryItem
import com.example.telegramstorage.ui.showPickerSheet
import com.example.telegramstorage.ui.main.Tab
import com.example.telegramstorage.ui.main.selectTab
import com.example.telegramstorage.ui.main.openTab
import com.example.telegramstorage.ui.main.setupBottomNav
import com.example.telegramstorage.ui.main.showNavUpload
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.net.Uri
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.telegramstorage.R
import com.example.telegramstorage.backup.AutoBackup
import com.example.telegramstorage.backup.FolderBackup
import com.example.telegramstorage.backup.FolderConfig
import com.example.telegramstorage.backup.PrivateFolders
import com.example.telegramstorage.scan.ScanReviewStore
import com.example.telegramstorage.data.DustPolicy
import com.example.telegramstorage.data.PendingUpload
import com.example.telegramstorage.data.FileCategory
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.data.ThumbnailLoader
import com.example.telegramstorage.data.UploadFormat
import com.example.telegramstorage.databinding.ActivitySettingsBinding
import com.example.telegramstorage.net.NetworkPolicy
import com.example.telegramstorage.security.AppLock
import com.example.telegramstorage.security.LockActivity
import com.example.telegramstorage.ui.applySystemBarPadding
import com.example.telegramstorage.ui.auth.AuthInputValidation
import com.example.telegramstorage.ui.auth.AuthViewModel
import com.example.telegramstorage.ui.displayText
import com.example.telegramstorage.ui.main.UploadHand
import com.example.telegramstorage.ui.release.ReleaseHubActivity
import com.example.telegramstorage.upload.UploadQueue
import com.example.telegramstorage.upload.UploadTracker
import com.example.telegramstorage.upload.UploadWorker
import com.example.telegramstorage.vault.VaultRoutes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.example.telegramstorage.ui.showFromTap

@AndroidEntryPoint
class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    @Inject lateinit var repository: TelegramRepository
    @Inject lateinit var thumbnailLoader: ThumbnailLoader
    @Inject lateinit var uploadQueue: UploadQueue

    /** Backup files that failed and sit in the upload queue's failed list (Retry button lives there). */
    private var backupFailedInQueue = 0
    private val viewModel: AuthViewModel by viewModels()
    private val settingsViewModel: SettingsViewModel by viewModels()

    private var autoBackupSwitchBusy = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (AutoBackup.hasPermission(this) && AutoBackup.enable(this)) {
                syncAutoBackupSwitch()
                updatePartialAccessNotice()
                Toast.makeText(
                    this,
                    if (AutoBackup.hasPartialAccessOnly(this)) R.string.auto_backup_partial_on else R.string.auto_backup_on,
                    Toast.LENGTH_LONG,
                ).show()
            } else {
                syncAutoBackupSwitch()
                Toast.makeText(this, R.string.auto_backup_permission_needed, Toast.LENGTH_LONG).show()
            }
        }

    /** The five background gradients as tappable swatches; the chosen one has a white ring. */
    private fun setupPalettes() {
        val look = com.example.telegramstorage.ui.LiquidBackground.Theme
        val d = resources.displayMetrics.density
        val chosen = look.selected(this)
        binding.paletteRow.removeAllViews()
        look.names.forEachIndexed { index, name ->
            val colors = look.colors(index)
            val swatch = android.view.View(this).apply {
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(colors[2], colors[3], colors[0]),
                ).apply {
                    cornerRadius = 18 * d
                    if (index == chosen) setStroke((3 * d).toInt(), android.graphics.Color.WHITE)
                }
            }
            val label = android.widget.TextView(this).apply {
                text = name
                textSize = 12f
                gravity = android.view.Gravity.CENTER
                setTextColor(getColor(R.color.peach_pale))
                setPadding(0, (8 * d).toInt(), 0, 0)
            }
            val column = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                addView(swatch, android.widget.LinearLayout.LayoutParams(-1, (72 * d).toInt()))
                addView(label)
                contentDescription = name
                isSelected = index == chosen
                isClickable = true
                isFocusable = true
                setOnClickListener { if (index != chosen) look.select(this@SettingsActivity, index) }
            }
            binding.paletteRow.addView(column, android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (index > 0) marginStart = (8 * d).toInt()
            })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (savedInstanceState != null) {
            pendingEnable = savedInstanceState.getBoolean(STATE_PENDING_ENABLE, false)
        }
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupPalettes()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding.root.applySystemBarPadding()

        setSupportActionBar(binding.toolbar)
        binding.bottomBar.root.source = binding.blurSource
        setupBottomNav(binding.bottomBar, Tab.SETTINGS)
        showNavUpload(binding.bottomBar)

        binding.credentialsRow.setOnClickListener {
            binding.credentialsCard.visibility =
                if (binding.credentialsCard.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        binding.saveCredentialsButton.setOnClickListener {
            val apiIdRaw = binding.apiIdInput.text?.toString().orEmpty().trim()
            val apiHash = binding.apiHashInput.text?.toString().orEmpty().trim()
            val parsedApiId = AuthInputValidation.apiId(apiIdRaw)
            if (parsedApiId == null || !AuthInputValidation.apiHash(apiHash)) {
                Toast.makeText(this, R.string.auth_need_credentials, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            viewModel.saveCredentials(parsedApiId, apiHash)
            binding.apiIdInput.text?.clear()
            binding.apiHashInput.text?.clear()
            Toast.makeText(this, R.string.settings_credentials_saved, Toast.LENGTH_SHORT).show()
        }

        updatePartialAccessNotice()
        syncAutoBackupSwitch()
        setUpBackupStatus()
        binding.autoBackupSwitch.setOnCheckedChangeListener { _, checked ->
            if (autoBackupSwitchBusy) return@setOnCheckedChangeListener
            if (checked) {
                if (AutoBackup.hasPermission(this)) {
                    if (!AutoBackup.isEnabled(this)) {
                        if (AutoBackup.enable(this)) {
                            Toast.makeText(this, R.string.auto_backup_on, Toast.LENGTH_SHORT).show()
                        } else {
                            syncAutoBackupSwitch()
                            Toast.makeText(this, R.string.auto_backup_permission_needed, Toast.LENGTH_LONG).show()
                        }
                    }
                } else {
                    AppLock.expectReturn() // coming back from the permission screen is not "leaving the app"
                    permissionLauncher.launch(AutoBackup.requiredPermissions())
                }
            } else {
                AutoBackup.disable(this)
                Toast.makeText(this, R.string.auto_backup_off, Toast.LENGTH_SHORT).show()
            }
        }

        binding.folderBackupButton.setOnClickListener { showFolderBackup() }
        binding.privateFoldersButton.setOnClickListener { showPrivateFolders() }

        binding.backupExistingButton.setOnClickListener {
            if (!AutoBackup.hasFullAccess(this)) {
                Toast.makeText(this, R.string.auto_backup_existing_needs_access, Toast.LENGTH_LONG).show()
                AppLock.expectReturn()
                permissionLauncher.launch(AutoBackup.requiredPermissions())
            } else {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.auto_backup_existing)
                    .setMessage(R.string.auto_backup_existing_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.auto_backup_existing_start) { _, _ ->
                        if (AutoBackup.startBackfill(this)) {
                            syncAutoBackupSwitch()
                            updatePartialAccessNotice()
                            val msg = if (NetworkPolicy.canUpload(this)) R.string.auto_backup_existing_started
                            else R.string.auto_backup_existing_waiting
                            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                    .show()
            }
        }

        // Wi-Fi only (default ON).
        binding.wifiOnlySwitch.isChecked = NetworkPolicy.isWifiOnly(this)
        binding.wifiOnlySwitch.setOnCheckedChangeListener { _, checked ->
            NetworkPolicy.setWifiOnly(this, checked)
            AutoBackup.onNetworkPolicyChanged(this)
            FolderBackup.schedule(this)
            UploadWorker.schedule(this, replace = true) // queued uploads pick up the new Wi-Fi rule
        }

        // Photos/videos as real media (default ON) or as original files.
        binding.mediaFormatSwitch.isChecked = UploadFormat.asMedia(this)
        binding.mediaFormatSwitch.setOnCheckedChangeListener { _, checked ->
            UploadFormat.setAsMedia(this, checked)
        }

        binding.openVaultButton.setOnClickListener {
            startActivity(VaultRoutes.browser(this))
        }
        binding.securityToolsButton.setOnClickListener {
            startActivity(Intent(this, ReleaseHubActivity::class.java))
        }

        setUpAppLock()
        setUpHand()
        setUpDust()

        binding.clearPreviewButton.setOnClickListener {
            binding.clearPreviewButton.isEnabled = false
            lifecycleScope.launch {
                try {
                    repository.clearPreviewCache()
                    thumbnailLoader.clearMemory()
                    Toast.makeText(this@SettingsActivity, R.string.settings_previews_cleared, Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Toast.makeText(this@SettingsActivity, e.displayText().resolve(this@SettingsActivity), Toast.LENGTH_LONG).show()
                } finally {
                    binding.clearPreviewButton.isEnabled = true
                }
            }
        }

        binding.setupChannelsButton.setOnClickListener {
            settingsViewModel.setupChannels()
        }

        binding.chooseChannelButton.setOnClickListener { chooseCategoryForChannel() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    settingsViewModel.busy.collect { busy ->
                        binding.setupChannelsButton.isEnabled = !busy
                        binding.chooseChannelButton.isEnabled = !busy
                    }
                }
                launch {
                    settingsViewModel.messages.collect {
                        Toast.makeText(this@SettingsActivity, it.resolve(this@SettingsActivity), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        binding.logoutButton.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.logout_confirm_title)
                .setMessage(R.string.logout_confirm_message)
                .setPositiveButton(R.string.auth_logout) { _, _ ->
                    viewModel.logOut()
                    // Drops every kept tab, so none can show the old account.
                    startActivity(
                        com.example.telegramstorage.ui.main.MainActivity.intent(this)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK),
                    )
                }
                .setNegativeButton(R.string.cancel, null)
                .showFromTap()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PENDING_ENABLE, pendingEnable)
    }

    private fun syncAutoBackupSwitch() {
        autoBackupSwitchBusy = true
        binding.autoBackupSwitch.isChecked = AutoBackup.isEnabled(this) && AutoBackup.hasPermission(this)
        autoBackupSwitchBusy = false
    }

    // ---- Dust ----

    private fun dustLabel(months: Int): String = when (months) {
        6 -> getString(R.string.dust_6)
        12 -> getString(R.string.dust_12)
        24 -> getString(R.string.dust_24)
        else -> "$months months"
    }

    private fun setUpDust() {
        fun render() {
            binding.dustButton.text = getString(
                R.string.settings_dust_button,
                dustLabel(DustPolicy.months(this)),
            )
        }
        render()
        binding.dustButton.setOnClickListener {
            val choices = DustPolicy.CHOICES_MONTHS
            val current = choices.indexOf(DustPolicy.months(this)).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_dust_title)
                .setSingleChoiceItems(choices.map { dustLabel(it) }.toTypedArray(), current) { dialog, which ->
                    DustPolicy.setMonths(this, choices[which])
                    render()
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .showFromTap()
        }
    }

    // ---- Upload button position ----

    private fun handLabel(h: UploadHand) = getString(
        when (h) {
            UploadHand.LEFT -> R.string.hand_left
            UploadHand.CENTER -> R.string.hand_center
            UploadHand.RIGHT -> R.string.hand_right
        },
    )

    private fun setUpHand() {
        val hands = UploadHand.values()
        fun render() {
            binding.handButton.text = getString(
                R.string.settings_hand_button,
                handLabel(UploadHand.get(this)),
            )
        }
        render()
        binding.handButton.setOnClickListener {
            val current = hands.indexOf(UploadHand.get(this))
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_hand_title)
                .setSingleChoiceItems(hands.map { handLabel(it) }.toTypedArray(), current) { dialog, which ->
                    UploadHand.set(this, hands[which])
                    render()
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .showFromTap()
        }
    }

    // ---- Security: app lock ----

    private var lockSwitchBusy = false
    private var pendingEnable = false

    /** Result of the unlock prompt opened before turning the lock on or off. */
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@registerForActivityResult
        if (FolderBackup.folders(this).any { it == tree }) {
            Toast.makeText(this, R.string.folder_backup_already, Toast.LENGTH_LONG).show()
        } else {
            chooseFolderOptions(tree, isNew = true)
        }
    }

    /** Asks what a folder should include. For a new folder it also asks whether files already in it are backed up. */
    private fun chooseFolderOptions(tree: Uri, isNew: Boolean) {
        val current = if (isNew) FolderConfig() else FolderBackup.config(this, tree)
        val labels = mutableListOf(
            getString(R.string.folder_backup_photos),
            getString(R.string.folder_backup_videos),
            getString(R.string.folder_backup_other),
        )
        val checked = mutableListOf(current.photos, current.videos, current.other)
        if (isNew) {
            labels += getString(R.string.folder_backup_existing)
            checked += true
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(FolderBackup.label(tree))
            .setMultiChoiceItems(labels.toTypedArray(), checked.toBooleanArray()) { _, which, on -> checked[which] = on }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (isNew) R.string.folder_backup_add else R.string.folder_backup_save) { _, _ ->
                val config = FolderConfig(photos = checked[0], videos = checked[1], other = checked[2])
                if (!config.photos && !config.videos && !config.other) {
                    Toast.makeText(this, R.string.folder_backup_nothing_selected, Toast.LENGTH_LONG).show()
                } else if (isNew) {
                    val msg = if (FolderBackup.add(this, tree, config, includeExisting = checked[3])) R.string.folder_backup_added
                    else R.string.folder_backup_failed
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                } else {
                    FolderBackup.setConfig(this, tree, config)
                    Toast.makeText(this, R.string.folder_backup_saved, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private val privateFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@registerForActivityResult
        val msg = if (PrivateFolders.add(this, tree)) R.string.private_folders_added else R.string.private_folders_not_added
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    /** Private folders: add, remove, and decide for the videos waiting from them (a count only is shown). */
    private fun showPrivateFolders() {
        val folders = PrivateFolders.folders(this)
        val waiting = ScanReviewStore.count(this)
        val left = PrivateFolders.leftOnPhone(this)
        val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.private_folders_title)
        if (folders.isEmpty()) {
            dialog.setMessage(R.string.private_folders_empty)
        } else {
            val lines = folders.map { PrivateFolders.label(it) } + getString(R.string.private_folders_waiting, waiting) +
                listOfNotNull(if (left > 0) getString(R.string.private_folders_left_on_phone, left) else null)
            dialog.setItems(lines.toTypedArray()) { _, which ->
                if (which == folders.size && waiting > 0) {
                    chooseWaitingRoute()
                } else if (which < folders.size) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.folder_backup_remove_title)
                        .setPositiveButton(R.string.folder_backup_remove) { _, _ ->
                            PrivateFolders.remove(this, folders[which])
                            Toast.makeText(this, R.string.private_folders_removed, Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }
        dialog.setPositiveButton(R.string.folder_backup_add) { _, _ ->
            AppLock.expectReturn()
            privateFolderPicker.launch(null)
        }
        dialog.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun chooseWaitingRoute() {
        val choices = arrayOf(
            getString(R.string.private_choice_private),
            getString(R.string.private_choice_normal),
            getString(R.string.private_choice_skip),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.private_folders_choose_title)
            .setItems(choices) { _, which ->
                val choice = PrivateFolders.Choice.values()[which]
                lifecycleScope.launch {
                    PrivateFolders.resolveAll(this@SettingsActivity, uploadQueue, choice)
                    Toast.makeText(this@SettingsActivity, R.string.private_folders_routed, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Lists the backed-up folders, with buttons to add one (system folder picker) or remove one. */
    private fun showFolderBackup() {
        val folders = FolderBackup.folders(this)
        val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.folder_backup_title)
        if (folders.isEmpty()) {
            dialog.setMessage(R.string.folder_backup_empty)
        } else {
            // Tapping a folder changes what it includes.
            dialog.setItems(folders.map { FolderBackup.label(it) }.toTypedArray()) { _, which -> chooseFolderOptions(folders[which], isNew = false) }
        }
        dialog.setPositiveButton(R.string.folder_backup_add) { _, _ ->
            AppLock.expectReturn() // coming back from the folder picker is not "leaving the app"
            folderPicker.launch(null)
        }
        if (folders.isNotEmpty()) {
            dialog.setNeutralButton(R.string.folder_backup_remove) { _, _ ->
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.folder_backup_remove_title)
                    .setItems(folders.map { FolderBackup.label(it) }.toTypedArray()) { _, which ->
                        FolderBackup.remove(this, folders[which])
                        Toast.makeText(this, R.string.folder_backup_removed, Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        dialog.setNegativeButton(android.R.string.cancel, null).show()
    }

    private val lockResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            if (pendingEnable) AppLock.enable() else AppLock.disable()
        }
        renderAppLock()
    }

    private fun setUpAppLock() {
        renderAppLock()
        binding.appLockSwitch.setOnCheckedChangeListener { _, checked ->
            if (lockSwitchBusy || checked == AppLock.isEnabled()) return@setOnCheckedChangeListener
            if (checked && !AppLock.canUseDeviceLock(this)) {
                renderAppLock() // put the switch back to off
                showNoScreenLockDialog()
                return@setOnCheckedChangeListener
            }
            // Both ways need one successful unlock first: it proves the unlock works before the app
            // can lock you out, and stops someone with the phone open from just turning the lock off.
            pendingEnable = checked
            lockResult.launch(LockActivity.intent(this, LockActivity.MODE_CONFIRM))
        }
        binding.lockTimeoutButton.setOnClickListener {
            val timeouts = AppLock.TIMEOUTS_SECONDS
            val labels = timeouts.map { timeoutLabel(it) }.toTypedArray()
            val current = timeouts.indexOf(AppLock.timeoutSeconds()).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_lock_timeout_title)
                .setSingleChoiceItems(labels, current) { dialog, which ->
                    AppLock.setTimeoutSeconds(timeouts[which])
                    renderAppLock()
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .showFromTap()
        }
        binding.hideRecentsSwitch.setOnCheckedChangeListener { _, checked ->
            if (lockSwitchBusy) return@setOnCheckedChangeListener
            AppLock.setHidePreview(checked)
            AppLock.refreshWindow(this)
        }
    }

    private fun timeoutLabel(seconds: Int): String = when (seconds) {
        0 -> getString(R.string.lock_timeout_immediately)
        30 -> getString(R.string.lock_timeout_30s)
        60 -> getString(R.string.lock_timeout_1min)
        300 -> getString(R.string.lock_timeout_5min)
        else -> if (seconds % 60 == 0 && seconds > 0) {
            getString(R.string.progress_minutes, seconds / 60)
        } else {
            getString(R.string.progress_seconds, seconds.coerceAtLeast(0))
        }
    }

    /** The app lock uses the phone's screen lock, so without one it cannot be turned on. */
    private fun showNoScreenLockDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_lock_title)
            .setMessage(R.string.settings_lock_no_screen_lock)
            .setPositiveButton(R.string.settings_lock_open_phone_settings) { _, _ ->
                try {
                    startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS))
                } catch (_: android.content.ActivityNotFoundException) {
                    Toast.makeText(this, R.string.error_unknown, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFromTap()
    }

    /** Make the controls show the real state (also after the unlock prompt closed). */
    private fun renderAppLock() {
        lockSwitchBusy = true
        val on = AppLock.isEnabled()
        binding.appLockSwitch.isChecked = on
        binding.lockTimeoutButton.visibility = if (on) View.VISIBLE else View.GONE
        binding.lockTimeoutButton.text =
            getString(R.string.settings_lock_timeout, timeoutLabel(AppLock.timeoutSeconds()))
        binding.hideRecentsSwitch.isChecked = AppLock.isHidePreview()
        lockSwitchBusy = false
    }

    // ---- Use an existing Telegram channel for a category ----

    private fun chooseCategoryForChannel() {
        val categories = FileCategory.values().toList()
        showPickerSheet(getString(R.string.choose_channel_category_title), items = categories.map { categoryItem(it, null) }) {
            pickChannelFor(categories[it])
        }
    }

    private fun pickChannelFor(category: FileCategory) {
        lifecycleScope.launch {
            val channels = settingsViewModel.loadChannels() ?: return@launch
            if (channels.isEmpty()) {
                Toast.makeText(this@SettingsActivity, R.string.choose_channel_none, Toast.LENGTH_LONG).show()
                return@launch
            }
            showPickerSheet(
                getString(R.string.choose_channel_title),
                items = channels.map { PickerItem(it.title, icon = R.drawable.ic_line_folder) },
            ) { confirmUseChannel(category, channels[it]) }
        }
    }

    private fun confirmUseChannel(category: FileCategory, choice: TelegramRepository.ChannelChoice) {
        val categoryLabel = category.label(resources)
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.choose_channel_confirm_title, categoryLabel))
            .setMessage(getString(R.string.choose_channel_confirm_message, categoryLabel, choice.title))
            .setPositiveButton(R.string.choose_channel_switch) { _, _ ->
                settingsViewModel.useExistingChannel(category, choice)
            }
            .setNegativeButton(R.string.cancel, null)
            .showFromTap()
    }

    private val notifyPermissionLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }

    private val backupPrefsListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> updateBackupStatus() }

    private fun setUpBackupStatus() {
        binding.backupNotifySwitch.isChecked = AutoBackup.notifyEnabled(this)
        binding.backupNotifySwitch.setOnCheckedChangeListener { _, checked ->
            AutoBackup.setNotifyEnabled(this, checked)
            if (checked && android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                AppLock.expectReturn()
                notifyPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        // Wi-Fi coming and going changes why backup is waiting, so refresh the card on every change.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { NetworkPolicy.wifiFlow(this@SettingsActivity).collect { updateBackupStatus() } }
                // Which file is uploading right now, and how far along it is.
                launch {
                    UploadTracker.items.collect {
                        updateBackupStatus()
                        delay(400) // the flow keeps only the latest value meanwhile, so this is a refresh limit
                    }
                }
                launch {
                    uploadQueue.failedItems.collect { failed ->
                        backupFailedInQueue = failed.count { it.source == PendingUpload.SOURCE_BACKUP }
                        updateBackupStatus()
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AutoBackup.registerListener(this, backupPrefsListener)
        updateBackupStatus()
    }

    override fun onStop() {
        AutoBackup.unregisterListener(this, backupPrefsListener)
        super.onStop()
    }

    /** Progress, last backup, failures, and (when it is not moving) the plain reason why. */
    private fun updateBackupStatus() {
        val p = AutoBackup.progress(this)
        binding.backupStatusBlock.visibility = if (p.enabled) View.VISIBLE else View.GONE
        if (!p.enabled) return
        binding.backupStatusTitle.setText(if (p.backfillActive) R.string.backup_status_existing else R.string.backup_status_on)
        val showBar = p.backfillActive && p.total > 0
        binding.backupProgress.visibility = if (showBar) View.VISIBLE else View.GONE
        if (showBar) {
            binding.backupProgress.max = p.total
            binding.backupProgress.progress = p.done
        }
        val lines = ArrayList<String>()
        if (p.backfillActive) lines += getString(R.string.backup_status_progress, p.done, p.total)
        val live = UploadTracker.items.value.filter { it.fromBackup && it.step != UploadTracker.Step.SAVED }
        if (live.isNotEmpty()) {
            val lead = live.firstOrNull { it.step == UploadTracker.Step.SENDING } ?: live.first()
            lines += if (lead.step == UploadTracker.Step.SENDING && lead.percent >= 0) {
                getString(R.string.backup_status_now, lead.name, lead.percent)
            } else {
                getString(R.string.backup_status_now_preparing, lead.name)
            }
            if (live.size > 1) lines += getString(R.string.backup_status_more, live.size - 1)
            val speed = live.sumOf { it.speedBps }
            if (speed > 0L) lines += getString(R.string.backup_status_speed, android.text.format.Formatter.formatFileSize(this, speed))
        }
        if (p.lastFileAt > 0L) {
            val ago = android.text.format.DateUtils.getRelativeTimeSpanString(
                p.lastFileAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
            )
            lines += getString(R.string.backup_status_last, ago)
        } else {
            lines += getString(R.string.backup_status_none_yet)
        }
        val failedCount = maxOf(p.failed, backupFailedInQueue)
        if (failedCount > 0) lines += getString(R.string.backup_status_failed, failedCount)
        binding.backupStatusDetail.text = lines.joinToString("\n")
        val reason = when (p.reason) {
            com.example.telegramstorage.backup.WaitReason.NONE -> null
            com.example.telegramstorage.backup.WaitReason.NEEDS_WIFI -> R.string.backup_wait_wifi
            com.example.telegramstorage.backup.WaitReason.METERED_WIFI -> R.string.backup_wait_metered
            com.example.telegramstorage.backup.WaitReason.NEEDS_CHARGING -> R.string.backup_wait_charging
            com.example.telegramstorage.backup.WaitReason.SIGN_IN -> R.string.backup_wait_sign_in
            com.example.telegramstorage.backup.WaitReason.RATE_LIMITED -> R.string.backup_wait_rate_limited
            com.example.telegramstorage.backup.WaitReason.NETWORK -> R.string.backup_wait_network
            com.example.telegramstorage.backup.WaitReason.PERMISSION -> R.string.backup_wait_permission
            com.example.telegramstorage.backup.WaitReason.PARTIAL -> R.string.backup_wait_partial
        }
        binding.backupStatusReason.visibility = if (reason == null) View.GONE else View.VISIBLE
        if (reason != null) binding.backupStatusReason.setText(reason)
    }

    override fun onResume() {
        super.onResume()
        selectTab(binding.bottomBar, Tab.SETTINGS)
        val guestMode = getSharedPreferences("guest_mode", MODE_PRIVATE).getBoolean("enabled", false)
        binding.vaultToolsCard.visibility = if (guestMode) View.GONE else View.VISIBLE
        syncAutoBackupSwitch()
        renderAppLock()
        updatePartialAccessNotice() // the user may have changed photo access in system settings
    }

    /** Android 14 "Select photos": backup only sees what was picked, so say so instead of failing quietly. */
    private fun updatePartialAccessNotice() {
        binding.partialAccessNotice.visibility =
            if (AutoBackup.isEnabled(this) && AutoBackup.hasPartialAccessOnly(this)) View.VISIBLE
            else View.GONE
    }

    override fun onSupportNavigateUp(): Boolean {
        openTab(Tab.HOME)
        return true
    }

    companion object {
        private const val STATE_PENDING_ENABLE = "pending_enable"
    }
}
