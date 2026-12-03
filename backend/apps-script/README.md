# Pilot wysyłki do Google Drive

1. Utwórz projekt na https://script.google.com na koncie właściciela Dysku. Wklej Code.js do edytora. W ustawieniach włącz pokazywanie manifestu i skopiuj appsscript.json. Upewnij się, że Google Drive API jest włączone w projekcie Google Cloud powiązanym ze skryptem.
2. W ustawieniach projektu dodaj właściwość skryptu PILOT_KEY z losową, nieużywaną gdzie indziej wartością (co najmniej 32 losowe znaki). Uruchom setupProject z edytora i zaakceptuj uprawnienia. Powstanie folder ESPCam projekt, a jego ID zostanie zapisane jako FOLDER_ID.
3. Wdróż jako aplikację internetową. Ustaw wykonywanie jako właściciel i dostęp dla każdego („Anyone”, również bez logowania). Skopiuj adres wdrożenia kończący się na /exec. Sam endpoint sprawdza PILOT_KEY.
4. W katalogu głównym skopiuj `.env.example` do `.env`. Wpisz adres `/exec` jako
   `PROJECT_DRIVE_ENDPOINT` i jeden klucz wysyłki jako `PROJECT_DRIVE_KEY`.
   Wpisz wartości bez cudzysłowów. Plik `.env` jest ignorowany przez Git.
5. Z PowerShell 7 w katalogu repo uruchom:

       ./backend/apps-script/Test-Upload.ps1 -Video './test.mp4'

   Użyj krótkiego testowego nagrania. Skrypt wysyła MP4 i sprawdza identyfikator, rozmiar
   oraz właściciela pliku. Wynik sprawdzisz też w folderze **ESPCam projekt** na Dysku.
   Bez `.env` możesz podać `-Endpoint`. Skrypt zapyta wtedy o klucz w zakrytym polu.

Do prób na osobnych iPhone'ach ustaw właściwości `PILOT_KEY_1`, `PILOT_KEY_2` i
`PILOT_KEY_3` z różnymi losowymi wartościami (co najmniej 32 znaki każda). Każdej osobie
przekaż adres `/exec` oraz jej klucz. Backend przypisuje etykietę
`osoba1`, `osoba2` lub `osoba3` do właściwości pliku `uploader` i prefiksu nazwy.
Aby odwołać klucz, usuń odpowiadającą mu właściwość skryptu.
Ustawienia aplikacji są opisane w [instrukcji iOS](../../ios/setup.md#dysk-projektu-dla-nagrań).

Backend jest przeznaczony do prób w małej grupie i nie ma własnego limitu transferu.
