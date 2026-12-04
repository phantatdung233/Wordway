package com.wordway.shared

import com.wordway.shared.db.createInMemorySqlDriver
import com.wordway.shared.db.createWordwayDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

class WordwayDatabaseSmokeTest {
    @Test
    fun initializesWordwayDatabaseInMemoryAndPersistsBootstrapMetadata() {
        val driver = createInMemorySqlDriver()
        driver.use {
            val database = createWordwayDatabase(it)
            database.bootstrapMetaQueries.upsertMeta(
                meta_key = "core_bootstrap_version",
                meta_value = "1",
            )

            val persisted = database.bootstrapMetaQueries
                .selectMetaByKey("core_bootstrap_version")
                .executeAsOneOrNull()

            assertEquals("1", persisted)
        }
    }
}
