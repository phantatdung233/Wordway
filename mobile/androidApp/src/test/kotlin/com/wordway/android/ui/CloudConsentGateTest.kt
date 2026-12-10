package com.wordway.android.ui

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CloudConsentGateTest {
    private fun withCore(block: (WordwayCore) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WordwayDatabase.Schema.create(driver)
        val core = WordwayCore(driver = driver)
        try {
            block(core)
        } finally {
            core.close()
            driver.close()
        }
    }

    @Test
    fun `requestCloudProcessing grants consent and switches to Cloud mode directly without dialog`() =
        withCore { core ->
            assertFalse(core.learner.state.value.isCloudConsentActive)
            assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)

            val errors = mutableListOf<String>()
            val outcome = CloudConsentGate.requestCloudProcessing(core = core, onError = { errors.add(it) })

            assertEquals(CloudFallbackRequestOutcome.SWITCHED_TO_CLOUD, outcome)
            assertTrue(core.learner.state.value.isCloudConsentActive)
            assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)
            assertTrue(errors.isEmpty())

            // Returning to OFFLINE and re-enabling Cloud switches directly again without prompts
            core.learner.setProcessingMode(ProcessingMode.OFFLINE)
            assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)

            val repeatOutcome = CloudConsentGate.requestCloudProcessing(core = core, onError = { errors.add(it) })
            assertEquals(CloudFallbackRequestOutcome.SWITCHED_TO_CLOUD, repeatOutcome)
            assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)
        }

    @Test
    fun `requestCloudProcessing re-enables Cloud after withdrawing consent`() =
        withCore { core ->
            assertEquals(
                CloudFallbackRequestOutcome.SWITCHED_TO_CLOUD,
                CloudConsentGate.requestCloudProcessing(core = core),
            )
            assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)

            runBlocking {
                core.learner.withdrawCloudConsent()
            }
            assertFalse(core.learner.state.value.isCloudConsentActive)
            assertEquals(ProcessingMode.OFFLINE, core.learner.state.value.processingMode)

            val outcomeAfterWithdraw = CloudConsentGate.requestCloudProcessing(core = core)
            assertEquals(CloudFallbackRequestOutcome.SWITCHED_TO_CLOUD, outcomeAfterWithdraw)
            assertTrue(core.learner.state.value.isCloudConsentActive)
            assertEquals(ProcessingMode.CLOUD, core.learner.state.value.processingMode)
        }
}
