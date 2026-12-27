package dev.kinotv.launcher

import dev.kinotv.core.model.ReceiverConnectionState
import dev.kinotv.core.model.ReceiverSnapshot
import dev.kinotv.core.ports.ReceiverPort

class FakeReceiver(
    var state: ReceiverConnectionState = ReceiverConnectionState.UNKNOWN,
    var installed: Boolean = false
) : ReceiverPort {
    override fun snapshot(): ReceiverSnapshot = ReceiverSnapshot(
        version = 1,
        sequence = 1,
        state = state,
        installed = installed,
        advertisedName = "Kino TV (Demo)",
        pinRequired = true
    )

    override fun openSettings(): Result<Unit> = Result.success(Unit)
}
