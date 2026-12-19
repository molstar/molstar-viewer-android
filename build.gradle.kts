buildscript {
    dependencies {
        // AGP 9.5 defaults to Kotlin 2.2.10, which uses deprecated Gradle configuration APIs.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
    }
}

plugins {
    id("com.android.application") version "9.5.3" apply false
}
