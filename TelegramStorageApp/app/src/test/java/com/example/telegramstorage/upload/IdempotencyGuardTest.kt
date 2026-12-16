package com.example.telegramstorage.upload

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdempotencyGuardTest {

    @Test
    fun aDoubleTapGoesThroughOnlyOnce() {
        val g = IdempotencyGuard(windowMs = 2_000)
        assertTrue(g.tryAcquire("content://photo/1", nowMs = 0))
        assertFalse(g.tryAcquire("content://photo/1", nowMs = 150))
    }

    @Test
    fun theSameKeyIsAllowedAgainOnceTheWindowHasPassed() {
        val g = IdempotencyGuard(windowMs = 2_000)
        assertTrue(g.tryAcquire("a", nowMs = 0))
        assertTrue(g.tryAcquire("a", nowMs = 2_000))
    }

    @Test
    fun differentKeysDoNotBlockEachOther() {
        val g = IdempotencyGuard(windowMs = 2_000)
        assertTrue(g.tryAcquire("a", nowMs = 0))
        assertTrue(g.tryAcquire("b", nowMs = 1))
    }

    @Test
    fun theOldestKeyIsForgottenWhenTheGuardIsFull() {
        val g = IdempotencyGuard(windowMs = 10_000, maxKeys = 2)
        assertTrue(g.tryAcquire("a", nowMs = 0))
        assertTrue(g.tryAcquire("b", nowMs = 1))
        assertTrue(g.tryAcquire("c", nowMs = 2)) // pushes "a" out
        assertTrue(g.tryAcquire("a", nowMs = 3))
        assertFalse(g.tryAcquire("c", nowMs = 4))
    }
}
