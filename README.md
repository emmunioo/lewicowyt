# lewicowYT 1.10

Natywna aplikacja dla Androida do lokalnego obserwowania wybranych kanałów
YouTube. Porządkuje filmy, Shorty i transmisje, zachowuje historię oraz informuje
o nowych publikacjach bez konta w aplikacji.

Nowe materiały wykrywa lekki serwer domyślny (`default.lewyt`), dostępny wyłącznie
jako usługa ukryta sieci Tor. Zamiast cyklicznie odpytywać YouTube w tle, aplikacja
odbiera przez wbudowany Tor jedną, podpisaną wiadomość o nowym filmie — tę samą dla
wszystkich użytkowników. Wiadomość niesie identyfikator kanału i filmu; telefon sam
uzupełnia brakujące dane i decyduje, czy i co pokazać, na podstawie wybranych twórców
i rodzajów materiałów. Historia, Ulubione, wyszukiwarka i ustawienia pozostają w
całości lokalne.

Oprócz serwera domyślnego można dodać własne serwery społeczności (HTTPS, sieć
lokalna albo usługa ukryta `.onion`), które publikują wpisy, obrazy, dźwięk i filmy.
Serwer dodaje się po adresie albo po nazwie z rejestru `.lewyt`; połączenia z
serwerami idą domyślnie przez wbudowany Tor.

> lewicowYT jest niezależnym, nieoficjalnym projektem. Nie jest produktem ani
> oficjalnym klientem Google lub YouTube i nie jest przez nie wspierany.

## Możliwości

### Twórcy i ustawienia materiałów

- wybór obserwowanych twórców i lokalne wyszukiwanie na liście;
- osobne ustawienia Historii i powiadomień dla Filmów, Streamów oraz Shortów,
  globalnie i dla konkretnego twórcy;
- wyłączenie Historii danego typu wyłącza jego powiadomienia i zbędne
  pobieranie danych;
- kliknięcie kafelka rozwija ustawienia twórcy, checkbox zmienia obserwowanie,
  a długie przytrzymanie otwiera właściwy kanał;
- obsługa twórców posiadających kilka kanałów oraz playlist.

### Historia i Ulubione

- historia z zakresu 7, 14, 21, 30 albo 60 dni;
- oddzielne filtry Filmów, Streamów, Shortów i Ulubionych;
- inteligentne lokalne wyszukiwanie FTS5 po tytule, twórcy i pobranym opisie:
  rozpoznaje polskie znaki i częste odmiany, toleruje drobne literówki, pomija
  nieistotne spójniki, stopniowo rozszerza zapytanie i waży tytuł wyżej niż
  twórcę oraz opis — bez wysyłania zapytania użytkownika do sieci;
- etapowe pobieranie opisów przez `snippet.description` YouTube Data API, gdy
  aktywny jest klucz użytkownika, z automatycznym fallbackiem YouTube Web;
- stan zaplanowanej transmisji wygasa po nadejściu jej terminu, a niezależne
  znaczniki 🗓️ i 📓 mogą jednocześnie pokazać planowanie oraz pobrany opis;
- ręczne wyszukiwanie starszych materiałów obserwowanego twórcy przez YouTube
  Web, z obowiązkowym ponownym potwierdzeniem kanału i danych przed dodaniem;
- automatyczne doczytywanie podczas przewijania;
- etapowe pobieranie po 14 dni w kolejności Filmy → Shorty → Streamy;
- do pięciu kanałów historii sprawdzanych równolegle;
- zachowanie częściowych wyników i możliwość ponowienia po błędzie;
- gwiazdka Ulubionych chroni materiał i współdzieloną miniaturę przed
  automatycznym usunięciem;
- zwykłe kliknięcie otwiera materiał, a długie przytrzymanie kopiuje jego
  link do schowka;
- odznaczony twórca znika z widoku natychmiast, ale jego cache może zostać
  zachowany przez 7 dni.

### Powiadomienia i działanie w tle

- powiadomienia o nowych materiałach dostarcza serwer domyślny: wykrywa nowe
  publikacje na publicznych kanałach i ogłasza je we wspólnym kanale — jedna
  wiadomość podpisana kluczem serwera (Ed25519) dla wszystkich; aplikacja odbiera
  ją przez Tor od pośrednika `.onion` i sprawdza podpis. Serwer nie dostaje od
  telefonu adresu dostarczania ani klucza;
- serwery społeczności, które nie mają wspólnego kanału, wysyłają budziki przez
  UnifiedPush, szyfrowane między serwerem a telefonem;
