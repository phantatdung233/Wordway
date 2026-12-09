package com.wordway.shared.core.ask

import platform.Foundation.NSRecursiveLock

internal actual class SessionLock {
    private val lock = NSRecursiveLock()

    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        return try {
            block()
        } finally {
            lock.unlock()
        }
    }
}
