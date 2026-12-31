# DiscoPolo

Własny „Discord” dla znajomych. Jeden komputer jest hostem, reszta łączy się po jego IP.

| Program | Gdzie | Do czego |
|---|---|---|
| **DiscoPolo Host** | komputer (Windows) | trzyma konta, serwery, wiadomości, pliki i rozmowy |
| **DiscoPolo** | komputer (Windows) | czat, serwery, rozmowy głosowe |
| **DiscoPolo (APK)** | Android 4.4.2 lub nowszy | to samo na telefonie |

## Budowanie na GitHub

1. Załóż repozytorium i wgraj **całą** zawartość tego folderu (razem z ukrytym `.github`).
2. Wejdź w **Actions** → **Build DiscoPolo** i poczekaj na zielony znaczek.
3. Na dole strony pobierz: `DiscoPolo-Android`, `DiscoPolo-Windows`, `DiscoPolo-Host-Windows`.

Paczki na Windows to foldery: rozpakuj całość i uruchom plik `.exe`.

## Jak zacząć

1. Host uruchamia **DiscoPolo Host** → *Uruchom serwer*. Na zaporze Windows: *Zezwól*.
2. Każdy uruchamia **DiscoPolo**, wpisuje IP hosta (port domyślny 8420), nick i hasło.
   Nowy nick = nowe konto. Host też może używać aplikacji (IP: `127.0.0.1`).
3. Pierwsza osoba jest właścicielem serwera „DiscoPolo”.

Na telefonie: **⋮** → utwórz serwer, dołącz, nowy kanał. Avatar i nick: w swoim profilu.
Rozmowa: wejdź w kanał głosowy.

## Przez internet

W tej samej sieci Wi-Fi wystarczy lokalne IP. Spoza domu host musi przekierować w routerze
port **TCP 8420** na swój komputer (lub wszyscy używają wspólnego VPN-a).

## Bezpieczeństwo

* Połączenie **nie jest szyfrowane**. Nie używaj haseł z innych serwisów.
* Jeśli host jest dostępny z internetu, ustaw **hasło hosta**, żeby obcy nie zakładali kont.
* Dane hosta są w folderze `DiscoPoloHost` w katalogu użytkownika. Rób kopię, jeśli są ważne.

## Ograniczenia

* Tylko głos: bez kamery i udostępniania ekranu.
* APK jest w wersji testowej (debug). Przy aktualizacji z nowego builda może być trzeba
  najpierw odinstalować starą aplikację (wiadomości zostają na hoście).

## Licencja

Aplikacja na Androida powstała z [Discofi-Android](https://github.com/gtrxAC/Discofi-Android)
(MIT, © gtrxAC) — patrz `LICENSE`. Nie łączy się z serwerami Discorda.
