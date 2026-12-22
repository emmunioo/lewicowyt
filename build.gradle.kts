plugins {
    id("com.android.application") version "9.5.3" apply false
    // Kotlin wbudowany w AGP 9 (bez wtyczki org.jetbrains.kotlin.android); wtyczka Compose w tej samej wersji co Kotlin
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    // Przetwarza app/google-services.json i wstrzykuje konfigurację Firebase
    // (FCM). Wymagane, by aplikacja odbierała powiadomienia z serwera 1.9.
    id("com.google.gms.google-services") version "4.6.0" apply false
}

// Wszystkie odtwarzalne wyniki Gradle zapisujemy poza katalogiem źródeł.
// Dzięki temu kompilacja nie zaśmieca projektu ani kopii przeznaczonej do Git.
val externalBuildRoot = layout.projectDirectory.dir("../KOMPILACJA")

layout.buildDirectory.set(externalBuildRoot.dir("root"))

subprojects {
    layout.buildDirectory.set(externalBuildRoot.dir(name))
}
