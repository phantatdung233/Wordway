package com.wordway.android.ui

import com.wordway.shared.core.ConsentDecision
import com.wordway.shared.core.ConsentType
import com.wordway.shared.core.LearnerMutationOutcome
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.WordwayCore

enum class CloudFallbackRequestOutcome {
    SWITCHED_TO_CLOUD,
    FAILED,
}

object CloudConsentGate {
    fun requestCloudProcessing(
        core: WordwayCore,
        onError: (String) -> Unit = {},
    ): CloudFallbackRequestOutcome {
        if (!core.learner.state.value.isCloudConsentActive) {
            core.learner.recordConsent(ConsentType.CLOUD_PROCESSING, ConsentDecision.GRANTED)
        }
        return when (val res = core.learner.setProcessingMode(ProcessingMode.CLOUD)) {
            is LearnerMutationOutcome.Succeeded -> CloudFallbackRequestOutcome.SWITCHED_TO_CLOUD
            is LearnerMutationOutcome.Failed -> {
                onError(res.messageVi)
                CloudFallbackRequestOutcome.FAILED
            }
        }
    }
}
