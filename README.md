# esp-cam-drive-mobile-app

Aplikacja na Androida (Kotlin / Compose) i iPhone'a (SwiftUI), która pobiera obraz
z ESP32-CAM, zapisuje zdjęcia i filmy na telefonie i wysyła pliki na Dysk Google.

**Zacznij tutaj:** [wgranie firmware, instalacja Androida, hotspot telefonu i GPS zdjęć](URUCHOMIENIE.md).

Android i iPhone mają opcjonalny zapis lokalizacji telefonu w EXIF nowych zdjęć JPEG
(ręcznych i cyklicznych) oraz pozycji początkowej w filmach MP4:
**Ustawienia → Lokalizacja zdjęć i filmów**. Potrzebna jest zgoda
na lokalizację; odczyty starsze niż 30 s są pomijane. Metadane trafiają do pliku
przed wysłaniem na Dysk. Wszystkie fragmenty jednej sesji nagrywania, również po
ponownym połączeniu z kamerą, dostają tę samą pozycję z chwili naciśnięcia „Nagrywaj”.
Brak świeżej pozycji przy starcie oznacza film bez GPS.

## Kamera

Repozytorium zawiera również [firmware ESPCamDrive](firmware/README.md) dla standardowej
ESP32-CAM AI Thinker z podstawką ESP32-CAM-MB. Wgrywasz go raz z komputera,
a sieć Wi-Fi konfigurujesz później bezpośrednio z Androida po USB OTG.
Telefon przekazuje dane Wi-Fi, płytka zapisuje je w pamięci i zwraca adres IP.
Aplikacja zapisuje identyfikator kamery i potrafi wyszukać ją w sieci po zmianie adresu.

