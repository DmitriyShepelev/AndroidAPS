import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

// Top-level build file where you can add configuration options common to all sub-projects/modules.

buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath(libs.com.android.tools.build)
        classpath(libs.com.google.gms)
        classpath(libs.com.google.firebase.gradle)

        // NOTE: Do not place your application dependencies here; they belong
        // in the individual module build.gradle files

        classpath(libs.kotlin.gradlePlugin)
        classpath(libs.kotlin.allopen)
        classpath(libs.kotlin.serialization)
    }
}

plugins {
    alias(libs.plugins.klint) apply false
    alias(libs.plugins.moduleDependencyGraph)
    alias(libs.plugins.ksp) apply false
}

allprojects {
    repositories {
        google()
        mavenCentral()
        maven("https://maven.google.com")
        maven("https://jitpack.io")
    }
    
    // Use lazy task configuration to avoid configuring tasks that won't run
    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            freeCompilerArgs.add("-opt-in=kotlin.RequiresOptIn")
            freeCompilerArgs.add("-opt-in=kotlin.ExperimentalUnsignedTypes")
            freeCompilerArgs.add("-Xjvm-default=all") //Support @JvmDefault
            jvmTarget.set(Versions.jvmTarget)
        }
    }
    
    tasks.withType<JavaCompile>().configureEach {
        options.compilerArgs.addAll(listOf("-Xlint:deprecation", "-Xlint:unchecked"))
    }

    // Only load ktlint when explicitly requested via -PenableKtlint or running ktlint tasks
    if (project.hasProperty("enableKtlint") || gradle.startParameter.taskNames.any { it.contains("ktlint", ignoreCase = true) }) {
        apply(plugin = "org.jlleitschuh.gradle.ktlint")
    }
}

// Only load jacoco aggregation when coverage is requested
if (project.hasProperty("coverage") || gradle.startParameter.taskNames.any { it.contains("jacoco", ignoreCase = true) || it.contains("coverage", ignoreCase = true) }) {
    apply(from = "jacoco_aggregation.gradle.kts")
}

tasks.register<Delete>("clean").configure {
    delete(rootProject.layout.buildDirectory)
}

tasks.register("buildSignedFullRelease") {
    group = "build"
    description = "Builds signed fullRelease APK (+AAB) using local-signing.properties"

    val signingPropsFile = rootProject.file("local-signing.properties")
    val rootDir = rootProject.rootDir

    doFirst {
        if (!signingPropsFile.exists()) {
            throw GradleException(
                "Missing local signing config: ${signingPropsFile.path}. " +
                    "Create it with storeFile/storePassword/keyAlias/keyPassword."
            )
        }

        val signingProps = java.util.Properties().apply {
            signingPropsFile.inputStream().use { load(it) }
        }

        val requiredKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
        val missingKeys = requiredKeys.filter { signingProps.getProperty(it).isNullOrBlank() }
        if (missingKeys.isNotEmpty()) {
            throw GradleException(
                "local-signing.properties is missing keys: ${missingKeys.joinToString(", ")}" 
            )
        }

        val storePath = signingProps.getProperty("storeFile")
        val storeFile = File(storePath).let { 
            if (it.isAbsolute) it else File(rootDir, storePath)
        }
        if (!storeFile.exists()) {
            throw GradleException("Keystore not found: ${storeFile.path}")
        }
    }

    dependsOn(":app:assembleFullRelease")
    dependsOn(":app:bundleFullRelease")
}
