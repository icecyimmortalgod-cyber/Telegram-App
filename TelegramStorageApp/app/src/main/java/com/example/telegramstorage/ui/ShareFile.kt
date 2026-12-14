package com.example.telegramstorage.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.telegramstorage.R
import com.example.telegramstorage.data.LinkShareManager
import com.example.telegramstorage.data.TelegramFile
import com.example.telegramstorage.share.SafeShareExpiryWorker
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LinkShareEntryPoint {
    fun linkShares(): LinkShareManager
}

fun Context.linkShares(): LinkShareManager =
    EntryPointAccessors.fromApplication(applicationContext, LinkShareEntryPoint::class.java).linkShares()

/** Sends a link to a temporary protected channel, never the file itself. It can be removed at any time. */
fun AppCompatActivity.shareFile(file: TelegramFile) {
    val choices = listOf(
        R.string.safe_share_for_10m to 10L,
        R.string.safe_share_for_1h to 60L,
        R.string.safe_share_for_24h to 24L * 60L,
        R.string.link_share_until_removed to 0L,
    )
    showPickerSheet(
        title = getString(R.string.safe_share_title),
        message = getString(R.string.link_share_message, file.fileName),
        items = choices.map { PickerItem(getString(it.first)) },
    ) { choice -> createAndSend(file, choices[choice].second) }
}

private fun AppCompatActivity.createAndSend(file: TelegramFile, minutes: Long) {
    Toast.makeText(this, R.string.link_share_preparing, Toast.LENGTH_SHORT).show()
    lifecycleScope.launch {
        try {
            val link = linkShares().create(file, minutes)
            SafeShareExpiryWorker.schedule(applicationContext)
            Toast.makeText(this@createAndSend, R.string.link_share_manage_hint, Toast.LENGTH_LONG).show()
            sendLink(link)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(this@createAndSend, e.displayText().resolve(this@createAndSend), Toast.LENGTH_LONG).show()
        }
    }
}

fun AppCompatActivity.sendLink(link: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
    startActivity(Intent.createChooser(send, getString(R.string.safe_share_title)))
}
