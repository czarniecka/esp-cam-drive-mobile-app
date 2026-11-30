# ESPCamDrive — ESP32-CAM + ESP32-CAM-MB

Firmware dla standardowej płytki **ESP32-CAM AI Thinker z OV2640 i PSRAM**,
osadzonej w podstawce **ESP32-CAM-MB z micro-USB**. MB jest konwerterem
USB–UART i podstawką zasilającą; konfiguracja kamery dotyczy górnej płytki AI Thinker.
Inne modele kamer/ESP32 mają inne połączenia pinów i wymagają dostosowania firmware'u.

## Pierwsze wgranie z komputera

1. W Arduino IDE dodaj adres menedżera płytek:
   `https://espressif.github.io/arduino-esp32/package_esp32_index.json`.
2. Zainstaluj **esp32 by Espressif Systems 3.3.12** w menedżerze płytek.
3. Otwórz `ESPCamDrive/ESPCamDrive.ino` z tego katalogu. Plik `Credentials.h`
   musi pozostać w tym samym folderze. Nie wpisujesz SSID ani hasła do kodu.
4. Wybierz **Narzędzia → Płytka → esp32 → AI Thinker ESP32-CAM** i port podstawki.
   Profil powinien mieć PSRAM włączone i 4 MB pamięci flash. Prędkość wgrywania
   115200 jest dobrym ustawieniem, jeśli wyższa nie działa.
5. Podłącz micro-USB podstawki do komputera kablem danych i kliknij „Wgraj”.
6. Jeżeli IDE zatrzymuje się na „Connecting”, podstawka może wymagać ręcznego
   wejścia w bootloader: przytrzymaj przycisk **IO0/BOOT**, naciśnij i zwolnij
   **RST**, rozpocznij wgrywanie i zwolnij IO0 po nawiązaniu połączenia.
   Niektóre wersje MB robią to automatycznie. Dla wersji bez przycisku IO0,
   tylko na tej klasycznej płytce, jego odpowiednikiem jest zwarcie **GPIO0 do GND**
   na czas resetu/wgrywania; po wgraniu usuń zwarcie.
7. Po wgraniu zresetuj płytkę w normalnym trybie (IO0 nie może pozostawać na GND).
   Monitor portu szeregowego 115200 pokaże linię `ESPCAM ...` z typem `ready`.
8. Zamknij monitor portu szeregowego przed korzystaniem z USB w innej aplikacji.

Nie podawaj 5 V na GPIO. Używaj micro-USB podstawki do zasilania i danych.
Kompilacja nie wymaga dodatkowych bibliotek Arduino — używa bibliotek z pakietu ESP32.

## Konfiguracja z Androida

1. Zainstaluj aktualną aplikację ESP Cam Drive z tego repozytorium.
2. Podłącz micro-USB podstawki do telefonu przez kabel/przejściówkę **USB OTG z transmisją danych**.
   Telefon musi obsługiwać USB Host, a na niektórych modelach trzeba włączyć OTG w ustawieniach.
3. W ustawieniach aplikacji wybierz **Wykryj płytkę USB → Sieci Wi-Fi**.
   Potwierdź systemowy komunikat o dostępie do USB. Jeśli podłączono kilka
   urządzeń szeregowych, wybierz właściwe urządzenie z listy.
4. Wybierz sieć **2,4 GHz**, wpisz hasło i wybierz **Połącz kamerę z Wi-Fi**.
   Nazwę sieci ukrytej można wpisać ręcznie. Sieć bez hasła wymaga zaznaczenia „Sieć otwarta”.
   Obsługiwane są sieci osobiste z hasłem/PSK i sieci otwarte; logowanie przez stronę
   WWW i WPA-Enterprise nie są obsługiwane.
5. Poczekaj około 30 sekund. Aplikacja zapisze IP i identyfikator kamery.
   „Odczytaj adres” pozwala pobrać adres kamery już skonfigurowanej.
6. Telefon i kamera muszą mieć łączność w tej samej sieci lokalnej (bez izolacji klientów).
   Google ani internet nie są potrzebne do lokalnego nagrywania.
7. Możesz odłączyć USB od telefonu, ale kamera potrzebuje wtedy innego zasilania,
   np. powerbanku podłączonego do micro-USB. Po restarcie sama wraca do zapisanej sieci.

