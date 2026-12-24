import com.android.build.api.variant.FilterConfiguration
import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.StringReader
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.androidx.baselineprofile)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

val releaseArmAbis = setOf("arm64-v8a", "armeabi-v7a")
val universalAbis = releaseArmAbis + setOf("x86", "x86_64")
val wavtapeAppLinkHost = providers.gradleProperty("wavtapeAppLinkHost").orNull?.trim().orEmpty()
require(wavtapeAppLinkHost.isEmpty() || wavtapeAppLinkHost.matches(
  Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}"))) {
  "wavtapeAppLinkHost must be the lowercase HTTPS host authorized for WavTape App Links."
}
val wavtapeReleaseAbi = providers.gradleProperty("wavtapeReleaseAbi").orNull?.trim().orEmpty()
val wavtapeAbiSplits = providers.gradleProperty("wavtapeAbiSplits").map { it == "true" }.getOrElse(false)
require(wavtapeReleaseAbi.isEmpty() || wavtapeReleaseAbi in releaseArmAbis) {
  "wavtapeReleaseAbi must be arm64-v8a or armeabi-v7a."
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
    versionCode = 14
    versionName = "2.4"
    manifestPlaceholders["wavtapeAppLinkEnabled"] = wavtapeAppLinkHost.isNotEmpty().toString()
    manifestPlaceholders["wavtapeAppLinkHost"] = wavtapeAppLinkHost.ifEmpty { "disabled.invalid" }
    buildConfigField("String", "WAVTAPE_APP_LINK_HOST", "\"$wavtapeAppLinkHost\"")

    externalNativeBuild {
      cmake { arguments += "-DANDROID_STL=c++_static" }
    }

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

  ndkVersion = "28.2.13676358"
  externalNativeBuild {
    cmake {
      path = file("src/main/cpp/audio/CMakeLists.txt")
      version = "3.22.1"
    }
  }

  bundle {
    language {
      // App Language can select any bundled translation while offline.
      enableSplit = false
    }
  }

  if (wavtapeReleaseAbi.isNotEmpty()) {
    splits {
      abi {
        isEnable = true
        reset()
        include(wavtapeReleaseAbi)
        isUniversalApk = false
      }
    }
  } else if (wavtapeAbiSplits) {
    splits {
      abi {
        isEnable = true
        reset()
        include(*universalAbis.toTypedArray())
        isUniversalApk = true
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
      isMinifyEnabled = false
      isShrinkResources = false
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
      // Compress bundled native libraries to keep universal APKs smaller.
      useLegacyPackaging = true
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

androidComponents {
  if (wavtapeAbiSplits && wavtapeReleaseAbi.isEmpty()) {
    onVariants(selector().withBuildType("release")) { variant ->
      // All included ABIs contribute to Universal. Disable only the standalone x86 outputs.
      variant.outputs.forEach { output ->
        val abi = output.filters.singleOrNull { it.filterType == FilterConfiguration.FilterType.ABI }
        if (abi != null && abi.identifier !in releaseArmAbis) output.enabled.set(false)
      }
    }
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
  implementation(libs.media3.cast)
  implementation(libs.media3.ui)
  implementation(libs.media3.common)
  implementation(libs.media3.datasource)
  implementation(libs.media3.okhttp)
  // Google's HCT numerics for the connected Material palettes are vendored
  // under ui/theme/colorutilities with their Apache-2.0 license.
  implementation(libs.androidx.palette.ktx)
  implementation("androidx.profileinstaller:profileinstaller:1.4.0")
  implementation("androidx.emoji2:emoji2:1.3.0") // Explicit API for deferred initialization (already present at runtime).
  implementation(libs.okhttp)
  implementation(libs.innertubex)
  implementation(libs.ktor.client.okhttp)
  implementation(libs.ktor.client.content.negotiation)
  implementation(libs.ktor.serialization.kotlinx.json)
  // implementation(libs.converter.moshi)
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
