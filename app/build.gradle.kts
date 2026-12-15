import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.example.superiorcontroller"
    testBuildType = "parallel"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    signingConfigs {
        create("release") {
            if (keystorePropertiesFile.exists()) {
                storeFile = file(keystoreProperties["storeFile"] as String)
                storePassword = keystoreProperties["storePassword"] as String
                keyAlias = keystoreProperties["keyAlias"] as String
                keyPassword = keystoreProperties["keyPassword"] as String
            }
        }
    }

    defaultConfig {
        applicationId = "com.example.superiorcontroller"
        minSdk = 28
        targetSdk = 36
        versionCode = 10
        versionName = "1.9.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        create("parallel") {
            initWith(getByName("debug"))
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".parallel"
            matchingFallbacks += "debug"
        }
        release {
            isMinifyEnabled = false
            if (keystorePropertiesFile.exists()) signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.datastore.preferences)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    add("parallelImplementation", libs.androidx.compose.ui.test.manifest)
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.applicationId.set("io.github.juanes545.superiorcontroller")
    }
}

val checkControlParity by tasks.registering {
    group = "verification"
    description = "Require command coverage or an explicit local-only decision for controller actions."
    val sources = layout.projectDirectory.dir("src/main/java/com/example/superiorcontroller")
    val model = sources.file("viewmodel/GamepadViewModel.kt")
    val buttons = sources.file("hid/GamepadConstants.kt")
    val catalog = sources.file("control/Catalog.kt")
    val session = sources.file("control/ControlSession.kt")
    inputs.files(model, buttons, catalog, session)
    doLast {
        val localOnly = setOf(
            "completeOnboarding", "setRootDiagnostics", "setProfileWarningSuppressed", "dismissMacroWarning",
            "processHardwareKeyEvent", "processHardwareMotionEvent", "recoverConnection",
            // Low-level paths: the public contract uses refreshBondedDevices and switchToDevice.
            "getBondedDevices", "connectToDevice", "connectToKnownDevice"
        )
        val actions = Regex("""(?m)^    (?:public )?(?:suspend )?fun (\w+)\(""")
            .findAll(model.asFile.readText()).map { it.groupValues[1] }.toSet()
        val source = catalog.asFile.readText() + "\n" + session.asFile.readText()
        val routed = Regex("""\bvm\.(\w+)\(""").findAll(source).map { it.groupValues[1] }.toSet()
        val keys = Regex("""const val (\w+)\s*=\s*1 shl""")
            .findAll(buttons.asFile.readText().substringBefore("object HatSwitch"))
            .map { it.groupValues[1] }.toSet()
        val mapped = Regex("""to GamepadButtons\.(\w+)""").findAll(catalog.asFile.readText())
            .map { it.groupValues[1] }.toSet()
        check(actions.isNotEmpty() && keys.isNotEmpty() && keys == mapped &&
            actions - localOnly - routed == emptySet<String>() && localOnly - actions == emptySet<String>() &&
            routed.intersect(localOnly).isEmpty()) {
            "Control parity: missing=${actions - localOnly - routed}, stale=${localOnly - actions}, " +
                "local exposed=${routed.intersect(localOnly)}, buttons=${(keys - mapped) + (mapped - keys)}"
        }
    }
}

tasks.named("preBuild") { dependsOn(checkControlParity) }