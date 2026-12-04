package com.wordway.android

import android.app.Activity
import android.os.Bundle
import com.wordway.shared.WordwayCoreBootstrap

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Minimal shell verifying linkage against KMP :shared.
        WordwayCoreBootstrap.defaultInfo()
    }
}
