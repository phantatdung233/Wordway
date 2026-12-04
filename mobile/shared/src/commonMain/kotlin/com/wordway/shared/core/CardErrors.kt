package com.wordway.shared.core

import com.wordway.shared.contracts.TargetLanguageCode

data object NoActiveTrack : CoreError

data class TrackLanguageMismatch(
    val activeTrackLanguage: TargetLanguage,
    val candidateLanguage: TargetLanguageCode,
) : CoreError

data class CardNotFound(val cardId: String) : CoreError

data class PhotoNotFound(
    val cardId: String,
    val photoId: String,
) : CoreError

data class TripNotFound(val tripId: String) : CoreError

data class InvalidCardInput(val reason: String) : CoreError

data class InvalidTrip(val reason: String) : CoreError

data class InvalidTopic(val reason: String) : CoreError
