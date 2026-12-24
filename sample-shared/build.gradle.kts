plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKmpLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    androidLibrary {
        namespace = "dev.ynagai.autograph.sample.shared"
        // The Compose floor, deliberately — not `android-sampleCompileSdk`. Staying on the published
        // key is what makes this module a live check that a *Compose* consumer can build at the floor
        // the README advertises: CI's `build -x :sample-shared:assemble`
        // still runs :sample-shared:compileAndroidMain and checkAndroidMainAarMetadata (the exclusion
        // drops packaging, not the Android compile), which no library module can demonstrate itself.
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
    }

    // Regular (non-XCFramework) framework export: sample-ios/ embeds this directly from the local
    // build output via the standard KMP "embedAndSignAppleFrameworkForXcode" Gradle task, run from
    // an Xcode "Run Script" build phase — unlike autograph-segment's XCFramework export, this
    // isn't published for external consumption, so there's no need to bundle both device/simulator
    // slices into one distributable artifact.
    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework {
            baseName = "sample_shared"
            // What the README tells an app with its own framework to export: its captures reach Swift
            // under their own names, and the sample hands them to the AutographUI product.
            export(projects.autographCore)
            export(projects.autographContext)
            export(projects.autographUikit)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(projects.autographCore)
            implementation(projects.autographCompose)
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
        }
        iosMain.dependencies {
            // The native (non-Compose) tap capture the SwiftUI sample screen exercises. iOS-only, so
            // it cannot live in commonMain alongside the rest.
            // `api`, because the framework exports them.
            api(projects.autographCore)
            api(projects.autographUikit)
            api(projects.autographContext)
        }
    }
}
