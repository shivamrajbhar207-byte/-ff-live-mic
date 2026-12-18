plugins {
    id("com.android.application") version "8.7.3" apply false
    // RootEncoder 2.8.1 and its resolved Kotlin libraries use Kotlin metadata
    // newer than 2.0.21. Keep AGP 8.7.3 and upgrade the Kotlin compiler.
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
    id("com.google.gms.google-services") version "4.6.0" apply false
}
