import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val waldenPackage = "com.w57736e.walden"
val ndkRevision = "29.0.14206865"
val androidAbis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

abstract class BuildWorkspaceNative : Exec() {
    @get:OutputDirectory abstract val libraries: DirectoryProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty
}

android {
    namespace = "com.w57736e.walden"
    compileSdk = 37
    ndkVersion = ndkRevision

    defaultConfig {
        applicationId = waldenPackage
        minSdk = 34
        targetSdk = 36
        versionCode = 40
        versionName = "0.6.0"
    }
    splits {
        abi {
            isEnable = true
            reset()
            include(*androidAbis.toTypedArray())
            isUniversalApk = true
        }
    }
    buildFeatures {
        compose = true
        aidl = true
    }
    packaging.jniLibs.useLegacyPackaging = true
    packaging.resources.merges += "META-INF/LICENSE.md"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin.compilerOptions.jvmTarget.set(JvmTarget.JVM_17)

androidComponents.onVariants { variant ->
    val variantName = variant.name
    val buildType = checkNotNull(variant.buildType)
    for (abi in androidAbis) {
        val nativeTask = tasks.register<BuildWorkspaceNative>("buildWorkspaceNative_${variantName}_${abi.replace('-', '_')}") {
            libraries.set(layout.buildDirectory.dir("workspace-native/$variantName/$abi"))
            assets.set(layout.buildDirectory.dir("workspace-assets/$variantName/$abi"))
            inputs.files(fileTree("src/main/cpp"), rootProject.file("scripts/build-native.sh"), rootProject.file("scripts/generate-keymap.py"),
                rootProject.fileTree("scripts") { include("libvterm-*.patch") }, rootProject.file("scripts/build-proot.sh"),
                rootProject.fileTree("scripts") { include("proot-*.patch") })
            inputs.property("ndkRevision", ndkRevision)
            inputs.property("applicationId", waldenPackage)
            inputs.property("abi", abi)
            inputs.property("buildType", buildType)
            commandLine("bash", rootProject.file("scripts/build-native.sh"), libraries.get().asFile, ndkRevision,
                assets.get().asFile, waldenPackage, abi, buildType)
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(nativeTask, BuildWorkspaceNative::libraries)
        if (abi == "arm64-v8a") {
            variant.sources.assets?.addGeneratedSourceDirectory(nativeTask, BuildWorkspaceNative::assets)
        }
    }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.navigation3:navigation3-ui:1.2.2")
    implementation("androidx.compose.material3:material3")
    implementation("com.materialkolor:material-kolor:4.0.5") {
        exclude(group = "org.jetbrains.compose.material3")
        exclude(group = "org.jetbrains.compose.runtime")
        exclude(group = "org.jetbrains.compose.ui")
    }
    implementation("org.msgpack:msgpack-core:0.9.11")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.10")
    implementation("org.bouncycastle:bcpg-jdk18on:1.87")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
