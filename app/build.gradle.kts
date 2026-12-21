import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.strata.files"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "dev.strata.files"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "0.3.0"

        // OAuth app registrations for cloud drives come from gradle properties (~/.gradle/gradle.properties or
        // -P flags), never from the repository. A provider with no client id is shown as "not set up in this build".
        // See docs/CLOUD.md.
        fun prop(name: String) = providers.gradleProperty(name).orElse("").get()
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"${prop("strata.oauth.google.clientId")}\"")
        buildConfigField("String", "MICROSOFT_CLIENT_ID", "\"${prop("strata.oauth.microsoft.clientId")}\"")
        buildConfigField("String", "DROPBOX_APP_KEY", "\"${prop("strata.oauth.dropbox.appKey")}\"")
        buildConfigField("String", "BOX_CLIENT_ID", "\"${prop("strata.oauth.box.clientId")}\"")
        buildConfigField("String", "BOX_CLIENT_SECRET", "\"${prop("strata.oauth.box.clientSecret")}\"")
        manifestPlaceholders["appAuthRedirectScheme"] = "dev.strata.files"
        // GitHub repository (owner/name) whose releases the app checks for updates; a fork sets its own.
        val updateRepo = providers.gradleProperty("strata.update.repo").orElse("manula-sameera/strata-files").get()
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
    }

    // Release signing comes from local.properties (RELEASE_STORE_FILE, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS,
    // RELEASE_KEY_PASSWORD), written by the release-signing action in CI. Without them the release APK is unsigned.
    val localProps = Properties().apply {
        val file = rootProject.file("local.properties")
        if (file.isFile) file.inputStream().use { load(it) }
    }
    val releaseStoreFile = localProps.getProperty("RELEASE_STORE_FILE")?.takeIf { it.isNotBlank() }
    val releaseSigning = releaseStoreFile?.let {
        signingConfigs.create("release") {
            storeFile = file(it)
            storePassword = localProps.getProperty("RELEASE_STORE_PASSWORD")
            keyAlias = localProps.getProperty("RELEASE_KEY_ALIAS")
            keyPassword = localProps.getProperty("RELEASE_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            releaseSigning?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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

    packaging {
        resources {
            // Duplicate metadata from Bouncy Castle, Apache and OkHttp jars.
            excludes += listOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
            )
        }
    }
}

dependencies {
    implementation(project(":core:vfs"))
    implementation(project(":core:archive"))
    implementation(project(":core:syntax"))
    implementation(project(":core:templates"))
    implementation(project(":core:office"))
    implementation(project(":core:rename"))
    implementation(project(":core:compare"))
    implementation(project(":core:vault"))
    implementation(libs.zxing.core)
    implementation(project(":core:analyzer"))
    implementation(project(":core:root"))
    implementation(project(":core:backup"))
    implementation(project(":core:crypto"))
    implementation(project(":core:gesture"))
    implementation(project(":net:common"))
    implementation(project(":net:ftp"))
    implementation(project(":net:sftp"))
    implementation(project(":net:smb"))
    implementation(project(":net:webdav"))
    implementation(project(":net:s3"))
    implementation(project(":server:ftp"))
    implementation(project(":server:http"))
    implementation(project(":net:download"))
    implementation(project(":net:upnp"))
    implementation(project(":net:transfer"))
    implementation(project(":net:cloud"))
    implementation(project(":net:update"))
    implementation(libs.appauth)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.coil.svg)
    implementation(libs.coil.gif)
    implementation(libs.telephoto.zoomable.image.coil3)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.libsu.core)
    implementation(libs.libsu.io)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.extended)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    // Network libraries log through SLF4J; drop it so nothing (hosts, user names) reaches logcat.
    runtimeOnly(libs.slf4j.nop)

    testImplementation(libs.junit)
}
