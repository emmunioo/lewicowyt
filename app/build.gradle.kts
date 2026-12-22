plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.gms.google-services")
}

val updateRepository: String = providers.gradleProperty("UPDATE_REPOSITORY").orElse("").get()
// Testy lokalne: adres manifestu lokalnego serwera testowego jako serwer domyślny (np. z emulatora
// `-Plewicowyt.localTestServer=http://10.0.2.2:2140/manifest.json`). Działa WYŁĄCZNIE w buildzie debug —
// release zawsze używa produkcyjnego serwera domyślnego, więc testowy adres nie może trafić do wydania.
val localTestServer: String = providers.gradleProperty("lewicowyt.localTestServer").orElse("").get()

fun String.asBuildConfigString(): String = "\"${replace("\\", "\\\\").replace("\"", "\\\"")}\""
val isWindowsHost = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
val avatarScript = rootProject.file("tools/Prepare-BundledAvatars.ps1")
val creatorCatalog = project.file("czesc_wspolna/main/assets/creators.json")
val bundledAvatarDirectory = project.file("czesc_wspolna/main/assets/bundled_avatars")
val ytDlpPath = providers.gradleProperty("LEWICOWYT_YTDLP_PATH").orElse("")
val cjxlPath = providers.gradleProperty("LEWICOWYT_CJXL_PATH").orElse("")
val avatarCommand = mutableListOf(
    "powershell.exe",
    "-NoProfile",
    "-ExecutionPolicy",
    "Bypass",
    "-File",
    avatarScript.absolutePath,
    "-ProjectRoot",
    rootProject.projectDir.absolutePath,
    "-AllowExistingOnFailure",
).apply {
    ytDlpPath.get().takeIf(String::isNotBlank)?.let {
        addAll(listOf("-YtDlpPath", it))
    }
    cjxlPath.get().takeIf(String::isNotBlank)?.let {
        addAll(listOf("-CjxlPath", it))
    }
}

tasks.register<Exec>("refreshBundledAvatars") {
    group = "release tooling"
    description = "Jawnie odświeża zamrożony pakiet awatarów JXL 176x176 (sieć)"
    enabled = isWindowsHost
    inputs.files(avatarScript, creatorCatalog)
    inputs.property("ytDlpPath", ytDlpPath)
    inputs.property("cjxlPath", cjxlPath)
    outputs.dir(bundledAvatarDirectory)
    // Wynik zależy od żywych profili YouTube, których Gradle nie potrafi
    // zahaszować jako wejścia. Jawne wywołanie ma więc zawsze robić refresh.
    outputs.upToDateWhen { false }
    commandLine(avatarCommand)
}

// Stary układ app/src NIE może istnieć obok czesc_wspolna/github/google: AGP dołącza domyślne src/<zestaw> do zestawów
// źródeł, więc pozostałość (np. po kopiowaniu do repozytorium bez usuwania plików) dałaby setki błędów „Redeclaration".
check(!project.file("src").exists()) {
    "app/src nie może istnieć — kod aplikacji jest w app/czesc_wspolna, app/github i app/google (usuń stary app/src)"
}

