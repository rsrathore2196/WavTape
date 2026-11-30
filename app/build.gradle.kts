import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.StringReader
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.HexFormat

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.androidx.baselineprofile)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

val wavtapeSpeechRuntime = layout.buildDirectory.file("assistant/dependencies/sherpa-onnx-1.12.40.aar")
val prepareWavTapeSpeechRuntime by tasks.registering {
  val source = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.12.40/sherpa-onnx-static-link-onnxruntime-1.12.40.aar"
  val checksum = "f6c225258b8528ab7537ff92fbb452df4c68d31632c19f45c8ddb9b56eea238d"
  inputs.property("source", source)
  inputs.property("checksum", checksum)
  outputs.file(wavtapeSpeechRuntime)
  doLast {
    val target = outputs.files.singleFile
    target.parentFile.mkdirs()
    val temporary = target.resolveSibling("${target.name}.partial")
    try {
      val digest = MessageDigest.getInstance("SHA-256")
      val connection = URI(source).toURL().openConnection().apply {
        connectTimeout = 15_000
        readTimeout = 30_000
      }
      DigestInputStream(connection.getInputStream(), digest).use { input ->
        temporary.outputStream().use { input.copyTo(it) }
      }
      check(HexFormat.of().formatHex(digest.digest()) == checksum) { "Could not verify the speech runtime" }
      Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } finally {
      temporary.delete()
    }
  }
}

// The release workflow signs on a separate runner that never executes Gradle.
val requireUnsignedReleaseOptIn by tasks.registering {
  inputs.property("unsignedReleaseAllowed", providers.gradleProperty("wavtapeUnsignedRelease")
    .map { it == "true" }.orElse(false))
  doLast {
    check(inputs.properties["unsignedReleaseAllowed"] == true) {
      "Use the WavTape Release workflow for a signed APK. " +
        "Set -PwavtapeUnsignedRelease=true only to build an unsigned intermediate."
    }
  }
}

tasks.configureEach {
  if (name == "packageRelease" || name == "packageReleaseBundle") {
    dependsOn(requireUnsignedReleaseOptIn)
  }
}

