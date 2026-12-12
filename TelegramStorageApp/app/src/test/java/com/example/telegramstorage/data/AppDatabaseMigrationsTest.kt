package com.example.telegramstorage.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Cheap guard that runs with every `testDebugUnitTest`: bumping `AppDatabase.VERSION` without
 * adding the matching migration would otherwise only show up as a silent wipe of the local table
 * (AppModule falls back to a destructive migration on purpose). The migrations themselves are
 * exercised against a real database in the instrumented `AppDatabaseMigrationTest`.
 */
class AppDatabaseMigrationsTest {

    @Test
    fun everyOldVersionHasAMigrationToTheNextOne() {
        val byStart = AppDatabase.ALL_MIGRATIONS.groupBy { it.startVersion }
        for (version in 1 until AppDatabase.VERSION) {
            val migrations = byStart[version]
            assertNotNull("no migration from version $version", migrations)
            assertEquals("more than one migration from version $version", 1, migrations!!.size)
            assertEquals("migration from $version must go to ${version + 1}", version + 1, migrations.single().endVersion)
        }
    }

    @Test
    fun noMigrationStartsAtOrAfterTheCurrentVersion() {
        val stray = AppDatabase.ALL_MIGRATIONS.filter { it.startVersion >= AppDatabase.VERSION || it.endVersion > AppDatabase.VERSION }
        assertEquals("migrations past AppDatabase.VERSION: $stray", emptyList<Any>(), stray)
    }

    @Test
    fun theListHoldsExactlyOneMigrationPerStep() {
        assertEquals(AppDatabase.VERSION - 1, AppDatabase.ALL_MIGRATIONS.size)
    }
}
