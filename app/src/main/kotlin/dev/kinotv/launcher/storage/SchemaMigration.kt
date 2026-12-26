package dev.kinotv.launcher.storage

import dev.kinotv.core.model.Layout
import dev.kinotv.core.model.LayoutValidationResult

sealed interface MigrationResult {
    data class Ok(val layout: Layout) : MigrationResult
    data class FutureSchema(val version: Int) : MigrationResult
    data class Invalid(val reason: String) : MigrationResult
}

object SchemaMigration {
    fun process(result: LayoutValidationResult): MigrationResult = when (result) {
        is LayoutValidationResult.Valid -> MigrationResult.Ok(result.layout)
        is LayoutValidationResult.FutureSchema -> MigrationResult.FutureSchema(result.schemaVersion)
        is LayoutValidationResult.Invalid -> MigrationResult.Invalid(result.reason)
    }
}
