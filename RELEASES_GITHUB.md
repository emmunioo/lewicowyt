# Publikowanie aktualizacji przez GitHub Releases

Aplikacja sprawdza publiczne wydania repozytorium:

```text
https://github.com/emmunioo/lewicowyt
```

## Jak działa sprawdzanie aktualizacji

Aplikacja odpytuje listę maksymalnie 100 publicznych wydań:

```text
https://api.github.com/repos/emmunioo/lewicowyt/releases?per_page=100
```

Pomija szkice, używa porównania wersji zbliżonego do SemVer i obsługuje wersje
wstępne, np. `1.5-beta`, `1.6-beta` oraz `1.6-rc.1`. Dzięki temu wydanie beta
może wykryć kolejną betę, a później wydanie stabilne.

Automatyczna kontrola odbywa się razem ze sprawdzaniem YouTube, najwyżej raz na
2 godziny. Ręczny przycisk wykonuje jedno żądanie w ciągu 15 minut. Aplikacja
akceptuje tylko adresy HTTPS należące do skonfigurowanego repozytorium.

APK jest pobierane do prywatnego cache bez otwierania przeglądarki. Przed
uruchomieniem systemowego instalatora sprawdzane są:

- SHA-256, gdy GitHub udostępnia pole `digest`;
- `applicationId`;
- certyfikat podpisujący względem zainstalowanej aplikacji;
- zgodność `versionName` z tagiem;
- wyższy `versionCode`.

Uprawnienie `REQUEST_INSTALL_PACKAGES` pozwala wywołać instalator, ale nie
pozwala samodzielnie zatwierdzić instalacji. Zwykła aplikacja musi otrzymać
potwierdzenie użytkownika w systemowym oknie Androida.

## Opcjonalne aktualizacje różnicowe Xdelta3/VCDIFF

Od 1.7-beta wydanie może dodatkowo zawierać małą poprawkę różnicową. Pełny APK
pozostaje zawsze obowiązkowym i nadrzędnym artefaktem wydania. Aplikacja użyje
delty wyłącznie wtedy, gdy manifest, dokładna wersja oraz SHA-256 zainstalowanego
bazowego APK pasują, poprawka oszczędza co najmniej 20%, a wszystkie metadane
zasobów GitHub są spójne. W każdym innym przypadku bez komunikatu dla
użytkownika pobiera pełny APK.

Po rekonstrukcji aplikacja wymaga dokładnej sumy SHA-256 oficjalnego pełnego
APK, a następnie wykonuje istniejącą kontrolę pakietu, `versionName`,
`versionCode` i certyfikatu podpisującego. Manifest wydania nigdy nie zastępuje
tych kontroli. Pliki tymczasowe są przechowywane tylko w prywatnym cache.

Generator `Generate-Xdelta.ps1`/`Generate-Xdelta.bat`:

- przyjmuje wyłącznie dwa wcześniej zbudowane i podpisane APK;
- nie uruchamia Gradle i niczego nie podpisuje;
- pobiera przypięte Xdelta3 3.2.0 strumieniowo z limitem 1 MiB, maksymalnie
  pięcioma przekierowaniami HTTPS:443 i allowlistą `github.com` →
  `release-assets.githubusercontent.com`;
- sprawdza SHA-256 oficjalnego ZIP i rozpakowanego EXE przed uruchomieniem;
- sprawdza oba APK przez `apksigner` i `apkanalyzer`;
- świadomie tworzy prosty VCDIFF bez armor, Adler-32, secondary compression
  i application header; zaufanie opiera na SHA-256 source, patcha i dokładnego
  finalnego targetu, a nie na niekryptograficznym Adler-32;
- wykonuje rekonstrukcję kontrolną bit po bicie i ponowną walidację pakietu,
  `versionName`, `versionCode` oraz aktywnego certyfikatu;
- tworzy patch pod nazwą `.tmp`, a finalną nazwę nadaje dopiero po self-teście;
- zapisuje manifest UTF-8 do `.tmp`, zamyka go, ponownie parsuje i sprawdza
  wszystkie wymagane pola przed atomowym zastąpieniem finalnego JSON;
- po awarii usuwa pliki tymczasowe oraz zachowuje poprzedni poprawny manifest
  i poprzednie finalne delty.

Opcje `-a` i `-n` pozostają świadomym elementem formatu mobilnego. Armor Xdelta
używałby application header i BLAKE3, których mobilny dekoder nie potrzebuje,
ponieważ updater przed dekodowaniem sprawdza SHA-256 source i patcha, a po nim
wymaga dokładnego SHA-256 oficjalnego pełnego APK. `-P 0` dotyczy wyszukiwania
duplikatów podczas kompresji i nie jest przełącznikiem `VCD_TARGET`.

