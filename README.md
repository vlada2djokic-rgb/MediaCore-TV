# MediaCore TV

Aplikacija za Android TV i Google TV: video bez reklama preko celog ekrana, uz muziku i radio. Pravi se posebno od [MediaCore](https://github.com/vlada2djokic-rgb/MediaCore) za telefon, za daljinski i veliki ekran.

**Ovo je probna verzija (0.1.0).** Još nema objavljenog izdanja.

## Šta ima

- **Početna** sa redovima videa: nastavi gledanje, novo na kanalima koje pratiš i teme koje biraš
- **Pretraga** YouTube-a, YouTube Music-a, SoundCloud-a i radio stanica, tastaturom ili glasom ako ga uređaj podržava
- **Plejer** sa kvalitetom do 4K, titlovima, brzinom i redom sledećih snimaka
- **Muzika** i radio, dok je aplikacija na ekranu
- **Biblioteka**: sačuvano, kanali koje pratiš i istorija, samo na ovom uređaju
- Kad nestane interneta, video čeka i sam se nastavi

Nema preuzimanja ni puštanja u pozadini. Biblioteka se ne prenosi sa telefona.

## Daljinski

| Taster | Na stranicama | U plejeru |
| --- | --- | --- |
| OK | otvori | pauza i nastavak |
| OK, duži pritisak | meni snimka | |
| levo, desno | kretanje; levo sa prve stavke otvara glavni meni | premotavanje po 10 sekundi |
| dole | sledeći red | dugmad i sledeći snimci |
| Nazad | prethodna stranica | sakrij dugmad, pa izađi |

## Pravljenje

Potrebni su JDK 21 i Android SDK 35.

```
./gradlew :provider:test testDebugUnitTest lintRelease assembleRelease
```

Bez ključa u promenljivama `MEDIACORE_KEYSTORE`, `MEDIACORE_STORE_PASSWORD`, `MEDIACORE_KEY_ALIAS` i `MEDIACORE_KEY_PASSWORD` nastaje probna aplikacija `rs.mediacore.tv.test`, sa razvojnim potpisom.

Testovi koji pitaju prave izvore pokreću se dodatkom `-Plive`.

## Kod

- `src/` je aplikacija: `Main.kt` i `Pages.kt` stranice, `Focus.kt` kretanje daljinskim, `Engine.kt` i `PlayerActivity.kt` plejer
- `provider/` čita izvore pomoću [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) biblioteke. Preuzet je iz MediaCore-a i dopunjen kanalom, sličnim snimcima i prenosima uživo

Licenca je [GPL-3.0](LICENSE). Font Onest ima svoju licencu u `licenses/`.
