package com.example.telegramstorage.ui

import android.content.ClipData
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.data.TelegramRepository
import com.example.telegramstorage.share.SafeShareExpiryWorker
import com.example.telegramstorage.share.SafeShareLogic
import com.example.telegramstorage.share.SafeShareManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shares the file itself, never a link into the Telegram channel: asks how long the temporary copy stays
 * available, then hands that copy to the share sheet.
 */
fun AppCompatActivity.shareFile(repository: TelegramRepository, file: TelegramFile) {
    val labels = listOf(R.string.safe_share_for_10m, R.string.safe_share_for_1h, R.string.safe_share_for_24h)
    showPickerSheet(
        title = getString(R.string.share_file_title),
        message = getString(R.string.safe_share_dialog_message, file.fileName),
        items = labels.map { PickerItem(getString(it)) },
    ) { choice -> sendCopy(repository, file, SafeShareLogic.DURATIONS_MINUTES[choice]) }
}

private fun AppCompatActivity.sendCopy(repository: TelegramRepository, file: TelegramFile, minutes: Long) {
    Toast.makeText(this, R.string.safe_share_preparing, Toast.LENGTH_SHORT).show()
    lifecycleScope.launch {
        try {
            val location = repository.fetchForViewing(file)
            val manager = SafeShareManager(applicationContext)
            val (entry, uri) = withContext(Dispatchers.IO) {
                val input = repository.openLocal(location) ?: throw java.io.IOException("Cannot open $location")
                manager.create(input, file.fileName, minutes, stripDetails = true)
            }
            SafeShareExpiryWorker.schedule(applicationContext)
            val extension = entry.name.substringAfterLast('.', "").lowercase()
            val send = Intent(Intent.ACTION_SEND).apply {
                type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "*/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(entry.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.safe_share_chooser, entry.name)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(this@sendCopy, e.displayText().resolve(this@sendCopy), Toast.LENGTH_LONG).show()
        }
    }
}
