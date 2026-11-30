# Uruchomienie: ESP32-CAM, hotspot Androida i GPS zdjęć

Instrukcja dotyczy **ESP32-CAM AI Thinker z OV2640**, w podstawce **ESP32-CAM-MB**
z micro-USB. Firmware ma piny właśnie tego modelu. Jeżeli masz inną płytkę,
najpierw porównaj jej model i wyprowadzenia z `firmware/ESPCamDrive/ESPCamDrive.ino`.

## Jak to jest połączone

```text
ESP32-CAM → Wi-Fi 2,4 GHz → hotspot telefonu → aplikacja Android
                                                ├─ zdjęcia JPEG + GPS telefonu w EXIF
                                                ├─ film MP4 bez dźwięku + GPS początku nagrywania
                                                └─ Dysk Google przez internet telefonu
```

Telefon udostępnia Wi-Fi; ESP32 dołącza do hotspotu. Obecny firmware działa jako
klient (`WIFI_STA`) i nie tworzy własnej sieci. USB służy do pierwszego wgrania,
konfiguracji Wi-Fi i zasilania; zdjęcia i film są odbierane po Wi-Fi.
Karta microSD nie jest potrzebna. Pliki powstają na telefonie.

Firmware domyślnie obraca obraz o **180°** dla montażu kamery do góry nogami.
Dotyczy zdjęć, podglądu i filmów. Po zmianie firmware trzeba ponownie wgrać go na płytkę.
Przy zwykłym montażu ustaw `ROTATE_IMAGE_180 = false` w `ESPCamDrive.ino`.

Alternatywnie telefon i ESP32 mogą być połączone z tym samym routerem.
To dobry sposób sprawdzenia zestawu, jeśli hotspot danego telefonu ogranicza
dostęp aplikacji do podłączonych urządzeń. Łączność z własnym hotspotem i mDNS
trzeba sprawdzić na docelowym telefonie; firmware nie gwarantuje zachowania jego systemu.

## 1. Wgraj firmware na płytkę z komputera

1. Zainstaluj Arduino IDE. W preferencjach, w dodatkowych adresach menedżera płytek, dodaj:

   ```text
   https://espressif.github.io/arduino-esp32/package_esp32_index.json
   ```

2. W menedżerze płytek zainstaluj **esp32 by Espressif Systems 3.3.12**,
   wersję wskazaną w tym repozytorium.
3. Otwórz `firmware/ESPCamDrive/ESPCamDrive.ino`. Obok musi być `Credentials.h`.
   Hasła i nazwy Wi-Fi nie wpisujesz do kodu.
4. Wybierz płytkę **AI Thinker ESP32-CAM**, właściwy port szeregowy,
   flash **4 MB** i włączoną PSRAM, jeżeli profil udostępnia te opcje.
   Ustaw prędkość wgrywania **115200**.
5. Podłącz podstawkę MB do komputera **kablem danych** i kliknij **Wgraj**.
6. Jeśli zatrzymuje się na `Connecting`: przytrzymaj **IO0/BOOT**, naciśnij
   i zwolnij **RST**, rozpocznij wgrywanie i puść IO0 po połączeniu.
   W klasycznej wersji bez BOOT można połączyć GPIO0 z GND na czas resetu/wgrywania.
   Po wgraniu usuń to połączenie i naciśnij RST.
7. W monitorze portu przy **115200** powinna pojawić się linia `ESPCAM ...`
   z `"type":"ready"`. Bez konfiguracji Wi-Fi brak IP jest normalny.
8. Zamknij monitor portu, odłącz płytkę od komputera.

Brak portu: sprawdź kabel danych oraz sterownik konwertera USB–UART zastosowanego
w Twojej podstawce MB. Resetowanie przy starcie kamery/Wi-Fi zwykle wymaga sprawdzenia
zasilania i kabla. Zasilaj przez micro-USB podstawki; nie podawaj 5 V na GPIO.

