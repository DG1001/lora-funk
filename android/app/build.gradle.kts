import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "de.lorafunk"
    compileSdk = 34

    defaultConfig {
        applicationId = "de.lorafunk"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "0.3"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// Deutsches Vosk-Modell (ca. 44 MB) beim ersten Build laden, es liegt nicht im Repo.
val voskModel = "vosk-model-small-de-0.15"
val voskSha256 = "b7e53c90b1f0a38456f4cd62b366ecd58803cd97cd42b06438e2c131713d5e43"
val fetchVoskModel by tasks.registering {
    val target = file("src/main/assets/model-de")
    onlyIf { !File(target, "uuid").exists() }
    doLast {
        val zip = File(temporaryDir, "$voskModel.zip")
        URI("https://alphacephei.com/vosk/models/$voskModel.zip").toURL().openStream().use { input ->
            zip.outputStream().use { input.copyTo(it) }
        }
        val sha = MessageDigest.getInstance("SHA-256").digest(zip.readBytes()).joinToString("") { "%02x".format(it) }
        check(sha == voskSha256) { "Prüfsumme des Vosk-Modells stimmt nicht: $sha" }
        copy {
            from(zipTree(zip)) { eachFile { path = path.removePrefix("$voskModel/") }; includeEmptyDirs = false }
            into(target)
        }
        File(target, "uuid").writeText(voskModel) // erwartet die Vosk-Bibliothek zum Entpacken
    }
}
tasks.named("preBuild") { dependsOn(fetchVoskModel) }

dependencies {
    implementation("com.alphacephei:vosk-android:0.3.75")
    testImplementation("junit:junit:4.13.2")
}