- odbiorem zajmuje się wbudowany odbiornik (tryb natychmiastowy z usługą
  pierwszoplanową albo oszczędne odpytywanie co około 15 minut), który łączy się
  przez Tor;
- zewnętrzna aplikacja-dystrybutor UnifiedPush (np. ntfy) i awaryjny Firebase
  Cloud Messaging omijają Tora, dlatego są dostępne dopiero po świadomym włączeniu
  trybu „Nieprywatny Tor” (domyślnie wyłączony); FCM dotyczy tylko serwerów
  społeczności, które same go deklarują — serwer domyślny nie wysyła niczego
  przez Google;
- telefon filtruje powiadomienia lokalnie: sprawdza, czy dany twórca jest
  obserwowany i czy jego rodzaj materiału ma się pokazać;
- po odebraniu powiadomienia aplikacja pobiera miniaturę i brakujące dane, po
  czym dopisuje materiał do sekcji Powiadomienia i Historii;
- twórcy oparci na playliście są potwierdzani po stronie telefonu: aplikacja
  sprawdza, czy film należy do właściwej playlisty, zanim pokaże powiadomienie;
- do trzech nowych materiałów otrzymuje osobne powiadomienia; większa paczka
  tworzy jedno powiadomienie zbiorcze;
- zanonimizowana publiczna wersja powiadomienia nie ujawnia tytułu, twórcy ani
  miniatury na ekranie blokady;
- „Oszczędny Tor” (domyślnie włączony) zmniejsza ruch maskujący na połączeniu z
  węzłem wejściowym Tora (`ReducedConnectionPadding` — opcja, którą dokumentacja Tora
  przewiduje dla telefonów), więc stałe połączenie rzadziej budzi radio; padding
  ukrywający obwody `.onion` zostaje włączony;
- Ustawienia → Powiadomienia → „Niezawodne powiadomienia na tym telefonie” pokazuje
  stan optymalizacji baterii i wskazówki dla producenta (Samsung: listy uśpionych
  aplikacji; Xiaomi/Redmi/POCO: autostart; pozostali: „Bez ograniczeń” i
  dontkillmyapp.com). Wersja z GitHuba prosi o wyłączenie optymalizacji baterii
  jednym systemowym oknem, wersja z Google Play prowadzi do ustawień aplikacji.

Historię odświeżasz przy otwarciu aplikacji oraz ręcznie. Te odświeżenia nadal
korzystają z YouTube RSS, Web i opcjonalnego Data API, ale nie generują już
powiadomień systemowych — te dostarcza serwer.

### Serwery społeczności

- serwer dodaje użytkownik, podając jego adres; treści z takich serwerów są
  traktowane jako niezaufane;
- zwykły HTTP jest dozwolony tylko dla adresów sieci lokalnej i `.onion`;
  pozostałe serwery wymagają HTTPS;
- serwery `.onion` są obsługiwane w całości przez wbudowany Tor; serwery w zwykłym
  internecie także — manifest, treści, obrazy, dźwięk, rejestracja powiadomień i
  ich odbiór — dopóki użytkownik nie wyłączy opcji „Serwery społeczności przez
  Tor”. Gdy Tor nie jest gotowy, aplikacja czeka i nie łączy się bezpośrednio.
  Serwery w sieci lokalnej są zawsze odpytywane bezpośrednio;
- serwer można dodać po nazwie `nazwa.lewyt`. Nazwy pochodzą z publicznego rejestru
  podpisanego kluczem Ed25519; aplikacja pobiera go wyłącznie przez Tor, sprawdza
  podpis i wersję, a raz na dobę sprawdza, czy nazwa nie wskazuje nowego adresu —
  wtedy proponuje przeniesienie serwera (serwer domyślny przenosi się sam przy
  następnym uruchomieniu);
- powiadomienia serwerów społeczności są szyfrowane między serwerem a telefonem.

### Źródła danych

1. YouTube RSS szybko dostarcza zwykle około 15 najnowszych wpisów.
2. Opcjonalne YouTube Data API v3 przyspiesza dłuższą historię i dostarcza
   wiarygodne informacje o transmisjach.
3. Bez API aplikacja uzupełnia historię z ograniczonych odpowiedzi tekstowych
   YouTube Web, bez WebView, CSS, logo i obrazów strony.

Klucz API jest opcjonalny, sprawdzany przed zapisem i przechowywany z użyciem
Android Keystore. Nie trafia do logów ani interfejsowego stanu zapisywanego przez
Compose.

### Otwieranie linków

Jedno wspólne ustawienie dotyczy filmów, Shortów, streamów i kanałów:

