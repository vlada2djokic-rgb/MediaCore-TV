# MediaCore TV

Aplikacija za Android TV i Google TV: video bez reklama preko celog ekrana, uz radio stanice. Pravi se posebno od [MediaCore](https://github.com/vlada2djokic-rgb/MediaCore) za telefon, za daljinski i veliki ekran.

Preuzmi APK sa stranice [Releases](https://github.com/vlada2djokic-rgb/MediaCore-TV/releases/latest). Radi na Androidu 9 i novijem. Sledeće verzije aplikacija preuzima sama.

## Šta ima

- **Početna** sa redovima videa: nastavi gledanje, novo na kanalima koje pratiš i teme koje biraš
- **Pretraga** YouTube-a i radio stanica, tastaturom ili glasom ako ga uređaj podržava
- **Plejer** sa kvalitetom do 4K, titlovima, poglavljima, sličicama pri premotavanju, brzinom i redom sledećih snimaka
- **Preskakanje reklama unutar snimka** prema bazi [SponsorBlock](https://sponsor.ajay.app) (CC BY-NC-SA 4.0). Servisu se šalju samo prva četiri znaka otiska, pa ne saznaje koji snimak gledaš
- **Moj program**: snimci iz izabranih tema i kanala, jedan za drugim, kao TV kanal
- **Profili**, i dečji profil sa odobrenim kanalima, PIN-om i dnevnim vremenom
- **Gost** gleda bez istorije: ništa što radi ne upisuje se na uređaj
- **Izađi** zatvara aplikaciju i oslobađa svu njenu memoriju, a sledeće pokretanje počinje izborom korisnika
- **Automatsko ažuriranje** sa GitHub-a, u Podešavanjima
- **Telefon** kao daljinski i tastatura, i „Pusti na TV-u” iz MediaCore-a
- **Radio** po državama i žanrovima, dok je aplikacija na ekranu
- **Biblioteka**: sačuvano, kanali koje pratiš i istorija, samo na ovom uređaju
- Kad nestane interneta, video čeka i sam se nastavi

Nema preuzimanja ni puštanja u pozadini.

## Telefon

U Podešavanjima na TV-u je QR kod. Telefon na istom Wi-Fi-ju ga skenira kamerom i otvara stranicu sa tastaturom i daljinskim. Dugme „Poveži aplikaciju MediaCore” povezuje i aplikaciju, koja onda može da pusti snimak na TV-u i prenese biblioteku.

Veza radi samo na kućnoj mreži i dok je MediaCore TV na ekranu. Svaka komanda je potpisana ključem iz koda, a sam ključ se ne šalje mrežom. Sadržaj komandi nije šifrovan. „Raskini sve telefone” pravi nov kod.

## Dečji profil

Dete vidi početnu i „Moj program” samo sa kanalima koji su odobreni: u svom profilu drži OK na snimku ili kanalu, pa „Odobri kanal”. Za izlaz iz dečjeg profila i za dodatno vreme treba PIN. Zaboravljen PIN se briše samo brisanjem podataka aplikacije u podešavanjima TV-a.

## Daljinski

| Taster | Na stranicama | U plejeru |
| --- | --- | --- |
| OK | otvori | pauza i nastavak |
| OK, duži pritisak | meni snimka | |
| levo, desno | kretanje; levo sa prve stavke otvara glavni meni | premotavanje po 10 sekundi; levo odmah posle preskakanja vraća preskočeni deo |
| CH+, CH− | | sledeći i prethodni snimak |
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

- `src/` je aplikacija: `Main.kt` i `Pages.kt` stranice, `Focus.kt` kretanje daljinskim, `Engine.kt` i `PlayerActivity.kt` plejer, `Link.kt` i `Phones.kt` veza sa telefonom, `Profiles.kt` profili, `Program.kt` „Moj program”
- `assets/phone.html` je stranica za telefon
- `device/` su testovi koji se izvršavaju na Android TV emulatoru
- `provider/` čita izvore pomoću [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) biblioteke. Preuzet je iz MediaCore-a i dopunjen kanalom, sličnim snimcima i prenosima uživo

Izdanje nastaje iz oznake `v*`, posle svih provera. QR kod crta [ZXing](https://github.com/zxing/zxing) (Apache 2.0).

Licenca je [GPL-3.0](LICENSE). Font Onest ima svoju licencu u `licenses/`.