android {
    namespace = "pl.lewicowyt.notifier"

    compileSdk {
        // compileSdk 37.2 (tylko API do kompilacji; targetSdk zostaje 36): wymagane przez OkHttp 5.5.x, zstd-jni 1.6.x
        // i Compose 1.13 (co najmniej 37.1)
        version = release(37) {
            minorApiLevel = 2
        }
    }

    // wąskie moduły natywne (patrz app/czesc_wspolna/main/cpp): enkoder MozJPEG, dekoder AVIF oraz własny dekoder
    // JPEG XL (progresywny, nad libjxl). NDK skonfigurowany lokalnie.
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "pl.lewicowyt.notifier"
        minSdk = 26
        targetSdk = 36
        versionCode = 23
        versionName = "1.10"

        // Repozytorium wydań dla samoaktualizacji z GitHub Releases — używa go wyłącznie kod wersji GitHub (app/github).
        // Wersja Google Play (app/google) aktualizuje się przez Google Play (Play In-App Updates).
        buildConfigField("String", "UPDATE_REPOSITORY", updateRepository.asBuildConfigString())
        // pusty = produkcyjny serwer domyślny (CommunityDefaults); nadpisywany tylko w debug (localTestServer)
        buildConfigField("String", "LOCAL_TEST_DEFAULT_ENDPOINT", "\"\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // ABI ustawiamy PER FLAVOR (arm = v7a+v8a, x64 = x86_64), nie tutaj — patrz productFlavors niżej.
        externalNativeBuild {
            cmake {
                // libjxl (dekoder JXL) to C++ → potrzebuje STL; linkujemy go statycznie do liblewicowyt_jxl.so.
                // mozjpeg/avif są w C i STL nie używają. (Dawniej było "none", gdy był tylko kod C.)
                arguments += listOf("-DANDROID_STL=c++_static")
                // Budujemy TYLKO nasze biblioteki (nie fuzzery/testy/narzędzia libjxl/highway) — mniej czasu i APK.
                targets += listOf("lewicowyt_mozjpeg", "lewicowyt_avif", "lewicowyt_jxl")
            }
        }
    }

    // OSOBNY APK per ABI (O-1) — mniejsze pliki: arm64-v8a (prawie wszystkie dzisiejsze telefony),
    // armeabi-v7a (stare 32-bit), x86_64 (emulator/maszyny x86). Łączony „arm" (v7a+v8a) dawał +~7 MB
    // dla użytkowników arm64. Aktualizator dobiera właściwy plik po nazwie (…-arm64/…-armv7/…-x64), wg
    // SUPPORTED_ABIS urządzenia (GitHubUpdateChecker.selectApkForAbis) — nigdy nie wgra ABI spoza listy.
    flavorDimensions += "abi"
    productFlavors {
        create("arm64") {
            dimension = "abi"
            ndk { abiFilters += listOf("arm64-v8a") }
        }
        create("armv7") {
            dimension = "abi"
            ndk { abiFilters += listOf("armeabi-v7a") }
        }
        create("x64") {
            dimension = "abi"
            ndk { abiFilters += listOf("x86_64") }
        }
        // jeden wspólny APK „dla każdego” (największy): wszystkie ABI naraz — działa na każdym telefonie,
        // tablecie i emulatorze, bez wybierania pliku. Aktualizator traktuje go jak uniwersalny (brak tokenu
        // ABI w nazwie …-universal.apk), więc instalacja z niego zawsze dostanie pasującą aktualizację.
        create("universal") {
            dimension = "abi"
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        }
        // Wersja dla Google Play (AAB: `./gradlew :app:bundleGoogleRelease`). Wszystkie ABI — Play sam dzieli
        // pakiet na urządzenia. Kod tylko tej wersji leży w app/google (aktualizacje przez Google Play, bez
        // REQUEST_INSTALL_PACKAGES i bez samoaktualizacji); uzasadnienia dla recenzentów: docs/GOOGLE_PLAY_REVIEW.md.
        // Siedzi w wymiarze „abi", bo to po prostu kolejny pakiet „dla wszystkich ABI" — dzięki temu nazwy
        // i zadania wariantów GitHuba (arm64/armv7/x64/universal) zostają bez zmian.
        create("google") {
            dimension = "abi"
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
            buildConfigField("String", "UPDATE_REPOSITORY", "\"\"")
        }
    }

    // PODZIAŁ KODU NA TRZY KATALOGI (cały kod aplikacji jest w nich i tylko w nich):
    //   app/czesc_wspolna — wspólny dla obu wersji (main, debug, release, test, androidTest),
    //   app/github        — tylko wersja z GitHub Releases (warianty arm64/armv7/x64/universal): samoaktualizacja,
    //                       bezpośrednia prośba o wyłączenie optymalizacji baterii,
    //   app/google        — tylko wersja z Google Play (wariant google): aktualizacje przez Google Play.
    // Klasa pl.lewicowyt.notifier.distribution.Distribution istnieje w OBU katalogach wersji (ta sama nazwa
    // i API) — kod wspólny woła ją, a Gradle wkompilowuje właściwą implementację.
    fun com.android.build.api.dsl.AndroidSourceSet.zKatalogu(katalog: String, manifest: Boolean = true, kod: Boolean = true) {
        if (manifest) this.manifest.srcFile("$katalog/AndroidManifest.xml")
        if (kod) {
            kotlin.directories.add("$katalog/kotlin")
            res.directories.add("$katalog/res")
            assets.directories.add("$katalog/assets")
        }
    }
    sourceSets {
        getByName("main") {
            zKatalogu("czesc_wspolna/main")
            assets.directories.add(rootProject.file("LICENSES").path)
        }
        getByName("debug") { zKatalogu("czesc_wspolna/debug") }
        getByName("release") { zKatalogu("czesc_wspolna/release", manifest = false) }
        getByName("test") {
            kotlin.directories.add("czesc_wspolna/test/kotlin")
            resources.directories.add("czesc_wspolna/test/resources")
        }
        getByName("androidTest") { kotlin.directories.add("czesc_wspolna/androidTest/kotlin") }
        for (wersjaGithub in listOf("arm64", "armv7", "x64", "universal")) {
            getByName(wersjaGithub) { zKatalogu("github/main") }
            getByName("test${wersjaGithub.replaceFirstChar(Char::uppercase)}") {
                kotlin.directories.add("github/test/kotlin")
                resources.directories.add("github/test/resources")
            }
        }
        getByName("google") { zKatalogu("google/main") }
        getByName("testGoogle") { kotlin.directories.add("google/test/kotlin") }
    }

    externalNativeBuild {
        cmake {
            path = file("czesc_wspolna/main/cpp/CMakeLists.txt")
            version = "3.31.6"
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
        }
        debug {
            // DEBUG dokłada x86_64 do ABI flavora → build debug (także armDebug) działa na EMULATORZE
            // x86_64, bo natywny Tor (kmp-tor) musi być w ABI urządzenia; na emulatorze arm64 chodzi tylko
            // przez translację i Tor się nie uruchamia. Dzięki temu „Run" z Android Studio na emulatorze
            // zawsze wgrywa wersję z natywnym x86_64. RELEASE zostaje per-flavor (czysty, jeden ABI dla GitHuba).
            ndk { abiFilters += "x86_64" }
            buildConfigField("String", "LOCAL_TEST_DEFAULT_ENDPOINT", localTestServer.asBuildConfigString())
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

    androidResources {
        // O-4: dołączaj zasoby językowe tylko dla PL/EN. Biblioteki (AndroidX/Material) niosą teksty w ~80
        // językach, których apka i tak nie używa — to wycina je z resources.arsc (mniejszy APK, zero funkcji mniej).
        localeFilters += listOf("pl", "en")
    }

    // Q-01: geoip Tora (geoip.gz / geoip6.gz, ~4,5 MB) MUSI zostać w APK. kmp-tor (resource-noexec-tor)
    // przy każdym starcie bezwarunkowo wypakowuje go w TorConfigGenerator (noExecExtractGeoips → brak zasobu
    // = IOException), więc wykluczenie z O-2 sprawiało, że wbudowany Tor nigdy nie startował (cały .onion martwy).
    // NIE dodawać tu `packaging.resources.excludes` dla io/matthewnelson/kmp/tor/resource/geoip/*.

    // B-90: zdublowany blok `packaging { jniLibs { useLegacyPackaging = true } }` usunięty — to samo ustawia
    // blok niżej. Natywne .so są przechowywane SKOMPRESOWANE (mniejszy APK z GitHub Releases; dla AAB/Play
    // zwykle lepiej false).

    // LICENSES dołączane do assets w sourceSets (wyżej).

    packaging {
        // Bezpośrednio generowany APK zapisuje pliki DEX i biblioteki natywne
        // jako skompresowane wpisy ZIP (DEFLATE). Android musi je wtedy
        // wyodrębnić podczas instalacji, więc mniejszy APK nie musi oznaczać
        // mniejszego zużycia miejsca przez zainstalowaną aplikację.
        dex {
            useLegacyPackaging = true
        }
        jniLibs {
            useLegacyPackaging = true
            // preferencesDataStore działa w jednym procesie. Natywny licznik
            // DataStore jest potrzebny wyłącznie wariantowi wieloprocesowemu,
            // a jego prekompilowany plik nie ma stack canary.
            excludes += "**/libdatastore_shared_counter.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

// Wersja Google Play (wariant `google`) jest włączona od wydania stabilnego 1.10 (W-19): `./gradlew :app:bundleGoogleRelease`.

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    // Fragment >= 1.3.0 wymagany przez ActivityResult API (lint: InvalidFragmentVersionForActivityResult). Dotąd podbijał go
    // przechodnio jxl-coder; po jego usunięciu graf spadał do 1.1.0, więc przypinamy wersję jawnie.
    implementation("androidx.fragment:fragment:1.9.1")

    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    val lifecycleVersion = "2.11.1"
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:$lifecycleVersion")

    implementation("androidx.datastore:datastore-preferences:1.3.0")
    implementation("androidx.sqlite:sqlite-bundled:2.7.1")
    // jxl-coder usunięty: JXL obsługuje wyłącznie własny most NativeJxl (libjxl z limitami, w tym enkoder)
    implementation("com.github.luben:zstd-jni:1.6.0-1@aar")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:5.5.1")

    // Firebase Cloud Messaging — odbiór powiadomień o nowych filmach z serwera 1.9
    // (temat broadcast "feed"). Wersje spięte przez BoM.
    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-messaging")

    // WorkManager — trwała obsługa powiadomienia z serwera po odebraniu FCM
    // (przetrwa ubicie procesu; ponawia sprawdzenie playlisty co minutę do 15 razy).
    implementation("androidx.work:work-runtime-ktx:2.12.0")

    // Dźwięk (Opus) z serwerów społeczności: odtwarzanie natywne w tle (sesja multimediów, powiadomienie,
    // ekran blokady), pętla i prędkość do 3×. Opus dekoduje systemowy MediaCodec — bez bibliotek natywnych.
    val media3Version = "1.11.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")

    // UnifiedPush — otwarty push bez Google: serwer społeczności wypycha "ping" o zmianie,
    // apka dociąga świeży manifest. Dystrybutor (np. ntfy) dostarcza push do apki.
    implementation("org.unifiedpush.android:connector:3.3.6")

    // Wbudowany Tor — kmp-tor w wariancie NOEXEC: natywny `tor` (0.4.9.x) ładowany WEWNĄTRZ procesu przez
    // mały shim libtorjni.so (~13 KB, 16 KB-aligned), bez osobnego procesu i bez trwałej ekstrakcji wielkiej
    // biblioteki na dysk (Tor trzymany skompresowany, wczytywany do pamięci). Mniejszy ślad na dysku telefonu
    // i w APK niż info.guardianproject:tor-android (libtor.so ~9.3 MB/ABI rozpakowywane na /data). Maven Central.
    // Wariant bez `-gpl` — apka nie jest GPL.
    implementation("io.matthewnelson.kmp-tor:runtime:2.6.0")
    implementation("io.matthewnelson.kmp-tor:resource-noexec-tor:409.5.0")

    // Zależności tylko jednej wersji (app/github albo app/google):
    //  - GitHub: dekoder VCDIFF dla aktualizacji różnicowych z GitHub Releases,
    //  - Google Play: Play In-App Updates (aktualizacja z poziomu aplikacji przez Google Play).
    for (wersjaGithub in listOf("arm64", "armv7", "x64", "universal")) {
        add("${wersjaGithub}Implementation", "com.davidehrmann.vcdiff:vcdiff-core:0.2.0")
    }
    "googleImplementation"("com.google.android.play:app-update-ktx:2.1.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
