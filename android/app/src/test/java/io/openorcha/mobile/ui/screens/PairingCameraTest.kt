package io.openorcha.mobile.ui.screens

import android.app.Application
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionStrategy
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
}