Generator delty 1.7 wymaga tego samego aktywnego certyfikatu OLD i NEW. Różny
signer powoduje bezpieczne przerwanie; legalna rotacja może zostać obsłużona
osobno w przyszłości.

Nie wolno generować publicznej delty z APK debug ani ze wstępnego APK do
analizy. Gdy finalny podpisany wariant nowego wydania jest gotowy, generator
należy uruchomić względem finalnego, publicznego APK wersji bazowej.

## Aktualizacja obowiązkowa i wycofanie wydania

**1.9-beta i nowsze:** aktualizacja jest obowiązkowa (trwałe powiadomienie, pobranie niezależnie od
przełącznika automatycznych aktualizacji) **tylko**, gdy opis wydania zawiera znacznik
`[security-mandatory]`. Usunięcie wydania z listy NIE jest już sygnałem wycofania. Nie wpisuj znacznika
do opisu, jeśli aktualizacja nie jest naprawdę obowiązkowa.

**1.8-beta i starsze (wciąż zainstalowane u użytkowników):** działa stary mechanizm — jeśli na liście
GitHub Releases nie ma wydania z APK odpowiadającego zainstalowanemu `versionName`, aplikacja uznaje
wersję za wycofaną i każe zaktualizować się do nowszej (albo najwyższej starszej). Dlatego:

- **nie usuwaj i nie zamieniaj w szkic wydania `v1.8-beta`** (ani starszych) w celu porządkowania listy —
  wszyscy użytkownicy tej wersji dostaliby trwałe „Wymagana aktualizacja bezpieczeństwa";
- aktualizator 1.8 wybiera **pierwszy alfabetycznie** plik `.apk` z wydania (nie zna ABI) — patrz
  zasady nazewnictwa w *Publikowanie wersji 1.9-beta*.

Wycofanie niebezpiecznej wersji w 1.9+: nie wskazuj dawnego APK z niższym `versionCode` (Android zablokuje
downgrade). Przywróć kod ostatniej bezpiecznej wersji, nadaj nowy `versionName` (np.
`1.9-security-rollback.1`) i wyższy `versionCode`, podpisz tym samym kluczem i opublikuj z tagiem
`v1.9-security-rollback.1` oraz znacznikiem `[security-mandatory]` w opisie.

## Pierwsze wysłanie kodu

Katalog nie zawiera jeszcze prawidłowo zainicjalizowanego repozytorium Git.
Przed pierwszym wysłaniem wykonaj w głównym folderze projektu:

```powershell
git init
git add .
git status
git commit -m "Wydanie 1.8-beta"
git branch -M main
git remote add origin https://github.com/emmunioo/lewicowyt.git
git push -u origin main
```

Przed `git commit` koniecznie przejrzyj wynik `git status`. W repozytorium nie
mogą znaleźć się:

- pliki `.jks` lub `.keystore`;
- hasła i pliki konfiguracji podpisu;
- `local.properties`;
- gotowe pliki APK/AAB;
- raporty awarii JVM, zrzuty pamięci i lokalne pliki IDE.

Odpowiednie wzorce są już zapisane w `.gitignore`.

## Konfiguracja repozytorium aktualizacji

W `gradle.properties` ustawiono:

```properties
UPDATE_REPOSITORY=emmunioo/lewicowyt
```

Repozytorium musi być publiczne, aby aplikacja mogła sprawdzać wydania bez
osadzania tokenu GitHub w APK.

## Klucz podpisu — decyzja przed pierwszym publicznym APK

Wszystkie publiczne aktualizacje muszą mieć:

- ten sam `applicationId`: `pl.lewicowyt.notifier`;
- coraz większy `versionCode`;
- ten sam certyfikat podpisujący.

Android odrzuci aktualizację podpisaną innym kluczem. Utrata klucza uniemożliwi
wydanie zwykłej aktualizacji, dlatego przechowuj plik i hasła w co najmniej dwóch
zaszyfrowanych kopiach offline.

Nazwa właściciela, miejscowość i inne pola wpisane podczas tworzenia klucza są
publicznie widoczne w certyfikacie każdego APK. Jeżeli nie chcesz publikować
danych osobowych, przed pierwszym publicznym wydaniem utwórz nowy klucz z
pseudonimem lub neutralnymi danymi projektu. Po publikacji nie zmieniaj już tego
klucza.

Tworzenie klucza:

