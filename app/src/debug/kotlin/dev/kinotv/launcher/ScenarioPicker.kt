package dev.kinotv.launcher

import dev.kinotv.core.model.JsonCodec

/**
 * Debug-only catalog of all 27 screens from assets/fixtures/screens.json for interactive QA.
 */
object ScenarioPicker {
    val allScenarioIds: List<String> = listOf(
        "S01", "S02", "S03", "S04", "S05", "S06a", "S06b", "S07", "S08", "S09",
        "S10", "S11", "S12", "S13", "S14", "S15", "S16", "S17", "S18", "S19",
        "S20", "S21", "S22", "S23", "S24", "S25", "S25b"
    )

    @Suppress("UNCHECKED_CAST")
    fun loadExpectedNodes(screensJson: String, screenId: String): Map<String, IntArray> {
        val root = JsonCodec.parse(screensJson) as Map<String, Any?>
        val screens = root["screens"] as List<Map<String, Any?>>
        val screen = screens.firstOrNull { it["id"] == screenId } ?: return emptyMap()
        val nodes = screen["nodes"] as List<Map<String, Any?>>
        val result = LinkedHashMap<String, IntArray>()
        for (n in nodes) {
            val id = n["id"] as String
            val rect = (n["rect"] as List<Number>).map { it.toInt() }.toIntArray()
            result[id] = rect
        }
        return result
    }
}
