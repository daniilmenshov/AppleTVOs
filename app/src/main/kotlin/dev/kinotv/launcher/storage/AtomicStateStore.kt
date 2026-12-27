package dev.kinotv.launcher.storage

import android.util.AtomicFile
import dev.kinotv.core.model.Failure
import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.LayoutValidationResult
import dev.kinotv.core.model.LayoutValidator
import dev.kinotv.core.ports.StateStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

interface AtomicFileBackend {
    fun exists(): Boolean
    fun readFully(): ByteArray
    fun writeAtomically(bytes: ByteArray)
}

class AndroidAtomicFileBackend(file: File) : AtomicFileBackend {
    private val atomicFile = AtomicFile(file)

    override fun exists(): Boolean = atomicFile.baseFile.exists()

    override fun readFully(): ByteArray = atomicFile.readFully()

    override fun writeAtomically(bytes: ByteArray) {
        var stream: FileOutputStream? = null
        try {
            stream = atomicFile.startWrite()
            stream.write(bytes)
            stream.flush()
            atomicFile.finishWrite(stream)
        } catch (e: Exception) {
            if (stream != null) {
                atomicFile.failWrite(stream)
            }
            throw e
        }
    }
}

sealed interface ReadStateResult {
    data class Loaded(val layout: Layout, val fromBackup: Boolean = false) : ReadStateResult
    data class SafeMode(val fallback: Layout, val failure: Failure) : ReadStateResult
}

/**
 * Dual-AtomicFile state store (primary + backup) matching SPEC §3:
 * - Never deletes valid backup before primary commit succeeds.
 * - Never overwrites an unknown future schemaVersion > 1 (T10).
 * - Recovers from backup or safe in-memory layout when corrupted (T09).
 */
class AtomicStateStore(
    private val primary: AtomicFileBackend,
    private val backup: AtomicFileBackend,
    private val defaultLocale: String = Layout.DEFAULT_LOCALE
) : StateStore {

    constructor(filesDir: File, defaultLocale: String = Layout.DEFAULT_LOCALE) : this(
        primary = AndroidAtomicFileBackend(File(File(filesDir, "kino"), "layout-v1.json")),
        backup = AndroidAtomicFileBackend(File(File(filesDir, "kino"), "layout-v1.bak.json")),
        defaultLocale = defaultLocale
    )

    @Volatile
    var lastReadFutureSchema: Boolean = false
        private set

    fun readDetailed(): ReadStateResult {
        lastReadFutureSchema = false
        if (!primary.exists() && !backup.exists()) {
            return ReadStateResult.Loaded(Layout.safeDefault(locale = defaultLocale, onboarded = false))
        }

        val primaryResult = tryReadBackend(primary)
        when (primaryResult) {
            is MigrationResult.Ok -> return ReadStateResult.Loaded(primaryResult.layout, fromBackup = false)
            is MigrationResult.FutureSchema -> {
                // Do not overwrite unknown newer schema (T10)
                lastReadFutureSchema = true
                return ReadStateResult.SafeMode(
                    fallback = Layout.safeDefault(locale = defaultLocale, onboarded = true),
                    failure = Failure.BadLayout("future_schema_${primaryResult.version}", isFutureSchema = true)
                )
            }
            is MigrationResult.Invalid, null -> { /* Try backup below */ }
        }

        val backupResult = tryReadBackend(backup)
        return when (backupResult) {
            is MigrationResult.Ok -> ReadStateResult.Loaded(backupResult.layout, fromBackup = true)
            is MigrationResult.FutureSchema -> {
                lastReadFutureSchema = true
                ReadStateResult.SafeMode(
                    fallback = Layout.safeDefault(locale = defaultLocale, onboarded = true),
                    failure = Failure.BadLayout("future_schema_${backupResult.version}", isFutureSchema = true)
                )
            }
            is MigrationResult.Invalid, null -> {
                // Keep corrupt file untouched until explicit reset
                ReadStateResult.SafeMode(
                    fallback = Layout.safeDefault(locale = defaultLocale, onboarded = true),
                    failure = Failure.BadLayout("corrupt_layout")
                )
            }
        }
    }

    override fun read(): Layout = when (val detailed = readDetailed()) {
        is ReadStateResult.Loaded -> detailed.layout
        is ReadStateResult.SafeMode -> detailed.fallback
    }

    override fun commit(next: Layout): Result<Unit> {
        if (lastReadFutureSchema) {
            return Result.failure(StateWriteException(Failure.BadLayout("future_schema", isFutureSchema = true)))
        }
        return when (val v = LayoutValidator.validate(next)) {
            is LayoutValidationResult.FutureSchema ->
                Result.failure(StateWriteException(Failure.BadLayout("future_schema", isFutureSchema = true)))
            is LayoutValidationResult.Invalid ->
                Result.failure(StateWriteException(Failure.BadLayout(v.reason)))
            is LayoutValidationResult.Valid -> {
                try {
                    val encoded = StateCodec.encode(v.layout)
                    val primaryExisted = primary.exists()
                    if (primaryExisted) {
                        val existingBytes = try {
                            primary.readFully()
                        } catch (_: Exception) {
                            null
                        }
                        if (existingBytes != null) {
                            when (SchemaMigration.process(StateCodec.decode(existingBytes))) {
                                is MigrationResult.FutureSchema -> {
                                    lastReadFutureSchema = true
                                    return Result.failure(
                                        StateWriteException(Failure.BadLayout("future_schema", isFutureSchema = true))
                                    )
                                }
                                is MigrationResult.Ok -> {
                                    // Preserve previous valid snapshot in backup before writing new primary (SPEC §3, A6)
                                    backup.writeAtomically(existingBytes)
                                }
                                is MigrationResult.Invalid -> {
                                    // Never overwrite a valid backup with a corrupt primary file
                                }
                            }
                        }
                    }

                    primary.writeAtomically(encoded)

                    // On first-ever write when no backup exists yet, seed backup with this valid initial snapshot
                    if (!primaryExisted && !backup.exists()) {
                        try {
                            backup.writeAtomically(encoded)
                        } catch (_: Exception) {
                            // Primary is already safely committed
                        }
                    }
                    Result.success(Unit)
                } catch (e: IOException) {
                    val msg = e.message.orEmpty().lowercase()
                    val failure = if (msg.contains("enospc") || msg.contains("no space")) {
                        Failure.OutOfSpace()
                    } else {
                        Failure.BadLayout("io_error")
                    }
                    Result.failure(StateWriteException(failure, e))
                } catch (e: Exception) {
                    Result.failure(StateWriteException(Failure.BadLayout("write_error"), e))
                }
            }
        }
    }

    private fun tryReadBackend(backend: AtomicFileBackend): MigrationResult? {
        if (!backend.exists()) return null
        return try {
            val bytes = backend.readFully()
            SchemaMigration.process(StateCodec.decode(bytes))
        } catch (_: Exception) {
            MigrationResult.Invalid("read_error")
        }
    }
}

class StateWriteException(val failure: Failure, cause: Throwable? = null) : IOException(failure.userMessageKey, cause)