```text
Build → Generate Signed App Bundle or APK → APK → Create new…
```

Pliku klucza nie przechowuj w katalogu projektu ani w chmurze razem z hasłem.
Przed pierwszym publicznym wydaniem utwórz nowe hasło offline i nie przekazuj
go w komunikatorze ani nikomu innemu. Zachowaj je w menedżerze haseł
oraz w osobnej, zaszyfrowanej kopii awaryjnej.

## Ustawienia bieżącego wydania

Plik `app/build.gradle.kts` powinien zawierać:

```kotlin
versionCode = 20
versionName = "1.9-beta"
```

Każda kolejna publikacja musi zwiększyć `versionCode`, nawet jeśli zmienia się
wyłącznie przyrostek wersji.

## Generowanie podpisanego APK w Android Studio

1. Wybierz `Build → Generate Signed App Bundle or APK`.
2. Zaznacz `APK`.
3. Wskaż właściwy plik klucza, alias i oba hasła.
4. Wybierz warianty `…Release` (`arm64Release`, `armv7Release`, `x64Release`, `universalRelease`).
   **Nigdy nie podpisuj kluczem produkcyjnym wariantu debug** — debug ma ten sam `applicationId` i
   `versionCode`, więc zainstalowałby się jako aktualizacja wersji publicznej, a `debuggable=true` daje
   przez `adb run-as` dostęp do prywatnych danych (klucze E2E, baza). Debug APK trzymaj poza folderami wydań.
5. Włącz podpis V2; V1 może pozostać włączony jako dodatkowa zgodność.
6. Zakończ kreator i zachowaj wskazaną ścieżkę do APK.

Standardowe artefakty Gradle trafiają do sąsiedniego katalogu
`../KOMPILACJA/app/outputs/`. Kreator podpisanego APK może zapisać końcowy plik
w dowolnym folderze wskazanym w polu `Destination Folder`.

Wszystkie cztery warianty naraz: w kreatorze w kroku wyboru wariantów zaznacz je jednocześnie
(`arm64Release`, `armv7Release`, `x64Release`, `universalRelease`) — kreator zbuduje i podpisze każdy
w jednym przebiegu. Do samych niepodpisanych artefaktów kontrolnych służy lokalna konfiguracja uruchomienia
„Wszystkie APK (release)" (`.idea/runConfigurations`, wybierz ją na liście obok przycisku ▶).

Projekt celowo nie przechowuje danych podpisu w Gradle ani GitHub Actions.
Wygenerowany przez CI wariant release jest niepodpisanym artefaktem kontrolnym,
nie plikiem przeznaczonym do publikacji.

## Kontrola APK przed publikacją

Najpierw upewnij się, że APK powstał **z bieżących źródeł** (data pliku nowsza niż ostatnie zmiany w
`app/czesc_wspolna` i `app/github`) i że w folderze, z którego wgrywasz, nie ma starszych buildów ani debug APK.

Dla każdego z czterech plików (narzędzia z Android SDK `build-tools/36.0.0`):

```powershell
aapt2 dump badging .\lewicowYT-1.9-beta-arm64.apk | Select-String "package|debuggable|native-code"
```

Oczekiwane: `pl.lewicowyt.notifier`, `versionCode='20'`, `versionName='1.9-beta'`, **brak**
`application-debuggable`.

```powershell
apksigner verify --verbose --print-certs .\lewicowYT-1.9-beta-arm64.apk
```

Oczekiwane: podpis v2 poprawny, certyfikat SHA-256
`2d242f3390a37913459085f86edf96484f2ccc3866e327325d2915c74a8e980a` (ten sam co 1.7-beta i 1.8-beta —
inny certyfikat = użytkownicy nie zaktualizują aplikacji bez odinstalowania).

```powershell
zipalign -c -P 16 -v 4 .\lewicowYT-1.9-beta-arm64.apk
```

Oczekiwane: `Verification successful` (wyrównanie 16 KB, wymagane przez Androida 15+).

```powershell
Get-FileHash -Algorithm SHA256 .\lewicowYT-1.9-beta-arm64.apk
```

Jeżeli przekazujesz APK do MobSF lub innego skanera, wybierz podpisany wariant
`release`. Raport, którego pierwsza strona podaje `app-debug.apk`, certyfikat
`Android Debug` albo `android:debuggable=true`, nie opisuje zabezpieczeń
publicznego wydania i będzie poprawnie zgłaszał narzędzia debugowania jako
problemy wysokiego poziomu.

## Publikowanie wersji 1.9-beta

