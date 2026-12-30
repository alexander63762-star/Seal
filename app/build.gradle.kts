@file:Suppress("UnstableApiUsage")

import com.android.build.api.variant.FilterConfiguration
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.util.Base64
import javax.imageio.ImageIO
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFiles
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.room)
    alias(libs.plugins.ktfmt.gradle)
}

val keystorePropertiesFile: File = rootProject.file("keystore.properties")

val splitApks = !project.hasProperty("noSplits")

val abiFilterList = (properties["ABI_FILTERS"] as String).split(';')

val abiCodes = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86" to 3, "x86_64" to 4)

val baseVersionName = currentVersion.name
val currentVersionCode = currentVersion.code.toInt()


// Genera el icono launcher desde el logotipo incluido en assets/foca-logo.b64.
// Tarea tipada con entradas/salidas declaradas para ser compatible con la
// caché de configuración (sin capturar referencias del script).
abstract class GenerateFocaIconTask : DefaultTask() {
    @get:InputFile abstract val logoFile: RegularFileProperty

    @get:OutputFiles abstract val outputFiles: ListProperty<RegularFile>

    @get:Input abstract val iconSizes: ListProperty<Int>

    @TaskAction
    fun generate() {
        val encoded = logoFile.get().asFile.readText().replace("\\s+".toRegex(), "")
        val source = ImageIO.read(ByteArrayInputStream(Base64.getDecoder().decode(encoded)))
        outputFiles.get().zip(iconSizes.get()).forEach { (target, size) ->
            val file = target.asFile
            file.parentFile.mkdirs()
            val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
            val graphics = image.createGraphics()
            graphics.drawImage(source, 0, 0, size, size, null)
            graphics.dispose()
            ImageIO.write(image, "png", file)
        }
    }
}

val generateFocaIcon by tasks.registering(GenerateFocaIconTask::class) {
    val densities =
        listOf(
            "mipmap-mdpi" to (48 to 108),
            "mipmap-hdpi" to (72 to 162),
            "mipmap-xhdpi" to (96 to 216),
            "mipmap-xxhdpi" to (144 to 324),
            "mipmap-xxxhdpi" to (192 to 432),
        )
    val outputs =
        densities.flatMap { (folder, sizes) ->
            listOf(
                "src/main/res/$folder/ic_launcher.png" to sizes.first,
                "src/main/res/$folder/ic_launcher_round.png" to sizes.first,
                "src/main/res/$folder/ic_launcher_foreground.png" to sizes.second,
            )
        } + ("src/main/res/drawable-nodpi/foca_launcher_foreground.png" to 432)
    logoFile.set(layout.projectDirectory.file("assets/foca-logo.b64"))
    outputFiles.set(outputs.map { layout.projectDirectory.file(it.first) })
    iconSizes.set(outputs.map { it.second })
}

tasks.configureEach {
    if (name.startsWith("process") && name.endsWith("Resources")) {
        dependsOn(generateFocaIcon)
    }
}

android {
    compileSdk = 36

    if (keystorePropertiesFile.exists()) {
        val keystoreProperties = Properties()
        keystoreProperties.load(FileInputStream(keystorePropertiesFile))
        signingConfigs {
            create("githubPublish") {
                keyAlias = keystoreProperties["keyAlias"].toString()
                keyPassword = keystoreProperties["keyPassword"].toString()
                storeFile = file(keystoreProperties["storeFile"]!!)
                storePassword = keystoreProperties["storePassword"].toString()
            }
        }
    }

    buildFeatures { buildConfig = true }

    defaultConfig {
        applicationId = "com.junkfood.seal"
        minSdk = 24
        targetSdk = 35
        versionCode = 200_000_150
        check(versionCode == currentVersionCode)

        versionName = baseVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        if (splitApks) {
            splits {
                abi {
                    isEnable = true
                    reset()
                    include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
                    isUniversalApk = true
                }
            }
        } else {
            ndk { abiFilters.addAll(abiFilterList) }
        }
    }

    room { schemaDirectory("$projectDir/schemas") }
    ksp { arg("room.incremental", "true") }

    androidComponents {
        onVariants { variant ->
            variant.outputs.forEach { output ->
                val name =
                    if (splitApks) {
                        output.filters
                            .find { it.filterType == FilterConfiguration.FilterType.ABI }
                            ?.identifier
                    } else {
                        abiFilterList.firstOrNull()
                    }

                val baseAbiCode = abiCodes[name]

                if (baseAbiCode != null) {
                    output.versionCode.set(baseAbiCode + (output.versionCode.get() ?: 0))
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("githubPublish")
            }
        }
        debug {
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("githubPublish")
            }
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            resValue("string", "app_name", "Foca Descargas")
        }
    }

    flavorDimensions += "publishChannel"

    productFlavors {
        create("generic") {
            dimension = "publishChannel"
            isDefault = true
        }

        create("githubPreview") {
            dimension = "publishChannel"
            applicationIdSuffix = ".preview"
            resValue("string", "app_name", "Foca Descargas")
        }

        create("fdroid") {
            dimension = "publishChannel"
            versionName = "$baseVersionName-(F-Droid)"
        }
    }

    lint { disable.addAll(listOf("MissingTranslation", "ExtraTranslation", "MissingQuantity")) }

    applicationVariants.all {
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                "FocaDescargas-${defaultConfig.versionName}-${name}.apk"
        }
    }

    kotlinOptions { freeCompilerArgs = freeCompilerArgs + "-opt-in=kotlin.RequiresOptIn" }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        jniLibs.useLegacyPackaging = true
    }
    androidResources { generateLocaleConfig = true }

    namespace = "com.junkfood.seal"
}

ktfmt { kotlinLangStyle() }

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":color"))

    implementation(libs.bundles.core)

    implementation(libs.androidx.lifecycle.runtimeCompose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.bundles.androidxCompose)
    implementation(libs.bundles.accompanist)

    implementation(libs.coil.kt.compose)

    implementation(libs.kotlinx.serialization.json)

    implementation(libs.koin.android)
    implementation(libs.koin.compose)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.okhttp)

    implementation(libs.bundles.youtubedlAndroid)

    implementation(libs.mmkv)

    testImplementation(libs.junit4)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.androidx.test.espresso.core)
    implementation(libs.androidx.compose.ui.tooling)
}
