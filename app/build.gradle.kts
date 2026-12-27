plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
    alias(libs.plugins.ksp)
}

val supported = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
val abis = providers.gradleProperty("buildAbis").orNull?.split(",") ?: supported
require(abis.isNotEmpty() && abis.all { it in supported })
val nativeLibs = layout.buildDirectory.dir("generated/jniLibs")
val ndkRevision = "30.0.16248370"
val buildNative = tasks.register<Exec>("buildNative") {
    workingDir(rootDir)
    inputs.files(fileTree("../native/src"), file("../native/Cargo.toml"), file("../native/Cargo.lock"),
        file("../tools/build-native.py"), file("../rust-toolchain.toml"))
    inputs.property("abis", abis)
    inputs.property("ndkRevision", ndkRevision)
    outputs.dir(nativeLibs)
    commandLine("python3", "tools/build-native.py", nativeLibs.get().asFile, ndkRevision, *abis.toTypedArray())
}
val hostParser = tasks.register<Exec>("hostParser") {
    workingDir(rootDir)
    commandLine("cargo", "build", "--manifest-path", "native/Cargo.toml", "--locked")
}
tasks.withType<Test>().configureEach {
    dependsOn(hostParser)
    if (name == "testDebugUnitTest") outputs.dir(layout.buildDirectory.dir("reader-sample"))
    systemProperty("ehbinder.parser", file("../native/target/debug/" + System.mapLibraryName("ehbinder")).absolutePath)
    testLogging { events("failed", "skipped", "passed") }
}
android {
    namespace = "com.hycnyl.ehbinder"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    ndkVersion = ndkRevision
    defaultConfig {
        applicationId = "com.hycnyl.ehbinder"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters.addAll(abis) }
    }
    splits {
        abi {
            isEnable = true
            reset()
            include(*abis.toTypedArray())
            isUniversalApk = true
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = null
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets.getByName("main").jniLibs.srcDir(nativeLibs.get().asFile)
    sourceSets.getByName("androidTest").assets.srcDir("schemas")
    packaging.resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/INDEX.LIST")
    dependenciesInfo.includeInApk = false
    lint { checkReleaseBuilds = true }
}
tasks.named("preBuild").configure { dependsOn(buildNative) }
kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "-opt-in=kotlinx.serialization.ExperimentalSerializationApi"
        )
    }
}
ksp { arg("room.schemaLocation", file("schemas").absolutePath) }

dependencies {
    val bom = platform("androidx.compose:compose-bom:${libs.versions.compose.get()}")
    implementation(bom)
    androidTestImplementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:${libs.versions.lifecycle.get()}")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:${libs.versions.lifecycle.get()}")
    implementation("androidx.datastore:datastore-preferences:1.2.1")
    implementation("androidx.room:room-runtime:${libs.versions.room.get()}")
    ksp("androidx.room:room-compiler:${libs.versions.room.get()}")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:${libs.versions.coroutines.get()}")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:${libs.versions.serialization.get()}")
    implementation("io.github.pdvrieze.xmlutil:serialization:0.91.3")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-cbor:${libs.versions.serialization.get()}")
    implementation("io.ktor:ktor-client-core:${libs.versions.ktor.get()}")
    implementation("io.ktor:ktor-client-okhttp:${libs.versions.ktor.get()}")
    implementation("com.squareup.okhttp3:okhttp:${libs.versions.okhttp.get()}")
    implementation("io.coil-kt.coil3:coil-compose:${libs.versions.coil.get()}")
    implementation("io.coil-kt.coil3:coil-network-okhttp:${libs.versions.coil.get()}")
    testImplementation("junit:junit:4.13.2")
    testImplementation("io.ktor:ktor-client-mock:${libs.versions.ktor.get()}")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