1. Poczekaj, aż kontrole GitHub Actions zakończą się powodzeniem.
2. W repozytorium otwórz `Releases → Draft a new release`.
3. Utwórz tag `v1.9-beta` (`versionName` musi być równy tagowi bez `v`).
4. Zaznacz wydanie jako **pre-release**.
5. Dołącz cztery podpisane APK o dokładnie takich nazwach:

```text
lewicowYT-1.9-beta-all-universal.apk
lewicowYT-1.9-beta-arm64.apk
lewicowYT-1.9-beta-armv7.apk
lewicowYT-1.9-beta-x64.apk
```

   **Plik uniwersalny musi być pierwszy alfabetycznie** (stąd `all-`): aktualizator 1.8-beta bierze
   pierwszy `.apk` z wydania bez sprawdzania ABI, więc przy nazwie `…-universal.apk` dostałby
   `…-arm64.apk`, którego telefony 32-bitowe i x86_64 nie zainstalują. Nazwa nie może zawierać
   `arm64`, `aarch64`, `armv7`, `armeabi`, `x64` ani `x86` — aktualizator 1.9 uznaje wtedy plik za
   uniwersalny, a skrypt strony rozpoznaje go po końcówce `-universal.apk`.
6. Opcjonalnie dołącz aktualizacje różnicowe: każdy APK ma WŁASNY manifest
   `<nazwa APK bez .apk>-update.json` (np. `lewicowYT-1.9-beta-arm64-update.json`) i własną poprawkę
   xdelta. Wspólny `lewicowYT-update.json` (czytany przez 1.8-beta) może opisywać tylko plik uniwersalny —
   1.8 wymaga, by `target.apkName` był równy nazwie wybranego APK. Jeżeli poprawka nie daje co najmniej
   20% oszczędności albo generator zgłosi błąd, opublikuj wyłącznie pełne APK. Nie twórz ręcznie manifestu.
7. **Przed publikacją** sprawdź kolejność plików w szkicu — pierwszy wpis kończący się na `.apk` musi być
   plikiem uniwersalnym:

```powershell
gh api repos/emmunioo/lewicowyt/releases --jq '.[] | select(.tag_name=="v1.9-beta") | [.assets[].name]'
```

8. W opisie podaj SHA-256 czterech plików, najważniejsze zmiany i to, że 1.9 nie obsługuje już
   procesorów x86 32-bit. Bez `[security-mandatory]`, jeśli aktualizacja nie jest obowiązkowa.
9. Opublikuj wydanie. Zaktualizuj i wypchnij stronę `lewicowYT-pages` (linki, wersja, sumy).
10. Sprawdź ścieżkę 1.8 → 1.9: na emulatorze x86_64 zainstaluj `lewicowYT-1.8-beta.apk` →
    `Sprawdź aktualizacje` → ma się pobrać i zainstalować plik uniwersalny.

Historyczne artefakty starszych wersji i buildy sprzed ostatnich zmian w kodzie nie mogą być
źródłem SHA-256 ani raportów dla nowego APK 1.9-beta.

### Zakres zmian 1.8-beta (historyczne, już opublikowane)

Wydanie skupione głównie na wydajności, plus dwóch nowych twórców:

- filtrowanie i sortowanie Historii przeniesione poza wątek interfejsu
  (`flowOn(Dispatchers.Default)`) — płynniejsze przewijanie i wyszukiwanie
  twórców, szczególnie przy większej historii;
- migracja schematu bazy 25→26 (kolumna `description_availability` liczona
  raz przy zapisie, backfill w czystym SQL bez dekompresji): odświeżanie
  Historii nie dekompresuje już zbędnie pełnych opisów Zstd dla każdej
  pozycji przy każdym wywołaniu;
- pula materiałów trzymana w pamięci rośnie wraz z przewijaniem zamiast
  ładować od razu do 10 000 pozycji; Ulubione są zawsze wczytywane w całości
  niezależnie od tego okna;
- seedowanie bazy awatarów i pierwszy odczyt awatarów przeniesione poza
  wątek główny — mniejsze ryzyko ANR przy zimnym starcie, zwłaszcza przy
  migracji schematu 25→26;
- miniatury materiałów pobierane w rozmiarze dopasowanym do wyświetlanego
  kafelka zamiast w pełnej rozdzielczości źródła;
- nieco tańsza dla CPU i baterii konwersja obrazów w tle do formatu JXL, przy
  niemal niezmienionym rozmiarze pliku;
