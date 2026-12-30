package dev.kinotv.launcher

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Looper
import android.widget.FrameLayout
import dev.kinotv.launcher.storage.MediaWorkPool
import dev.kinotv.launcher.ui.Theme
import dev.kinotv.launcher.ui.widgets.AvatarCircleView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class M611eAvatarTest {
    private fun field(view: AvatarCircleView, name: String): Any? =
        AvatarCircleView::class.java.getDeclaredField(name).apply { isAccessible = true }.get(view)

    @Test fun changingProfileOrDetachingDropsLatePhotoWithoutUiDecode() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        Theme.init(activity)
        val root = FrameLayout(activity)
        activity.setContentView(root)
        val view = AvatarCircleView(activity)
        root.addView(view)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        var workerThread: Thread? = null
        view.photoLoader = { _, _ ->
            workerThread = Thread.currentThread()
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            bitmap
        }
        view.profileId = "one"
        view.avatarSpec = "photo:one.jpg"
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        view.profileId = "two"
        view.avatarSpec = "initials:0"
        root.removeView(view)
        release.countDown()
        assertTrue(MediaWorkPool.awaitIdle())
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertNotSame(Looper.getMainLooper().thread, workerThread)
        assertNull(field(view, "photo"))
        controller.pause().stop().destroy()
    }

    @Test fun monogramGradientAndMemojiAreReusedAcrossDraws() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        Theme.init(context)
        val view = AvatarCircleView(context)
        view.layout(0, 0, 120, 120)
        val canvas = Canvas(Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888))
        view.avatarSpec = "initials:1"
        view.draw(canvas)
        val paint = field(view, "monogramPaint") as Paint
        val shader = paint.shader
        assertNotNull(shader)
        view.draw(canvas)
        assertSame(shader, paint.shader)
        view.avatarSpec = "memoji:0"
        view.draw(canvas)
        val drawable = field(view, "memoDrawable")
        assertNotNull(drawable)
        view.draw(canvas)
        assertSame(drawable, field(view, "memoDrawable"))
    }
}