android {
  namespace = "com.example"
  compileSdk {
    version = release(37) { minorApiLevel = 0 }
  }

  defaultConfig {
    applicationId = "com.aistudio.xtremeplayer.vkmz"
    minSdk = 24
    targetSdk = 36
    versionCode = 13
    versionName = "2.3"

    // Optional authenticated lyrics routes; public providers work without these values.
    for (keyName in listOf("PAXSENIX_API_KEY", "MUSIXMATCH_API_KEY")) {
      val value = providers.gradleProperty(keyName).orElse(providers.environmentVariable(keyName)).orElse("").get()
      buildConfigField("String", keyName, "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
    }

    // Last.fm credentials: read from .env first, then Gradle property or environment variables
    // (such as AI Studio Secrets or CI), falling back to .env.example placeholders.
    val dotEnvProperties = Properties().apply {
      val text = providers.fileContents(rootProject.layout.projectDirectory.file(".env")).asText.orNull
      if (!text.isNullOrBlank()) {
        StringReader(text).use(::load)
      }
    }
    for ((keyName, placeholder) in listOf(
      "LASTFM_API_KEY" to "MY_LASTFM_API_KEY",
      "LASTFM_SECRET" to "MY_LASTFM_SECRET"
    )) {
      val envFileValue = dotEnvProperties.getProperty(keyName)?.trim()?.trim('"').orEmpty()
      val value = envFileValue.takeIf { it.isNotEmpty() && it != placeholder }
        ?: providers.gradleProperty(keyName)
          .orElse(providers.environmentVariable(keyName))
          .orElse(placeholder)
          .get()
          .trim()
          .trim('"')
          .ifEmpty { placeholder }
      buildConfigField("String", keyName, "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
    }

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  bundle {
    language {
      // App Language can select any bundled translation while offline.
      enableSplit = false
    }
  }

  val wavtapeAbiSplits = providers.gradleProperty("wavtapeAbiSplits").map { it == "true" }.getOrElse(false)
  if (wavtapeAbiSplits) {
    splits {
      abi {
        isEnable = true
        reset()
        include("arm64-v8a", "armeabi-v7a")
        isUniversalApk = true
      }
    }
    packaging {
      jniLibs {
        // Keep ARM universal (arm64-v8a + armeabi-v7a) under workspace sync limits; debug/AAB builds retain x86/x86_64.
        excludes += listOf("lib/x86/**", "lib/x86_64/**")
      }
    }
  }

  signingConfigs {
    getByName("debug") {
      // Preserve existing local debug signatures; fresh checkouts use the
      // standard Android debug keystore, generated automatically by AGP.
      val localDebugKeystore = rootProject.file("debug.keystore")
      if (localDebugKeystore.isFile) {
        storeFile = localDebugKeystore
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
      }
    }
  }

  buildTypes {
    release {
      isDebuggable = false
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
    create("benchmark") {
      initWith(getByName("release"))
      applicationIdSuffix = ".benchmark"
      isDebuggable = false
      signingConfig = signingConfigs.getByName("debug")
      matchingFallbacks += listOf("release")
    }
  }
  compileOptions {
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      isReturnDefaultValues = true
      all {
        it.maxHeapSize = "2048m"
      }
    }
  }
  sourceSets {
    getByName("test").assets.srcDir("$projectDir/schemas")
    getByName("androidTest").assets.srcDir("$projectDir/schemas")
    getByName("androidTest").assets.srcDir("src/test/resources/audio")
  }
  packaging {
    jniLibs {
      // Compress bundled native libraries (e.g. sherpa-onnx) so universal APKs stay well under 100 MB.
      useLegacyPackaging = true
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

@Suppress("DEPRECATION_ERROR") // Kotlin 2.4 enables it by default; explicitly pin the requested contract on this compiler.
composeCompiler {
  // Explicit on Kotlin 2.x; retain compiler-safe identity checks for ordinary List parameters.
  featureFlags.add(org.jetbrains.kotlin.compose.compiler.gradle.ComposeFeatureFlag.StrongSkipping)
}

baselineProfile {
  // Generation is an explicit device operation, never a dependency of normal release builds.
  automaticGenerationDuringBuild = false
  saveInSrc = true
  mergeIntoMain = true
  baselineProfileOutputDir = "baselineProfiles"
}

ksp {
  arg("room.schemaLocation", "$projectDir/schemas")
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
  ignoreList.add("LASTFM_API_KEY")
  ignoreList.add("LASTFM_SECRET")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

dependencies {
  implementation(files(wavtapeSpeechRuntime).builtBy(prepareWavTapeSpeechRuntime))
  implementation("org.apache.commons:commons-compress:1.27.1")
  coreLibraryDesugaring(libs.desugar.jdk.libs)
  baselineProfile(project(":benchmark"))
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.work.runtime)
  implementation("androidx.tracing:tracing:1.2.0")
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.security.crypto)
  implementation(libs.androidx.webkit)
  implementation(libs.coil.compose)
  implementation(libs.media3.exoplayer)
  implementation(libs.media3.exoplayer.hls)
  implementation(libs.media3.exoplayer.dash)
  implementation(libs.media3.session)
  implementation(libs.media3.ui)
  implementation(libs.media3.common)
  implementation(libs.media3.datasource)
  implementation(libs.media3.okhttp)
  // Google's HCT numerics for the connected Material palettes are vendored
  // under ui/theme/colorutilities with their Apache-2.0 license.
  // implementation(libs.androidx.palette.ktx)
  implementation("androidx.profileinstaller:profileinstaller:1.4.0")
  implementation("androidx.emoji2:emoji2:1.3.0") // Explicit API for deferred initialization (already present at runtime).
  implementation(libs.okhttp)
  implementation(libs.innertubex)
  implementation(libs.ktor.client.okhttp)
  implementation(libs.ktor.client.content.negotiation)
  implementation(libs.ktor.serialization.kotlinx.json)
  // implementation(libs.converter.moshi)
  implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  implementation(libs.firebase.appcheck.recaptcha)
  implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.androidx.work.testing)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.room.testing)
  testImplementation(libs.roborazzi)
  testImplementation(libs.roborazzi.compose)
  testImplementation(libs.roborazzi.junit.rule)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  androidTestImplementation(libs.androidx.room.testing)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}
