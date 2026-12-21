plugins {
    id("com.android.application") version "8.13.1" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.21" apply false
    // Play upload (internal testing track). 3.x is the line for Android Gradle plugin 8.x; 4.x needs plugin 9.
    id("com.github.triplet.play") version "3.13.0" apply false
}

