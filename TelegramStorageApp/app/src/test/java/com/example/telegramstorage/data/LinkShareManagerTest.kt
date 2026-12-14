package com.example.telegramstorage.data

import android.content.SharedPreferences
import com.example.telegramstorage.api.FakeTdTransport
import com.example.telegramstorage.api.TdError
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkShareManagerTest {

    private val td = FakeTdTransport()
    private val manager = LinkShareManager(td, MemoryPrefs())

    private fun channel(description: String, owner: Boolean = true, title: String = "Shared file") {
        td.on(TdApi.LoadChats::class.java) { _ -> throw TdError(404, "Not Found") }
        td.on(TdApi.GetChats::class.java) { _ -> TdApi.Chats().also { it.chatIds = longArrayOf(-100L) } }
        td.on(TdApi.GetChat::class.java) { _ ->
            TdApi.Chat().also { chat ->
                chat.id = -100L
                chat.title = title
                chat.type = TdApi.ChatTypeSupergroup().also { it.supergroupId = 7L; it.isChannel = true }
            }
        }
        td.on(TdApi.GetSupergroup::class.java) { _ ->
            TdApi.Supergroup().also {
                it.status = if (owner) TdApi.ChatMemberStatusCreator() else TdApi.ChatMemberStatusMember()
            }
        }
        td.on(TdApi.GetSupergroupFullInfo::class.java) { _ ->
            TdApi.SupergroupFullInfo().also { it.description = description }
        }
        td.on(TdApi.GetMe::class.java) { _ -> TdApi.User().also { it.id = 1L } }
        td.on(TdApi.GetChatInviteLinks::class.java) { _ ->
            TdApi.ChatInviteLinks().also { links ->
                links.inviteLinks = arrayOf(TdApi.ChatInviteLink().also { it.inviteLink = "https://t.me/+abc"; it.memberLimit = 1 })
            }
        }
    }

    @Test
    fun aShareIsRecoveredWithItsExpiryAndLink() = runBlocking {
        channel("Temporary share tgs1:5000")
        manager.recover()
        val share = manager.all().single()
        assertEquals(-100L, share.chatId)
        assertEquals(5000L, share.expiresAt)
        assertEquals("https://t.me/+abc", share.link)
    }

    @Test
    fun otherPeoplesSharesAndOrdinaryChannelsAreLeftAlone() = runBlocking {
        channel("Temporary share tgs1:0", owner = false)
        manager.recover()
        channel("My notes")
        manager.recover()
        channel("Temporary share tgs1:0", title = "Holiday photos")
        manager.recover()
        assertTrue(manager.all().isEmpty())
    }

    @Test
    fun logoutDeletesEveryShare() = runBlocking {
        channel("Temporary share tgs1:0")
        manager.deleteAll()
        assertEquals(listOf(-100L), td.requestsOfType<TdApi.DeleteChat>().map { it.chatId })
        assertTrue(manager.all().isEmpty())
    }

    @Test
    fun aFailedDeletionKeepsTheRecord() = runBlocking {
        channel("Temporary share tgs1:0")
        td.fail(TdApi.DeleteChat::class.java, TdError(500, "offline"))
        manager.deleteAll()
        assertEquals(1, manager.all().size)
    }

    @Test
    fun clearingTheLocalListDeletesNothingInTelegram() = runBlocking {
        channel("Temporary share tgs1:0")
        manager.recover()
        manager.clearLocal()
        assertTrue(manager.all().isEmpty())
        assertTrue(td.requestsOfType<TdApi.DeleteChat>().isEmpty())
    }

    /** Just enough of SharedPreferences for [LinkShareManager]. */
    private class MemoryPrefs : SharedPreferences {
        private val map = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = map[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String, defValue: Int) = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long) = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float) = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = map[key] as? Boolean ?: defValue
        override fun contains(key: String) = key in map
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private fun put(key: String, value: Any?) = apply { map[key] = value }
            override fun putString(key: String, value: String?) = put(key, value)
            override fun putStringSet(key: String, values: MutableSet<String>?) = put(key, values)
            override fun putInt(key: String, value: Int) = put(key, value)
            override fun putLong(key: String, value: Long) = put(key, value)
            override fun putFloat(key: String, value: Float) = put(key, value)
            override fun putBoolean(key: String, value: Boolean) = put(key, value)
            override fun remove(key: String) = apply { map.remove(key) }
            override fun clear() = apply { map.clear() }
            override fun commit() = true
            override fun apply() = Unit
        }
    }
}
