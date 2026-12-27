package io.openorcha.mobile

import android.app.Application
import android.content.res.Configuration
import io.openorcha.mobile.data.ContainerStore
import io.openorcha.mobile.data.PairedLinks
import io.openorcha.mobile.widget.Widgets

class OrchaApplication : Application() {
    /** Also before a background check, which starts the app without a screen. */
    override fun onCreate() {
        super.onCreate()
        PairedLinks.open(ContainerStore(this))
    }

    /** The widgets follow the text size, language and clock of the phone. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Widgets(this).redraw()
    }
}

