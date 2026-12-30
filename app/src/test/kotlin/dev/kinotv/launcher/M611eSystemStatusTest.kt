package dev.kinotv.launcher

import android.os.Looper
import dev.kinotv.core.model.*
import dev.kinotv.core.ports.*
import dev.kinotv.core.state.*
import dev.kinotv.launcher.system.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class M611eSystemStatusTest {
    @Test fun systemStatusRunsOffMainAndOlderResultIsDropped() {
        val context = RuntimeEnvironment.getApplication()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val emitted = mutableListOf<Action>()
        var worker: Thread? = null
        val runner = EffectRunner(
            stateStore = object : StateStore {
                override fun read() = Layout.safeDefault(onboarded = true)
                override fun commit(next: Layout) = Result.success(Unit)
            },
            catalog = object : Catalog { override fun list(locale: String) = emptyList<Item>() },
            appOpener = object : AppOpener { override fun open(id: ItemId) = Result.success(Unit) },
            launchResolver = LaunchResolver(context), settingsGateway = SettingsGateway(context),
            receiverPort = object : ReceiverPort {
                override fun snapshot() = ReceiverSnapshot()
                override fun openSettings() = Result.success(Unit)
            }, onApplyLocale = {}, onFinishActivity = {}, dispatch = { emitted.add(it) },
            readNetworkStatus = {
                worker = Thread.currentThread()
                val call = calls.incrementAndGet()
                if (call == 1) { entered.countDown(); release.await(5, TimeUnit.SECONDS) }
                NetworkStatus(call == 2, if (call == 2) "wifi" else null)
            }, readHomeActive = { true }, readBootLaunch = { true }
        )
        try {
            runner.refreshSystemStatus()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            runner.refreshSystemStatus()
            release.countDown()
            runner.awaitIdleForTest()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertNotSame(Looper.getMainLooper().thread, worker)
            assertEquals(listOf(Action.NetworkStatusChanged(true, "wifi"), Action.HomeStatusChanged(true, true)), emitted)
        } finally { release.countDown(); runner.shutdown() }
    }
}