- domyślna aplikacja systemowa;
- pytaj za każdym razem;
- oficjalny YouTube;
- ReVanced lub inny klient YouTube;
- NewPipe;
- przeglądarka;
- dowolna inna aplikacja wybrana z programów widocznych w launcherze Androida.

Brak wybranej aplikacji powoduje bezpieczny fallback do systemowego `ACTION_VIEW`.
Integracja z ReVanced, podobnymi klientami oraz NewPipe nie używa ich SDK ani
API i nie wymaga instalowania żadnej z tych aplikacji. Tryb systemowy respektuje
aplikację domyślną wybraną w ustawieniach Androida.
Opcja dowolnej aplikacji przekazuje jej standardowy URL jawnie; program, który
nie obsługuje takich adresów, może odmówić ich otwarcia, ale nie powoduje to
awarii lewicowYT.

### Wygląd i dostępność

- motyw systemowy, jasny i ciemny;
- dowolny kolor akcentu z dodatkową kopią awaryjną ustawienia;
- opcjonalny tryb wysokiego kontrastu;
- opisy i stany dla TalkBack, większe cele dotykowe oraz układ odporny na
  powiększony tekst;
- oddzielne akcje dostępności dla kafelka materiału i gwiazdki Ulubionych.

## Obrazy i pamięć

- miniatury Historii i Powiadomień korzystają ze wspólnego cache;
- SHA-256 zapobiega wielokrotnemu zapisaniu identycznego obrazu;
- po poprawnej konwersji cache może używać JXL quality 69, z wysiłkiem
  kompresji o jeden stopień poniżej maksimum biblioteki dla oszczędności
  CPU i baterii przy niemal niezmienionym rozmiarze pliku;
- miniatury materiałów pobierane są w rozmiarze dopasowanym do wyświetlanego
  kafelka zamiast w pełnej rozdzielczości źródła;
- systemowe powiadomienia zachowują format bitmapowy obsługiwany przez Androida;
- awatary 176×176 są dołączone do APK i najwyżej raz w tygodniu sprawdzane
  pod kątem zmiany;
- zwykła historia jest czyszczona po 60 dniach, a wpisy sekcji Powiadomienia po
  14 dniach; Ulubione są chronione.

## Prywatność i bezpieczeństwo

- brak konta aplikacji i telemetrii; obserwowani twórcy, historia i ustawienia
  pozostają lokalnie;
- serwer domyślny jest dostępny tylko przez Tor, więc nie widzi adresu IP telefonu;
  telefon niczego u niego nie rejestruje i nie przekazuje listy obserwowanych
  twórców ani ustawień. Do czasu akceptacji regulaminu aplikacji nie łączy się z
  nim wcale;
- dodany serwer społeczności domyślnie również nie widzi adresu IP telefonu (ruch
  przez wbudowany Tor). Zobaczy go, gdy użytkownik wyłączy opcję „Serwery
  społeczności przez Tor” albo gdy jest to serwer w sieci lokalnej;
- zewnętrzny dystrybutor UnifiedPush i Firebase Cloud Messaging są domyślnie
  wyłączone i wymagają trybu „Nieprywatny Tor”; aplikacja nie tworzy tokenu FCM,
  dopóki użytkownik nie włączy awaryjnego push przez Google;
- poza Torem, z prawdziwego adresu IP, aplikacja łączy się z YouTube (historia,
  miniatury, dane filmu po otrzymaniu powiadomienia), z GitHubem (sprawdzanie i
  pobieranie aktualizacji), z szyfrowanym DNS oraz, po otwarciu okna „świeczki”,
  z jedną stroną wyświetlaną w WebView;
- HTTPS oraz opcjonalny fallback DoH AdGuard, jeżeli Android nie ma własnego
  aktywnego Prywatnego DNS;
- brak dostępu do lokalizacji, kontaktów, mikrofonu i kamery;
- baza jest otwierana przez dołączony AndroidX SQLite; FTS5 indeksuje osobną
  reprezentację tekstową, a pełne opisy są przechowywane jako Zstd level 5 lub
  UTF-8, jeżeli kompresja nie daje oszczędności;
- prywatna diagnostyka jest domyślnie wyłączona, nie zapisuje sekretów,
  nagłówków autoryzacji ani pełnych odpowiedzi sieciowych.

