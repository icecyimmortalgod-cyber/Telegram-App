package com.example.telegramstorage.api

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Stores the Telegram `api_id` / `api_hash` encrypted with a Keystore-backed AES-GCM key,
 * so they are never written to SharedPreferences in plain text.
 *
 * Older builds kept them in plain text in the `tdlib_auth` preferences; [load] migrates
 * them on first read and removes the plain-text copy. The logic lives in [CredentialVault];
 * this class only connects it to Android.
 */
@Singleton
class CredentialStore @Inject constructor(
    @ApplicationContext private val context: Context,
) : ApiCredentials {
    private val vault = CredentialVault(
        cipher = KeystoreCrypto(ALIAS),
        storage = PrefsBlobStorage({ context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }, PREF_BLOB),
        legacy = PrefsLegacyCredentialSource(
            { context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE) },
            LEGACY_KEY_ID,
            LEGACY_KEY_HASH,
        ),
        log = { message, _ -> Log.w("CredentialStore", message) },
    )

    /** Saved credentials, or null if none are stored or they were permanently lost / corrupt. */
    override fun load(): ApiCredentials.Credentials? = vault.load()

    /** Persist [apiId] / [apiHash]. Throws if they could not be written. */
    override fun save(apiId: Int, apiHash: String) = vault.save(apiId, apiHash)

    override fun clear() = vault.clear()

    private companion object {
        const val PREFS = "tdlib_auth_secure"
        const val PREF_BLOB = "creds"
        const val ALIAS = "tdlib_api_creds_wrapper"
        const val LEGACY_PREFS = "tdlib_auth"
        const val LEGACY_KEY_ID = "api_id"
        const val LEGACY_KEY_HASH = "api_hash"
    }
}