Hasło pozostaje w pamięci roboczej aplikacji do zakończenia operacji/zamknięcia
ustawień. Nie jest zapisywane w preferencjach telefonu ani wysyłane do chmury.
Dane w pamięci NVS płytki są aktualizowane po udanym połączeniu, w jednym wpisie.
Przy błędnym haśle firmware próbuje wrócić do poprzedniej działającej sieci.
Zamknięcie ustawień anuluje oczekiwanie telefonu, ale wcześniej rozpoczęta próba
połączenia na płytce może jeszcze się zakończyć — użyj wtedy „Odczytaj adres”.

Jeżeli płytka się resetuje po uruchomieniu kamery/Wi-Fi, sprawdź kabel i zasilanie.
Może być potrzebny zasilany hub OTG. Sam port USB w telefonie nie zawsze wystarcza.
Gdy stan Wi-Fi jest poprawny, ale `camera_ready` jest fałszywe, sprawdź taśmę OV2640,
model płytki i zasilanie. Tryb BOOT nie uruchamia serwera ani konfiguracji Wi-Fi.

## Konfiguracja z komputera (dla iPhone'a)

iPhone nie obsługuje USB OTG dla płytki, więc Wi-Fi kamery ustawiasz raz z komputera
(Windows, macOS, Linux). Wysyłasz do płytki ten sam komunikat `wifi_config`, który na
Androidzie wysyła aplikacja. Płytka musi mieć wgrany firmware ESPCamDrive
(sekcja „Pierwsze wgranie z komputera”).

1. Podłącz micro-USB podstawki do komputera kablem danych.
2. Otwórz **Monitor portu szeregowego** w Arduino IDE (Narzędzia → Port: wybierz port
   płytki; ikona lupy w prawym górnym rogu). Ustaw na dole okna:
   - prędkość **115200 baud**,
   - zakończenie linii **Nowa linia** (New Line), nie „Both NL & CR”.
3. Po otwarciu monitora płytka może się zrestartować. Poczekaj, aż pojawi się linia
   `ESPCAM {...}` z typem `ready`.