Zwykły [CameraWebServer od Espressif](https://github.com/espressif/arduino-esp32/tree/master/libraries/ESP32/examples/Camera/CameraWebServer)
nadal działa po ręcznym wpisaniu IP, ale nie obsługuje konfiguracji USB ani naszego wykrywania kamer.
Telefon i kamera muszą mieć łączność w sieci lokalnej.

- Zdjęcie: `http://IP/capture`.
- Film: `http://IP:81/stream` (MJPEG).
- Film jest kodowany do MP4/H.264 na telefonie, bez dźwięku. Karta SD nie jest wymagana.
- Firmware nie zapisuje kopii filmu na ESP32.

## Android

W ustawieniach aplikacji jest sekcja **Konfiguracja kamery po USB**:

1. Podłącz ESP32-CAM-MB kablem danych do telefonu obsługującego USB Host/OTG.
2. Naciśnij „Wykryj płytkę USB”, następnie „Sieci Wi-Fi” i zaakceptuj dostęp do USB.
3. Wybierz sieć 2,4 GHz, wpisz hasło i naciśnij „Połącz kamerę z Wi-Fi”.
4. Po sukcesie adres kamery zapisuje się automatycznie. Możesz też użyć „Odczytaj adres”.
5. Przy zmianie IP użyj „Znajdź kamery w Wi-Fi”. Przy uruchomieniu aplikacja również
   szuka zapisanej kamery po jej identyfikatorze. Ręczne wpisywanie IP nadal jest dostępne.

Hasło nie jest zapisywane w ustawieniach telefonu. Firmware zapisuje dane dopiero
po udanym połączeniu; błędne hasło nie usuwa poprzedniej działającej sieci.
Po odłączeniu telefonu kamera nadal wymaga zasilania, np. zasilacza USB/powerbanku.
Konfiguracja USB nie służy do przesyłania filmu — obraz nadal idzie przez Wi-Fi.

Instalacja i konfiguracja Google: [android/setup.md](android/setup.md).
Projekt: `android/ESPCamDrive`; wymagane JDK 17/21 i Android SDK 35.

```sh
cd android/ESPCamDrive
./gradlew testDebugUnitTest assembleDebug lintDebug
./gradlew installDebug
```

Test kodera na podłączonym telefonie: `./gradlew connectedDebugAndroidTest`.
Sprawdza odtwarzalność MP4, czas filmu, orientację obrazu i przekazywanie
renderowania między wątkami. Testy JVM sprawdzają odbiór uszkodzonych i pociętych klatek MJPEG.

Nagrywanie działa niezależnie od ekranu aplikacji, z usługą pierwszoplanową
i blokadami CPU/Wi-Fi. Powiadomienie pozwala je zatrzymać. Zezwól na powiadomienia
i wyłącz ograniczenia baterii dla aplikacji na telefonach, które agresywnie usypiają procesy.

- Ten sam strumień zasila zapis oraz podgląd (podgląd do 25 FPS, maks. bok 800 px).
- Film jest dzielony na fragmenty po około 60 sekund. Ostatni fragment kończy się po „Zakończ”.
- Przełącznik „Wysyłaj fragmenty filmu na Dysk” pozwala wysyłać zakończone
  fragmenty podczas dalszego nagrywania. Wymaga skonfigurowanego logowania Google.
- Po przerwaniu połączenia odebrane klatki są finalizowane, a aplikacja ponawia
  połączenie z odstępem 2–15 s. Przerwa w łączności oznacza przerwę w materiale.
- Brak poprawnych klatek i błędy HTTP również uruchamiają ponowne łączenie.
  Błędy kodera i zapisu zatrzymują nagrywanie. Przed każdym fragmentem wymagane
  jest co najmniej 100 MB wolnego miejsca.
- Lista plików i status wysłania są przywracane po restarcie. „Ponów wysyłki”
  ponawia zapisane, niezakończone zlecenia do ich poprzednich folderów.
  Jednocześnie wysyłane są najwyżej dwa pliki. Kolejka nie jest zadaniem systemowym:
  po zatrzymaniu procesu trzeba otworzyć aplikację i nacisnąć „Ponów wysyłki”.
- Dotknięcie pliku otwiera go w zewnętrznej aplikacji. Ikona udostępniania pozwala
  wyeksportować plik z prywatnego katalogu aplikacji.

Gotowe pliki są w `Android/data/com.ola.espcamdrive/files/ESPCam`.
Pliki `.part` nie są pokazywane ani wysyłane: po zabiciu procesu lub zaniku zasilania
bieżący fragment może pozostać nieukończony; wcześniejsze fragmenty pozostają zapisane.
Zatrzymanie przy braku danych może potrwać około 5 s plus czas finalizacji MP4.

### Sprawdzenie na telefonie i kamerze

1. W trybie ręcznym, bez Google, zrób zdjęcie i nagraj ponad 2 minuty.
   Sprawdź podgląd, FPS, dwa pełne fragmenty i ostatni krótszy fragment.
2. Wygasz ekran i wróć do aplikacji. Zatrzymaj nagrywanie z powiadomienia.
   Odtwórz i udostępnij pliki.
3. Podczas nagrywania wyłącz kamerę, poczekaj na komunikat o ponawianiu i włącz ją
   ponownie z tym samym IP. Sprawdź odtwarzanie fragmentów sprzed i po przerwie.
4. Zatrzymaj nagrywanie podczas oczekiwania na kamerę. Sprawdź, że nie łączy się ponownie.
5. Włącz wysyłkę fragmentów, odłącz internet i sprawdź, że pliki pozostają lokalnie.
   Po przywróceniu internetu użyj „Ponów wysyłki”, także po ponownym uruchomieniu aplikacji.
6. Sprawdź zachowanie przy małej ilości miejsca oraz na docelowym modelu telefonu:
   kodeki sprzętowe i zarządzanie energią różnią się między urządzeniami.

## iPhone

Instalacja i pierwsze uruchomienie: [ios/setup.md](ios/setup.md). Projekt: `ios/ESPCamDrive` (SwiftUI, iOS 16+).

- **Konfiguracja Wi-Fi kamery po USB jest tylko na Androidzie.** iPhone nie obsługuje USB OTG
  dla płytki ESP32. Skonfiguruj sieć kamery raz z komputera (kroki w
  [firmware/README.md](firmware/README.md#konfiguracja-z-komputera-dla-iphonea)) albo z Androida,
  a potem wpisz IP ręcznie lub użyj wyszukiwania. Wyszukiwanie
  kamer w Wi-Fi („Znajdź kamery w Wi-Fi” i automatyczne odnalezienie po zmianie IP) działa tak samo;
  przy pierwszym uruchomieniu iOS zapyta o dostęp do sieci lokalnej.
- Film jest kodowany do MP4/H.264 przez AVFoundation. Plik jest finalizowany po zatrzymaniu
  nagrania lub po utracie strumienia. Po ponownym połączeniu aplikacja zapisuje nowy plik.
  Pozycja w MP4 jest zapisywana jako metadane lokalizacji (`udta/loci`), a w zdjęciach jako EXIF GPS.
- Nagrywanie i cykl działają po zgaszeniu ekranu dzięki lokalizacji w tle (zamiast usługi
  pierwszoplanowej): zezwól na lokalizację dla aplikacji i nie zamykaj jej z przełącznika aplikacji.
  Możesz też rozpocząć i zakończyć nagrywanie skrótem przypisanym do Przycisku czynności.
- MP4 można wysyłać ręcznie lub automatycznie przez Wi-Fi na Dysk projektu po skonfigurowaniu
  Apps Script. Automatyczna kolejka jest zapamiętywana i wznawiana przy otwartej aplikacji.
  Filmy pozostają na telefonie po wysyłce. Zdjęcia mają osobne logowanie do Google.
- Pliki są w **Pliki → ESP Cam Drive → ESPCam**. Pliki robocze (zaczynające się od kropki)
  nie są pokazywane ani wysyłane. Dotknięcie pliku otwiera podgląd, ikona udostępniania eksportuje go.
- Aplikacji iOS nie da się zbudować ani sprawdzić bez Xcode lub xtool: po zmianach
  sprawdź ją na telefonie według [instrukcji iOS](ios/setup.md#po-instalacji-kamera-i-pierwsze-uruchomienie).
