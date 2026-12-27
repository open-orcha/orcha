package io.openorcha.mobile.ui.screens

import android.app.Application
import android.graphics.Rect
import android.media.Image
import android.os.Looper
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionStrategy
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PairingCameraTest {
    /** Without this the camera gives 640 x 480, and a pairing code is too small in it. */
    @Test fun theReaderAsksForLargePicturesAndTakesTheNearestSize() {
        val asked = codePictures()
        assertEquals(1920 to 1080, asked.resolutionStrategy!!.boundSize!!.let { it.width to it.height })
        assertEquals(ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER, asked.resolutionStrategy!!.fallbackRule)
        assertEquals(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY, asked.aspectRatioStrategy)
    }

    // ---- the reader stops at the first code

    private class Picture : ImageProxy {
        var closed = 0
        override fun close() { closed++ }
        override fun getCropRect() = Rect()
        override fun setCropRect(rect: Rect?) = Unit
        override fun getFormat() = 0
        override fun getHeight() = 1080
        override fun getWidth() = 1920
        override fun getPlanes() = emptyArray<ImageProxy.PlaneProxy>()
        override fun getImageInfo(): ImageInfo = error("not asked")
        override fun getImage(): Image? = null
    }

    private var reads = 0
    private val found = mutableListOf<String>()
    private var answer: () -> Task<List<String?>>? = { Tasks.forResult(emptyList()) }
    private val untilCode = UntilCode({ reads++; answer() }, found::add)

    private fun show(): Picture = Picture().also {
        untilCode.analyze(it)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun noPictureIsReadAfterTheFirstCode() {
        repeat(3) { assertEquals(1, show().closed) } // no code in these: each one is read
        assertEquals(3, reads)
        answer = { Tasks.forResult(listOf(null, " ", "the code")) }
        assertEquals(1, show().closed)
        assertEquals(listOf("the code"), found)

        reads = 0
        repeat(5) { assertEquals(1, show().closed) } // the camera needs each picture back
        assertEquals(0, reads)
        assertEquals(listOf("the code"), found)
    }

    @Test fun aPictureThatCannotBeReadIsGivenBackAndTheNextOneIsRead() {
        for (bad in listOf<() -> Task<List<String?>>?>({ null }, { error("closed") }, { Tasks.forException(Exception("no")) })) {
            answer = bad
            assertEquals(1, show().closed)
        }
        answer = { Tasks.forResult(listOf("the code")) }
        show()
        assertEquals(4, reads)
        assertEquals(listOf("the code"), found)
    }

    @Test fun aCodeThatComesAfterTheStopIsNotUsed() {
        val slow = TaskCompletionSource<List<String?>>()
        answer = { slow.task }
        val picture = show()
        assertEquals(0, picture.closed) // the reader still has it
        untilCode.stop()
        slow.setResult(listOf("the code"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, picture.closed)
        assertEquals(1, show().closed)
        assertEquals(1, reads)
        assertEquals(emptyList(), found)
    }
}
