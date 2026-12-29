package dev.kinotv.core.model

object RouteId {
    const val S01 = "S01"
    const val S02 = "S02"
    const val S03 = "S03"
    const val S04 = "S04"
    const val S05 = "S05"
    const val S05b = "S05b"
    const val S05c = "S05c"
    const val S06a = "S06a"
    const val S06b = "S06b"
    const val S07 = "S07"
    const val S08 = "S08"
    const val S09 = "S09"
    const val S10 = "S10"
    const val S10b = "S10b"
    const val S11 = "S11"
    const val S12 = "S12"
    const val S13 = "S13"
    const val S14 = "S14"
    const val S15 = "S15"
    const val S16 = "S16"
    const val S17 = "S17"
    const val S19 = "S19"
    const val S25 = "S25"
    const val S25b = "S25b"
}

data class Frame(
    val id: String,
    val focus: FocusId,
    val firstRow: Int = 0,
    val preferredCol: Int = 0,
    val argument: String? = null
)