Komponenty zewnętrzne: [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Zgłaszanie podatności:
[.github/SECURITY.md](.github/SECURITY.md).

## Aktualizacje

Wersja z Google Play aktualizuje się wyłącznie przez Google Play (Play In-App
Updates): w Ustawieniach można sprawdzić i pobrać aktualizację w tle, a wydanie
oznaczone w Google Play wysokim priorytetem (4–5) instaluje się od razu po
otwarciu aplikacji. Poniższy opis dotyczy wersji z GitHuba.

Aplikacja sprawdza publiczne GitHub Releases przy starcie, po odświeżeniu Historii
i przy powrocie na ekran, nie częściej niż raz na 2 godziny. Wersja stabilna
pomija wydania oznaczone jako wstępne. APK jest pobierany do prywatnego cache aplikacji. Obsługa
przekierowań GitHuba ma limit kroków i allowlistę hostów HTTPS. Przed otwarciem
systemowego instalatora aplikacja sprawdza dostępny SHA-256, limit rozmiaru,
`applicationId`, wersję i zgodność certyfikatu. Android zawsze wymaga końcowego
potwierdzenia instalacji.

Wydanie może opcjonalnie udostępniać mniejszą aktualizację Xdelta3/VCDIFF.
Aplikacja używa jej tylko dla dokładnie zgodnego bazowego APK i oszczędności co
najmniej 20%. Odtworzony plik musi mieć identyczny SHA-256 jak oficjalny pełny
APK i przechodzi te same kontrole pakietu, wersji oraz podpisu. Każdy brak,
błąd lub anulowanie delty powoduje cichy powrót do pełnego APK; pełny APK zawsze
pozostaje dostępny w GitHub Release. Generator wydania pobiera przypięte
Xdelta3 z limitem rozmiaru i kontrolowanymi przekierowaniami, weryfikuje SHA-256
ZIP oraz EXE, wykonuje rekonstrukcję kontrolną, a patch i ponownie sparsowany
manifest publikuje z plików tymczasowych dopiero po pełnej walidacji.

## Wymagania

- Android 8.0 lub nowszy (API 26+);
- połączenie z internetem;
- zgoda na powiadomienia na Androidzie 13+;
- opcjonalnie darmowy klucz YouTube Data API v3.

## Budowanie

Projekt można otworzyć bezpośrednio w Android Studio. Do kompilacji służy
Gradle Wrapper dołączony do repozytorium.

Cały kod aplikacji jest w trzech katalogach modułu `app`:

- `app/czesc_wspolna` — wspólny dla obu wersji (kod, zasoby, kod natywny, testy);
- `app/github` — tylko wydania z GitHub Releases (warianty `arm64`, `armv7`, `x64`,
  `universal`): samoaktualizacja i bezpośrednia prośba o wyłączenie optymalizacji baterii;
- `app/google` — tylko wersja z Google Play (wariant `google`, `:app:bundleGoogleRelease`):
  aktualizacje przez Google Play.

Kod wspólny korzysta z obu wersji wyłącznie przez klasę
`pl.lewicowyt.notifier.distribution.Distribution`, która istnieje w `app/github` i
`app/google` z tym samym API. Test `PushParityTest` pilnuje, żeby kod powiadomień
był identyczny w obu wersjach.

Przygotowanie awatarów przed wydaniem uruchamia wyłącznie przypięte pliki
`cjxl.exe` i `yt-dlp.exe` o oczekiwanych sumach SHA-256. Ręczny ZIP źródeł
należy tworzyć skryptem `tools/New-SourceArchive.ps1` albo użyć automatycznego
archiwum taga GitHuba; nie należy pakować całego katalogu roboczego.

Własna wersja: plik `app/google-services.json` (konfiguracja Firebase, wymagana przez wtyczkę Google Services)
nie jest publikowany. Skopiuj `app/google-services.json.example` jako `app/google-services.json` — wystarczy do
kompilacji — albo wstaw własną konfigurację z konsoli Firebase, jeśli chcesz mieć działające powiadomienia FCM.

```powershell
.\gradlew.bat :app:assembleDebug
```

Podpisane wydanie przygotuj w Android Studio przez:

`Build → Generate Signed App Bundle or APK → APK → release`

Jako folder docelowy kreatora wskaż katalog poza `app/` (np. `../KOMPILACJA/podpisane`) —
domyślny `app/<wariant>/release` miesza wyniki budowania z kodem (`app/google`).

Nie publikuj pliku keystore, haseł, `local.properties`, prywatnych logów ani
debugowego APK.

## Licencja

Kod projektu jest udostępniany na warunkach
[Anti-Capitalist Software License 1.4](LICENSE). Licencje bibliotek i pozostałe
noty znajdują się w [LICENSES](LICENSES) oraz
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
