package com.wordway.shared.core.engine

import com.wordway.shared.contracts.Band
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.LanguageCode as ContractLanguageCode
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.PhonemeAssessment
import com.wordway.shared.contracts.ProcessingMode as ContractProcessingMode
import com.wordway.shared.contracts.TargetLanguageCode
import com.wordway.shared.contracts.WordAssessment
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.TargetLanguage

/**
 * Lightweight in-memory Fake Engine at the system boundary for Seam 1 tests.
 */
internal class FakeEngine(
    var onSubmitAsk: suspend (EngineAskRequest) -> EngineAskResult = { request ->
        defaultAskSuccess(request)
    },
    var onAssessPronunciation: suspend (EnginePronunciationRequest) -> EnginePronunciationResult = { request ->
        defaultPronunciationSuccess(request)
    },
    var onCancelAsk: suspend (String) -> Unit = {},
) : Engine {
    val submittedAsks = mutableListOf<EngineAskRequest>()
    val cancelledAskIds = mutableListOf<String>()
    val pronunciationRequests = mutableListOf<EnginePronunciationRequest>()

    override suspend fun submitAsk(request: EngineAskRequest): EngineAskResult {
        submittedAsks.add(request)
        return onSubmitAsk(request)
    }

    override suspend fun cancelAsk(askId: String) {
        cancelledAskIds.add(askId)
        onCancelAsk(askId)
    }

    override suspend fun assessPronunciation(
        request: EnginePronunciationRequest,
    ): EnginePronunciationResult {
        pronunciationRequests.add(request)
        return onAssessPronunciation(request)
    }

    companion object {
        fun defaultAskSuccess(
            request: EngineAskRequest,
            term: String = "cup",
            sense: String = "cái cốc",
        ): EngineAskResult.Success {
            val targetLang = request.targetLanguage.toContractTargetLanguage()
            val nativeLang = ContractLanguageCode.VI
            val mode = when (request.processingMode) {
                ProcessingMode.OFFLINE -> ContractProcessingMode.OFFLINE
                ProcessingMode.CLOUD -> ContractProcessingMode.CLOUD
            }
            val response = ResponseContract(
                responseId = "resp-${request.askId}",
                askId = request.askId,
                nativeLanguage = nativeLang,
                targetLanguage = targetLang,
                processingMode = mode,
                confidence = 0.94,
                isLowConfidence = false,
                modelVersion = if (mode == ContractProcessingMode.CLOUD) "gemma4-cloud-v1" else "gemma4-local-v1",
                segments = listOf(
                    ResponseSegmentContract(seq = 0, lang = nativeLang, text = "Đây là"),
                    ResponseSegmentContract(
                        seq = 1,
                        lang = targetLang.toContractLanguageCode(),
                        text = term,
                    ),
                    ResponseSegmentContract(seq = 2, lang = nativeLang, text = "nghĩa là $sense."),
                ),
            )
            val candidate = CardCandidateContract(
                term = term,
                canonicalTerm = term.trim().lowercase(),
                partOfSpeech = PartOfSpeech.NOUN,
                sense = sense,
                phonetic = "/kʌp/",
                example = CardExample(
                    target = "Please pass me the $term.",
                    native = "Làm ơn đưa tôi $sense.",
                ),
                topic = "daily_objects",
                difficulty = Difficulty.A1,
                targetLanguage = targetLang,
                nativeLanguage = nativeLang,
                confidence = 0.92,
            )
            return EngineAskResult.Success(
                askId = request.askId,
                idempotencyKey = request.idempotencyKey,
                response = response,
                cardCandidates = listOf(candidate),
            )
        }

        fun defaultPronunciationSuccess(
            request: EnginePronunciationRequest,
            band: Band = Band.GOOD,
        ): EnginePronunciationResult.Success = EnginePronunciationResult.Success(
            attemptId = request.attemptId,
            idempotencyKey = request.idempotencyKey,
            assessment = PronunciationAssessmentContract(
                overall = 91.0,
                band = band,
                confidence = 0.88,
                modelVersion = "pam-0.1",
                words = listOf(
                    WordAssessment(
                        text = request.referenceTerm,
                        score = 91.0,
                        phonemes = listOf(
                            PhonemeAssessment(expected = "k", heard = "k", score = 95.0),
                            PhonemeAssessment(expected = "ʌ", heard = "ʌ", score = 88.0),
                            PhonemeAssessment(expected = "p", heard = "p", score = 90.0),
                        ),
                    ),
                ),
            ),
        )
    }
}

private fun TargetLanguage.toContractTargetLanguage(): TargetLanguageCode = when (this) {
    TargetLanguage.EN -> TargetLanguageCode.EN
    TargetLanguage.JA -> TargetLanguageCode.JA
    TargetLanguage.KO -> TargetLanguageCode.KO
    TargetLanguage.ZH -> TargetLanguageCode.ZH
    TargetLanguage.FR -> TargetLanguageCode.FR
}

private fun TargetLanguageCode.toContractLanguageCode(): ContractLanguageCode = when (this) {
    TargetLanguageCode.EN -> ContractLanguageCode.EN
    TargetLanguageCode.JA -> ContractLanguageCode.JA
    TargetLanguageCode.KO -> ContractLanguageCode.KO
    TargetLanguageCode.ZH -> ContractLanguageCode.ZH
    TargetLanguageCode.FR -> ContractLanguageCode.FR
}
