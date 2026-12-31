package com.janeluo.tuneunseal.model

import org.junit.Assert.fail

inline fun <reified T : Throwable> expectThrows(block: () -> Unit): T {
    try {
        block()
    } catch (e: Throwable) {
        if (e is T) return e
        throw AssertionError("期望 ${T::class.java.simpleName}，实际为 ${e::class.java.simpleName}: ${e.message}", e)
    }
    fail("期望抛出 ${T::class.java.simpleName}，但未抛出异常")
    throw AssertionError("unreachable")
}
