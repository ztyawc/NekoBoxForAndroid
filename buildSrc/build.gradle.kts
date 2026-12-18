plugins {
    `java-gradle-plugin`
    `kotlin-dsl`
}

apply(from = "../repositories.gradle.kts")

dependencies {
    // Gradle Plugins
    implementation("com.android.tools.build:gradle:9.2.1")
    // AGP's default KGP 2.2.10 does not wire Parcelize into built-in Kotlin.
    runtimeOnly("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
}
