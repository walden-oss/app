import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val waldenPackage = "com.w57736e.walden"
val ndkRevision = "29.0.14206865"
val binaries = layout.buildDirectory.dir("workspace-native")
val generatedAssets = layout.buildDirectory.dir("workspace-assets")
val buildNative = tasks.register<Exec>("buildWorkspaceNative") {
    inputs.files(fileTree("src/main/cpp"), rootProject.file("scripts/build-native.sh"), rootProject.file("scripts/generate-keymap.py"),
        rootProject.file("scripts/libvterm-csi-leaders.patch"), rootProject.file("scripts/build-proot.sh"),
        rootProject.file("scripts/proot-walden.patch"))
    inputs.property("ndkRevision", ndkRevision)
    inputs.property("applicationId", waldenPackage)
    outputs.dirs(binaries, generatedAssets)
    commandLine("bash", rootProject.file("scripts/build-native.sh"), binaries.get().asFile, ndkRevision,
        generatedAssets.get().asFile, waldenPackage)
}

android {
    namespace = "local.workspace"
    compileSdk = 37
    ndkVersion = ndkRevision

    defaultConfig {
        applicationId = waldenPackage
        minSdk = 34
        targetSdk = 36
        versionCode = 23
        versionName = "0.5.0-beta.1"
        ndk.abiFilters += "arm64-v8a"
    }
    buildFeatures {
        compose = true
        aidl = true
    }
    packaging.jniLibs.useLegacyPackaging = true
    packaging.resources.merges += "META-INF/LICENSE.md"
    sourceSets.getByName("main").jniLibs.directories.add(binaries.get().asFile.absolutePath)
    sourceSets.getByName("main").assets.directories.add(generatedAssets.get().asFile.absolutePath)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin.compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
tasks.matching { it.name.startsWith("merge") && (it.name.endsWith("JniLibFolders") || it.name.endsWith("Assets")) }.configureEach {
    dependsOn(buildNative)
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3")
    implementation("com.materialkolor:material-kolor:4.0.5") {
        exclude(group = "org.jetbrains.compose.material3")
        exclude(group = "org.jetbrains.compose.runtime")
        exclude(group = "org.jetbrains.compose.ui")
    }
    implementation("org.msgpack:msgpack-core:0.9.11")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.10")
    implementation("org.bouncycastle:bcpg-jdk18on:1.87")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