- `distinctUntilChanged` na strumieniu ustawień ogranicza zbędne przeliczenia
  stanu ekranu; kilka wzorców tekstowych używanych w wyszukiwarce jest teraz
  kompilowanych raz zamiast przy każdym wywołaniu;
- dodano dwóch nowych twórców: Koroluk i PROsiaczek;
- ikonka 🗓️ przy zaplanowanej transmisji kręci się teraz podczas pobierania
  opisu materiału w tle.

Pełny, techniczny opis wszystkich zmian: strona projektu
<https://emmunioo.github.io/lewicowyt> po publikacji wydania.

### Zakres zmian 1.7-beta (historyczne, już opublikowane)

Skrót: lokalna wyszukiwarka Historii oparta na FTS5, etapowe pobieranie i
oszczędny magazyn opisów materiałów (Zstd/UTF-8), ręczne wyszukiwanie
starszych materiałów przez „Znajdź starszy”, opcjonalne mniejsze aktualizacje
różnicowe Xdelta3/VCDIFF, prywatna wersja powiadomień na ekranie blokady oraz
kontrola linii następstwa certyfikatu aktualizacji. Pełny opis znajduje się na
stronie projektu <https://emmunioo.github.io/lewicowyt>.

### Zakres zmian 1.6.1-beta

- obsługa ReVanced i innych klientów YouTube;
- respektowanie domyślnej aplikacji ustawionej w Androidzie;
- możliwość wskazania dowolnej innej aplikacji;
- ulepszony wybór „Pytaj za każdym razem”, w tym dostęp do przeglądarki;
- skumulowany ekran zmian 1.6 i 1.6.1 dla aktualizacji bezpośrednio z 1.5.

Historyczny zweryfikowany artefakt bazowej wersji 1.5-beta:

- nazwa: `lewicowYT-1.5-beta.apk`;
- rozmiar: 13 161 454 bajty (12,55 MiB);
- SHA-256:
  `41bff61a26ddebf32f09064b4fa9e17a3b9a407b18c9d29316e98f3443995eac`;
- [VirusTotal](https://www.virustotal.com/gui/file/41bff61a26ddebf32f09064b4fa9e17a3b9a407b18c9d29316e98f3443995eac);
- [MobSF 1.5-beta](https://emmunioo.github.io/lewicowyt/lewicowYT-1.5-beta-MobSF.pdf):
  A, 69/100 (`LOW RISK`), 0 ustaleń wysokiego poziomu.

### Zakres zmian 1.6-beta (historyczne, już opublikowane)

Skrót: bezpieczne przekierowania GitHub Release Assets, czytelniejszy ekran
aktualizacji, lokalne Ulubione, wysoki kontrast i pełny audyt dostępności,
migracja na AndroidX SQLite Bundled, automatyczna pierwsza synchronizacja z
kolejką alarmów/WakeLock/watchdog i wstrzymaniem sieci w trybie Nie
przeszkadzać, trwała kopia awaryjna koloru akcentu, jedno wspólne ustawienie
otwierania linków YouTube, kopiowanie URL długim przytrzymaniem oraz
rozszerzona prywatna diagnostyka. **1.6-beta tylko potwierdza dostępność FTS5
w silniku bazy — produkcyjna wyszukiwarka, indeks i magazyn opisów Zstd BLOB
zostały dopiero wprowadzone w 1.7-beta.** Pełny opis znajduje się na stronie
projektu <https://emmunioo.github.io/lewicowyt>.

### Zakres zmian bazowej wersji 1.5-beta (historyczne, już opublikowane)

Skrót: osobne ustawienia historii/powiadomień per typ materiału i twórca,
RSS-first z pięcioma równoległymi kanałami i etapami 14-dniowymi, poprawiona
klasyfikacja i daty zgodne między Data API a YouTube Web, powiadomienia bez
API przez różnicę identyfikatorów RSS, współdzielone miniatury po SHA-256,
dołączone awatary JXL oraz rozszerzone zabezpieczenia i migracje bazy. Pełny
opis znajduje się na stronie projektu <https://emmunioo.github.io/lewicowyt>.

Android nie pozwala zwykłej aplikacji zatwierdzić instalacji bez działania
użytkownika. „Automatyczna aktualizacja” oznacza automatyczne wykrycie,
pobranie i sprawdzenie APK; końcową instalację zatwierdza użytkownik.

## Kolejne wydania

Przykładowa kolejność:

```text
1.5-beta
1.6-beta
1.6-rc.1
1.6
```

Dla każdego wydania zwiększ `versionCode`, podpisz APK tym samym kluczem i użyj
tagu odpowiadającego `versionName`.
