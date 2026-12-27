package dev.kinotv.launcher

import dev.kinotv.core.ports.Clock

class FakeClock(
    var currentElapsedMs: Long = 100_000L,
    var fixedTimeText: String = "21:41",
    var fixedDateText: String = "Четверг, 24 декабря"
) : Clock {
    override fun elapsedMs(): Long = currentElapsedMs
}
