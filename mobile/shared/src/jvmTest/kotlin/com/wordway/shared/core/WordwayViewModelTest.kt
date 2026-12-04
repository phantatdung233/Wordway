package com.wordway.shared.core

import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WordwayViewModelTest {
    @Test
    fun emitsStateFlowUpdatesAcrossCloudConsentGatingTrackSwitchingAndWithdrawal() = runTest {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock(utcMs = 1_765_200_000_000L, tzOffsetMinutes = 420)
            val core = WordwayCore(driver = it, clock = clock)
            val viewModel = WordwayViewModel(core)
            val emissions = mutableListOf<WordwayUiState>()

            val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.uiState.collect { snapshot -> emissions.add(snapshot) }
            }

            try {
                // 1. Initial offline state.
                assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)
                assertFalse(emissions.last().isCloudConsentActive)
                assertNull(emissions.last().lastError)

                // 2. Selecting CLOUD without consent surfaces CloudConsentRequired while staying OFFLINE.
                viewModel.selectProcessingMode(ProcessingMode.CLOUD)
                assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)
                assertEquals(CoreError.CloudConsentRequired, emissions.last().lastError)

                // 3. Granting CLOUD_PROCESSING clears the error and flips consent state.
                clock.advanceMinutes(1)
                viewModel.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                assertTrue(emissions.last().isCloudConsentActive)
                assertNull(emissions.last().lastError)

                // 4. Selecting CLOUD now succeeds and emits ProcessingMode.CLOUD.
                clock.advanceMinutes(1)
                viewModel.selectProcessingMode(ProcessingMode.CLOUD)
                assertEquals(ProcessingMode.CLOUD, emissions.last().processingMode)
                assertNull(emissions.last().lastError)

                // 5. Creating & switching tracks emits isolated activeTrack snapshots.
                viewModel.createTrack(TargetLanguage.EN, Level.B1)
                val enId = emissions.last().activeTrack!!.id
                assertEquals(TargetLanguage.EN, emissions.last().activeTrack?.targetLanguage)
                assertEquals(Level.B1, emissions.last().activeTrack?.level)

                clock.advanceMinutes(1)
                viewModel.createTrack(TargetLanguage.JA, Level.A1)
                assertEquals(TargetLanguage.JA, emissions.last().activeTrack?.targetLanguage)
                assertEquals(Level.A1, emissions.last().activeTrack?.level)

                viewModel.switchActiveTrack(enId)
                assertEquals(TargetLanguage.EN, emissions.last().activeTrack?.targetLanguage)
                assertEquals(Level.B1, emissions.last().activeTrack?.level)

                // 6. Withdrawing CLOUD_PROCESSING immediately emits OFFLINE + inactive Cloud consent.
                val countBeforeWithdrawal = emissions.size
                clock.advanceMinutes(1)
                viewModel.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.WITHDRAWN)
                assertTrue(emissions.size > countBeforeWithdrawal)
                assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)
                assertFalse(emissions.last().isCloudConsentActive)

                // 7. Duplicate track error surfaces lastError and dismissError clears it.
                viewModel.createTrack(TargetLanguage.EN, Level.C1)
                assertEquals(CoreError.TrackAlreadyExists(TargetLanguage.EN), emissions.last().lastError)
                viewModel.dismissError()
                assertNull(emissions.last().lastError)

                // 8. Settings & DeviceTier updates flow through uiState.
                viewModel.recordDeviceTier(DeviceTier.C)
                assertEquals(DeviceTier.C, emissions.last().deviceTier)
                assertEquals(ProcessingMode.CLOUD, emissions.last().recommendedProcessingMode)
                assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)

                viewModel.updateSettings(autoSave = true, batterySaver = true, handsFree = true)
                assertTrue(emissions.last().learner.autoSave)
                assertTrue(emissions.last().learner.batterySaver)
                assertTrue(emissions.last().learner.handsFree)
            } finally {
                collectJob.cancel()
                viewModel.close()
            }
        }
    }

    @Test
    fun synchronizesDirectWordwayCoreMutationsIntoViewModelStateFlow() = runTest {
        val driver = createInMemorySqlDriver()
        driver.use {
            val clock = FakeClock()
            val core = WordwayCore(driver = it, clock = clock)
            val viewModel = WordwayViewModel(core)
            val emissions = mutableListOf<WordwayUiState>()

            val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.uiState.collect { snapshot -> emissions.add(snapshot) }
            }

            try {
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
                core.setProcessingMode(ProcessingMode.CLOUD).getOrThrow()
                assertEquals(ProcessingMode.CLOUD, emissions.last().processingMode)
                assertTrue(emissions.last().isCloudConsentActive)

                // Direct withdrawal on WordwayCore must immediately update ViewModel's StateFlow.
                core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.WITHDRAWN)
                assertEquals(ProcessingMode.OFFLINE, emissions.last().processingMode)
                assertFalse(emissions.last().isCloudConsentActive)
            } finally {
                collectJob.cancel()
                viewModel.close()
            }

            // Closing the ViewModel unsubscribes from further WordwayCore mutations.
            core.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
            assertFalse(viewModel.uiState.value.isCloudConsentActive)
        }
    }
}
