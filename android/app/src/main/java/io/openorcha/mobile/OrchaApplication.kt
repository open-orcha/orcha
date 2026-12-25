package io.openorcha.mobile

import android.app.Application
import android.content.res.Configuration
import io.openorcha.mobile.widget.Widgets

class OrchaApplication : Application() {
    /** The widgets follow the text size, language and clock of the phone. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Widgets(this).redraw()
    }
}

