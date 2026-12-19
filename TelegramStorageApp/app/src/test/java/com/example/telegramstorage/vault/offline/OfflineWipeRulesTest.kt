package com.example.telegramstorage.vault.offline

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineWipeRulesTest {
    @Test fun aMissingFileOnPhoneStorageCountsAsGone() {
        assertTrue(OfflineWipeRules.missingMeansGone("com.android.externalstorage.documents"))
        assertTrue(OfflineWipeRules.missingMeansGone("com.android.providers.downloads.documents"))
    }

    @Test fun aCloudProviderSayingNotFoundIsNotTrusted() {
        assertFalse(OfflineWipeRules.missingMeansGone("com.google.android.apps.docs.storage"))
        assertFalse(OfflineWipeRules.missingMeansGone("com.microsoft.skydrive.content.StorageAccessProvider"))
    }

    @Test fun anUnknownAddressIsNotTrusted() {
        assertFalse(OfflineWipeRules.missingMeansGone(null))
        assertFalse(OfflineWipeRules.missingMeansGone(""))
    }
}
