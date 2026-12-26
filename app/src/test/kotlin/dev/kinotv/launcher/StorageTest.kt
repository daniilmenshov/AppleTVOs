package dev.kinotv.launcher

import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.ItemId
import dev.kinotv.core.model.Layout
import dev.kinotv.launcher.storage.AtomicFileBackend
import dev.kinotv.launcher.storage.AtomicStateStore
import dev.kinotv.launcher.storage.ReadStateResult
import dev.kinotv.launcher.storage.StateWriteException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class StorageTest {

    private class MemoryBackend(
        var data: ByteArray? = null,
        var failWith: IOException? = null,
        var corruptOnWrite: Boolean = false
    ) : AtomicFileBackend {
        var writeCount = 0

        override fun exists(): Boolean = data != null

        override fun readFully(): ByteArray = data?.copyOf() ?: throw IOException("Missing")

        override fun writeAtomically(bytes: ByteArray) {
            writeCount++
            failWith?.let { throw it }
            if (corruptOnWrite) {
                throw IOException("Simulated power loss during atomic write")
            }
            data = bytes.copyOf()
        }
    }

    @Test
    fun t09_powerLossMidWriteRecoversValidDocument() {
        val primary = MemoryBackend()
        val backup = MemoryBackend()
        val store = AtomicStateStore(primary, backup)

        val v1 = Layout.safeDefault(locale = "ru", onboarded = true)
        assertTrue(store.commit(v1).isSuccess)

        // Simulate power loss mid-write of v2 on primary
        primary.corruptOnWrite = true
        val v2 = v1.copy(locale = "de")
        assertTrue(store.commit(v2).isFailure)

        // Primary still holds valid v1 (atomic guarantee)
        val loaded = store.readDetailed()
        assertTrue(loaded is ReadStateResult.Loaded)
        assertEquals("ru", (loaded as ReadStateResult.Loaded).layout.locale)

        // Even if primary file gets corrupted externally, backup recovers v1
        primary.data = "{truncated".toByteArray(Charsets.UTF_8)
        val fromBackup = store.readDetailed()
        assertTrue(fromBackup is ReadStateResult.Loaded)
        assertTrue((fromBackup as ReadStateResult.Loaded).fromBackup)
        assertEquals("ru", fromBackup.layout.locale)
    }

    @Test
    fun t10_futureSchema99IsNotOverwritten() {
        val raw = """{"schemaVersion":99,"future":true}""".toByteArray(Charsets.UTF_8)
        val primary = MemoryBackend(data = raw)
        val backup = MemoryBackend()
        val store = AtomicStateStore(primary, backup)

        val res = store.readDetailed()
        assertTrue(res is ReadStateResult.SafeMode)
        val safe = res as ReadStateResult.SafeMode
        assertTrue((safe.failure as Failure.BadLayout).isFutureSchema)
        assertTrue(store.lastReadFutureSchema)

        // Attempting to commit must refuse and leave original bytes untouched
        val commitRes = store.commit(Layout.safeDefault(onboarded = true))
        assertTrue(commitRes.isFailure)
        assertEquals(0, primary.writeCount)
        assertEquals(String(raw, Charsets.UTF_8), String(primary.data!!, Charsets.UTF_8))
    }

    @Test
    fun t11_duplicatePinIdsRejectedKeepingOldData() {
        val primary = MemoryBackend()
        val backup = MemoryBackend()
        val store = AtomicStateStore(primary, backup)

        val valid = Layout.safeDefault(locale = "ru", onboarded = true)
        assertTrue(store.commit(valid).isSuccess)
        val originalBytes = primary.data!!.copyOf()

        val duplicate = valid.updateCurrentProfile { p ->
            p.copy(
                pins = listOf(
                    ItemId.app("com.netflix.ninja"),
                    ItemId.app("com.netflix.ninja"),
                    null, null, null,
                    ItemId.LOCAL_SETTINGS
                )
            )
        }
        val res = store.commit(duplicate)
        assertTrue(res.isFailure)
        assertEquals(String(originalBytes, Charsets.UTF_8), String(primary.data!!, Charsets.UTF_8))
    }

    @Test
    fun t12_diskFullOutOfSpacePreservesOldOrder() {
        val primary = MemoryBackend()
        val backup = MemoryBackend()
        val store = AtomicStateStore(primary, backup)

        val initial = Layout.safeDefault(locale = "ru", onboarded = true)
        assertTrue(store.commit(initial).isSuccess)
        val savedBefore = primary.data!!.copyOf()

        primary.failWith = IOException("write failed: ENOSPC (No space left on device)")
        val updated = initial.copy(locale = "de")
        val res = store.commit(updated)
        assertTrue(res.isFailure)
        val ex = res.exceptionOrNull() as StateWriteException
        assertTrue(ex.failure is Failure.OutOfSpace)
        assertFalse(ex.failure.userMessageKey.isBlank())
        assertEquals(String(savedBefore, Charsets.UTF_8), String(primary.data!!, Charsets.UTF_8))
    }
}