Dokładniejszy opis i komendy Arduino CLI: [firmware/README.md](firmware/README.md).
Źródło instalacji pakietu: [Espressif](https://docs.espressif.com/projects/arduino-esp32/en/latest/installing.html).

## 2. Zainstaluj aplikację na Androidzie

Wymagany jest Android **8.0 lub nowszy**. Na komputerze potrzebujesz Android Studio,
Android SDK **35** i JDK **17 lub 21**. W Android Studio otwórz folder
`android/ESPCamDrive`, poczekaj na synchronizację Gradle i w SDK Managerze
zainstaluj platformę API 35 oraz Platform Tools. W ustawieniach Gradle wskaż JDK 17/21.

Najprościej zainstalować z Android Studio:

1. Na telefonie odblokuj opcje programisty (7 dotknięć numeru kompilacji).
2. Włącz debugowanie USB, podłącz telefon kablem danych i zaakceptuj klucz komputera.
3. Wybierz telefon jako urządzenie docelowe i uruchom moduł **app** przyciskiem Run.

Z terminala, przy ustawionej Javie i SDK:

```sh
cd android/ESPCamDrive
./gradlew testDebugUnitTest assembleDebug lintDebug
./gradlew installDebug
```

Na Windows użyj `gradlew.bat` zamiast `./gradlew`.
Jeśli Gradle nie znajduje SDK, skonfiguruj je w Android Studio lub ustaw `ANDROID_HOME`.
Jeśli nie znajduje Javy, ustaw `JAVA_HOME` na katalog JDK 17/21.

Można też skopiować na telefon plik:

```text
android/ESPCamDrive/app/build/outputs/apk/debug/app-debug.apk
```

Otwórz APK i zezwól na instalację z wybranej aplikacji. Do tej drogi nie trzeba
debugowania USB. Google Play ani konto Google nie są potrzebne do instalacji,
ręcznego robienia zdjęć i lokalnego nagrywania.

Pełna instrukcja dla Windows, Linux i macOS: [android/setup.md](android/setup.md).

## 3. Połącz kamerę z hotspotem telefonu

1. W ustawieniach Androida włącz **hotspot Wi-Fi**, wybierz pasmo **2,4 GHz**
   oraz zabezpieczenia **WPA2-Personal** (ewentualnie tryb zgodności).
   Nie wybieraj wyłącznie 5 GHz ani WPA3-only. Ustaw nazwę i hasło co najmniej 8 znaków.
   Dla wysyłki na Dysk włącz również transmisję danych komórkowych.
2. Wyłącz automatyczne wyłączanie hotspotu, jeśli telefon udostępnia tę opcję.
3. Podłącz ESP32-CAM-MB do telefonu przez **USB OTG z transmisją danych**.
   Na niektórych telefonach trzeba dodatkowo włączyć OTG w ustawieniach.
4. W ESP Cam Drive otwórz **⚙ → Konfiguracja kamery po USB → Wykryj płytkę USB**.
   Potwierdź systemowe pytanie o dostęp do USB.
5. Naciśnij **Sieci Wi-Fi** i wybierz hotspot. Jeśli nie widać go na liście,
   wpisz jego nazwę ręcznie. Wpisz hasło i wybierz **Połącz kamerę z Wi-Fi**.
6. Poczekaj do około 30 s. Aplikacja zapisuje adres IP i identyfikator kamery.
   Przycisk **Odczytaj adres** pozwala ponowić odczyt.
7. W przeglądarce tego telefonu sprawdź `http://IP_KAMERY/status` oraz
   `http://IP_KAMERY/capture`. Pierwszy powinien pokazać m.in.
   `camera_ready: true` i `server_ready: true`; drugi — zdjęcie.
8. Wróć do aplikacji, wybierz tryb **Ręczny**, naciśnij **Zdjęcie**, a potem
   **Nagrywaj** i **Zakończ**. Otwórz zapisane pliki.

Nie wpisuj na sztywno popularnego adresu hotspotu: potrzebny jest adres
**kamery**, odczytany po USB. Wyszukiwanie kamer przez Wi-Fi zależy od mDNS,
które na części hotspotów nie działa. Odczyt USB i ręczne IP pozwalają je ominąć.
Jeżeli `/capture` nie działa pomimo poprawnego IP, sprawdź ten sam zestaw
w zwykłej wspólnej sieci Wi-Fi, bez izolacji klientów.

USB możesz potem odłączyć, ale podłącz MB do **powerbanku/zasilacza USB**.
Nie pozostawiaj kamery bez zasilania. Przy ponownym włączeniu hotspotu o tej samej
nazwie i haśle kamera używa zapisanej konfiguracji. IP może się zmienić — wtedy
ponownie odczytaj je po USB albo użyj wykrywania w Wi-Fi.
Jeżeli zasilasz z telefonu, jego port musi wystarczyć do pracy kamery i Wi-Fi;
w razie resetów użyj odpowiedniego huba OTG z zasilaniem.

Podgląd strumienia `http://IP_KAMERY:81/stream` zamknij w przeglądarce przed
nagrywaniem w aplikacji — firmware obsługuje jeden klient strumienia naraz.

## 4. Dysk Google i zdjęcia cykliczne

W aktualnym kodzie **tryb cykliczny wymaga zalogowania do Google**, bo automatycznie
wysyła każde zdjęcie. Tryb ręczny pozwala sprawdzić kamerę bez Google.

W Google Cloud włącz Drive API, skonfiguruj ekran zgody i dodaj swoje konto
jako użytkownika testowego. Utwórz klienta OAuth typu Android dla pakietu
`com.ola.espcamdrive`, z SHA-1 klucza, którym podpisujesz APK:

```sh
cd android/ESPCamDrive
./gradlew signingReport
```

Wpisz otrzymany Client ID do `Config.googleClientID` w
`app/src/main/java/com/ola/espcamdrive/Config.kt`, przebuduj i zainstaluj aplikację.
Zaloguj się w jej ustawieniach i ustaw nazwę folderu na Dysku.

**Istotne ograniczenie obecnego logowania:** kod używa przeglądarki, PKCE i powrotu
przez własny schemat URI. Google domyślnie blokuje tę metodę dla nowych klientów Android.
Jeśli konfiguracja klienta udostępnia opcję **Custom URI scheme** w **Advanced Settings**,
trzeba ją włączyć. Jeżeli ta opcja jest niedostępna albo Google nadal odrzuca logowanie,
obecna integracja wymaga migracji do Google Identity Services / Authorization API.
Samo wpisanie Client ID nie gwarantuje działania wysyłki.
Nie traktuj Client ID typu iOS jako sprawdzonego zamiennika.
Źródło: [Google — ograniczenia Custom URI schemes](https://developers.googleblog.com/improving-user-safety-in-oauth-flows-through-new-oauth-custom-uri-scheme-restrictions/).

Na pierwszą próbę cyklu wyłącz **Usuń z telefonu po wysłaniu**, żeby zachować kopie.
Film zapisuje się we fragmentach około 60 s. Jego automatyczne wysyłanie wymaga
osobnego przełącznika. Zezwól na powiadomienia; na telefonach agresywnie usypiających
aplikacje ustaw brak ograniczeń baterii dla ESP Cam Drive.

## 5. GPS w zdjęciach i filmach — Android

W kodzie dodano opcję **⚙ → Lokalizacja zdjęć i filmów → Zapisuj GPS telefonu w zdjęciach i filmach**.
Jest domyślnie wyłączona. Włącz ją, udziel zgody **podczas używania aplikacji**,
wybierz **dokładną lokalizację** i włącz lokalizację w ustawieniach telefonu.
Na zewnątrz poczekaj na komunikat **Pozycja telefonu gotowa**.

- Lokalizacja pochodzi z telefonu i powinna odpowiadać miejscu kamery — trzymaj je blisko siebie.
- JPEG zawiera szerokość, długość, czas ustalenia pozycji UTC, deklarowaną dokładność
  oraz wysokość, jeśli dostawca lokalizacji ją podał.
- Pozycja jest pobierana z ostatniego odczytu na początku żądania zdjęcia.
  Odczyty starsze niż **30 s** są odrzucane. To przybliżenie miejsca wykonania zdjęcia,
  nie zsynchronizowany pomiar chwili ekspozycji na ESP32.
- Gdy nie ma zgody, świeżej pozycji lub lokalizacja jest wyłączona, zdjęcie zapisuje się
  **bez GPS**. Aplikacja pokazuje stan lokalizacji i wynik dla ostatniego zdjęcia.
- Metadane są dopisywane bez ponownej kompresji JPEG, przed udostępnieniem lub wysyłką.
  Wysyłka na Dysk zachowuje je w oryginalnym pliku. Inne aplikacje mogą usuwać EXIF przy eksporcie.
- Działa dla zdjęć ręcznych i cyklicznych. W cyklu lokalizację utrzymuje usługa
  pierwszoplanowa typu `location`; uruchom cykl z widocznej aplikacji, po włączeniu
  lokalizacji i udzieleniu zgody. Jeśli lokalizacja była wyłączona przy starcie cyklu,
  zatrzymaj go i uruchom ponownie po jej włączeniu, aby działała również po zgaszeniu ekranu.
- Film MP4 zapisuje szerokość i długość geograficzną z chwili naciśnięcia **Nagrywaj**.
  Odczyt jest wykonywany raz dla sesji; wszystkie minutowe fragmenty i fragmenty po
  ponownym połączeniu z kamerą otrzymują tę samą pozycję początkową. Przed startem
  poczekaj na świeżą pozycję. Jeśli jej wtedy nie ma, cała sesja jest bez GPS,
  nawet gdy telefon uzyska pozycję później. Stan pokazuje wiersz **GPS filmu**.
  Nie jest zapisywana trasa. Metadane MP4 zawierają współrzędne w formacie ISO 6709,
  dodawane przez [MediaMuxer.setLocation](https://developer.android.com/reference/android/media/MediaMuxer#setLocation(float,%20float)).
- Stare zdjęcia i filmy nie są uzupełniane. Na iPhonie funkcja działa tak samo (EXIF w zdjęciach,
  metadane lokalizacji `udta/loci` w MP4); zgodę na lokalizację dajesz w oknie systemowym przy włączaniu opcji.

Weryfikacja: zrób zdjęcie, wyeksportuj oryginalny JPEG i sprawdź szczegóły GPS
w programie czytającym EXIF. Jeśli masz ExifTool:

```sh
exiftool -gps:all -n IMG_*.jpg
```

Sprawdź też odmowę zgody, wyłączoną lokalizację, zdjęcie po ponad 30 s bez nowej pozycji,
plik pobrany z Dysku oraz cykl po wygaszeniu ekranu. Testy urządzeniowe:

```sh
cd android/ESPCamDrive
./gradlew connectedDebugAndroidTest
```

Nowy `PhotoMetadataTest` sprawdza odczyt współrzędnych z zapisanego JPEG,
zachowanie obrazu oraz odrzucanie starych i błędnych pozycji.
`Mp4EncoderTest` sprawdza również odczyt GPS z gotowego, odtwarzalnego MP4
oraz brak współrzędnych, gdy nie przekazano pozycji. Na telefonie sprawdź nagranie
ponad 2 minuty: po zmianie miejsca każdy fragment ma nadal pozycję początku sesji.
Nie zastępuje testu GPS/hotspotu/USB na fizycznym zestawie.

Dokumentacja: [EXIF](https://developer.android.com/reference/androidx/exifinterface/media/ExifInterface),
[zgody lokalizacji](https://developer.android.com/develop/sensors-and-location/location/permissions/runtime),
[usługa lokalizacji](https://developer.android.com/develop/background-work/services/fgs/service-types#location).
