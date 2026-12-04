import com.android.build.api.variant.BuildConfigField
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

fun loadProperties(file: File): Properties? =
    file.takeIf { it.exists() }?.let { f -> Properties().apply { f.inputStream().use(::load) } }

val localProperties = loadProperties(rootProject.file("local.properties"))
val keystoreProperties = loadProperties(rootProject.file("keystore.properties"))

val googleOAuthClientId: Provider<String> = providers.gradleProperty("GOOGLE_OAUTH_CLIENT_ID")
    .orElse(localProperties?.getProperty("GOOGLE_OAUTH_CLIENT_ID").orEmpty())

android {
    namespace = "com.sakshammittal.tidybyte"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.sakshammittal.tidybyte"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("standard") { dimension = "distribution" }
        create("google") { dimension = "distribution" }
    }

    signingConfigs {
        // Signs only when keystore.properties exists, so CI and fresh worktrees build unsigned.
        if (keystoreProperties != null) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

// Fails only when a google-flavor build runs with an empty client ID. A task action, not
// configuration code, so the check also runs on a configuration-cache hit.
abstract class CheckGoogleOAuthClientId : DefaultTask() {
    @get:Input abstract val clientId: Property<String>
    @get:OutputFile abstract val output: RegularFileProperty

    @TaskAction
    fun check() {
        val id = clientId.get().trim()
        if (id.isEmpty()) {
            throw GradleException(
                "GOOGLE_OAUTH_CLIENT_ID is empty. The google flavor needs it: pass " +
                    "-PGOOGLE_OAUTH_CLIENT_ID=<client id> or add it to local.properties. " +
                    "Standard builds do not need it.",
            )
        }
        output.get().asFile.writeText(id)
    }
}

androidComponents {
    onVariants { variant ->
        val isGoogle = variant.productFlavors.any { it.second == "google" }
        val field = if (isGoogle) {
            val check = tasks.register<CheckGoogleOAuthClientId>(
                "check${variant.name.replaceFirstChar(Char::uppercase)}OAuthClientId",
            ) {
                clientId.set(googleOAuthClientId)
                output.set(layout.buildDirectory.file("intermediates/oauth_client_id/${variant.name}.txt"))
            }
            // Mapping the check task's output makes generateBuildConfig depend on the check.
            check.flatMap { it.output }.map { BuildConfigField("String", "\"${it.asFile.readText()}\"", null) }
        } else {
            provider { BuildConfigField("String", "\"\"", null) }
        }
        variant.buildConfigFields?.put("GOOGLE_OAUTH_CLIENT_ID", field)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.navigation.suite)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.glance.material3)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.effect)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui.compose)
    implementation(libs.androidx.heifwriter)
    implementation(libs.androidx.exifinterface)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.mlkit.text.recognition)
    implementation(libs.mlkit.image.labeling)
    implementation(libs.mlkit.face.detection)
    implementation(libs.play.review)

    "googleImplementation"(libs.play.services.auth)
    "googleImplementation"(libs.androidx.browser)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.work.testing)
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