4. Wpisz w pole wysyłania **jedną linię**, podstawiając swoją sieć, i naciśnij Enter:

   ```json
   {"v":1,"id":"a1","op":"wifi_config","ssid":"MojaSiec","password":"mojehaslo123","open":false}
   ```

   - Sieć musi być **2,4 GHz**. Hasło ma 8–63 znaki (lub 64 znaki szesnastkowe).
   - Sieć otwartą ustawiasz jako `"open":true,"password":""`.
   - Znaki specjalne w nazwie lub haśle (`"` i `\`) poprzedź ukośnikiem `\`.
   - Całe polecenie może mieć najwyżej 1023 bajty.
5. Poczekaj około 30 s. Płytka odpowiada liniami `ESPCAM {...}`:
   - `"config_state":"connecting"` — trwa łączenie,
   - `"config_state":"connected"` — gotowe; w odpowiedzi jest `"ip"` (adres kamery) i `"device_id"`,
   - `"config_state":"failed"` — pole `message` podaje przyczynę (zwykle błędne hasło
     albo sieć 5 GHz). Poprzednia działająca sieć zostaje zachowana.
6. Jeśli odpowiedź ci umknęła, wyślij `{"v":1,"id":"a2","op":"status"}`. Zwróci
   aktualny adres IP. Każde kolejne polecenie musi mieć inne `id`.
7. Zamknij monitor, odłącz USB od komputera i zasil kamerę z powerbanku lub zasilacza.
   Po każdym włączeniu płytka sama łączy się z zapisaną siecią.

Alternatywa w terminalu macOS/Linux, bez Arduino IDE (nazwę portu znajdziesz poleceniem
`ls /dev/cu.*` na macOS lub `ls /dev/ttyUSB*` na Linuxie; wyjście: `Ctrl+A`, potem `K`, `Y`):

```sh
screen /dev/cu.usbserial-XXXX 115200
```

W `screen` wpisz polecenie i naciśnij Enter. Na Windowsie możesz użyć PuTTY
(Connection type: Serial, port COMx, speed 115200).

Potem w aplikacji na iPhonie otwórz Ustawienia i wybierz **Znajdź kamery w Wi-Fi**
albo wpisz odczytany adres IP. Telefon i kamera muszą być w tej samej sieci Wi-Fi,
bez izolacji klientów. Przy zmianie routera lub hasła powtórz konfigurację.

## Obraz i automatyczne wykrywanie

- Obraz jest domyślnie obrócony o **180°** dla montażu płytki do góry nogami.
  Obrót wykonuje sensor: obejmuje JPEG, podgląd i nagrania, bez ponownej kompresji na telefonie.
  Aby wrócić do pierwotnej orientacji, ustaw `ROTATE_IMAGE_180 = false` na początku
  `ESPCamDrive.ino` i ponownie wgraj firmware. Sprawdź orientację kartką z napisem
  i strzałką w górę — tekst powinien być czytelny i nieodwrócony lustrzanie.
- `http://IP/capture`: JPEG.
- `http://IP:81/stream`: MJPEG. Jeden klient strumienia naraz; zamknij podgląd w przeglądarce przed nagrywaniem.
- `http://IP/status`: diagnostyka bez hasła Wi-Fi.
- mDNS: `_espcam._tcp`, port 80, TXT `id=<stały identyfikator>`, `v=1`.
- Nazwa lokalna: `espcam-<ostatnie 6 cyfr identyfikatora>.local`.
- Domyślnie VGA 640×480 z PSRAM; bez PSRAM QVGA 320×240. Nagrania są kodowane na telefonie.
- Kompresja JPEG: `jpeg_quality = 20` (większa wartość oznacza mocniejszą kompresję).
  Ustawienie dotyczy zdjęć i strumienia MJPEG; ogranicza ilość danych kosztem szczegółów obrazu.
- Zmianę sieci i skanowanie zablokowano podczas aktywnego strumienia.

Wyszukiwanie nie działa między sieciami z zablokowanym multicastem/mDNS.
W takim przypadku nadal możesz odczytać IP po USB lub wpisać je ręcznie.

## Protokół USB v1

Port szeregowy: **115200, 8N1**, bez aktywowania DTR/RTS/trybu BOOT.
Żądanie to obiekt JSON zakończony LF, maksymalnie 1023 bajty.
Odpowiedzi są liniami `ESPCAM {JSON}\r\n`; logi startowe ESP mogą pojawiać się pomiędzy nimi.
Każde żądanie ma unikalny `id`, który odpowiedź musi powtórzyć. Hasło nie jest zwracane.

```json
{"v":1,"id":"test-1","op":"hello"}
{"v":1,"id":"test-2","op":"scan"}
{"v":1,"id":"test-3","op":"wifi_config","ssid":"MojaSiec","password":"przykladowe-haslo","open":false}
{"v":1,"id":"test-4","op":"status"}
```

`wifi_config` odpowiada `type=accepted`, a późniejsze odpowiedzi `status` zawierają
`config_id` równy ID tego żądania oraz `config_state=connecting|connected|failed`.
Przy `connected` aplikacja odczytuje `ip`, `device_id`, `camera_ready` i `server_ready`.
Przy `failed` pole `message` zawiera przyczynę. Żądanie `scan` zwraca do 20 sieci
z polami `ssid`, `rssi`, `secure`. Puste sieci ukryte są pomijane.

## Budowanie i sprawdzenie

Z katalogu głównego repozytorium, przy zainstalowanym Arduino CLI:

```sh
arduino-cli core update-index --additional-urls https://espressif.github.io/arduino-esp32/package_esp32_index.json
arduino-cli core install esp32:esp32@3.3.12 --additional-urls https://espressif.github.io/arduino-esp32/package_esp32_index.json
arduino-cli compile --fqbn esp32:esp32:esp32cam --output-dir firmware/build firmware/ESPCamDrive
g++ -std=c++17 -Wall -Wextra -Werror firmware/tests/credentials.cpp -o /tmp/espcam-credentials-test
/tmp/espcam-credentials-test
```

Na fizycznym zestawie sprawdź: pierwszą konfigurację, powrót po odłączeniu zasilania,
błędne hasło z zachowaniem poprzedniej sieci, odmowę dostępu USB, odłączenie kabla
w trakcie operacji, nieaktualny firmware, zmianę IP i nagrywanie po skonfigurowaniu.
Testy JVM aplikacji sprawdzają fragmentację USB, logi startowe, uszkodzone/zbyt długie
linie, wersję protokołu, identyfikatory żądań, UTF-8 i walidację danych Wi-Fi.
