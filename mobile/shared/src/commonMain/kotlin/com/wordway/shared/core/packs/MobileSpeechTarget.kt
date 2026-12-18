package com.wordway.shared.core.packs

enum class MobileSpeechTarget {
    ANDROID_LITERT,
    IOS_COREML,
}

expect val currentMobileSpeechTarget: MobileSpeechTarget
