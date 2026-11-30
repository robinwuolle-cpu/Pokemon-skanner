# Pokémon-skanner (Android)

Fungerar som Google Lens för Pokémon-kort: öppna appen, rikta kameran mot kortet, och så fort
kortnumret (t.ex. `146/128`) syns i bilden slås kortet upp och priset visas längst ner – Cardmarkets
trendpris och 7/30-dagarssnitt omräknat till kronor.

**Helt gratis:** inget konto, ingen API-nyckel och ingen AI-tjänst. Textigenkänningen
(Google ML Kit) körs i telefonen och bilden lämnar aldrig enheten. Appen behöver bara kameran –
ingen skärminspelning, ingen tillgänglighetstjänst och inget som ligger ovanpå andra appar.

## Installera

1. Avinstallera en äldre version först (varje bygge signeras med en ny nyckel).
2. Ladda ner den senaste `pokemon-skanner-build-N.apk` under Releases och öppna filen.
3. **Samsung:** tryck **Inställningar → Tillåt från denna källa** och sedan **Installera**. Om
   *Automatisk blockering* är på måste den stängas av tillfälligt. Varnar Play Protect: **Mer information → Installera ändå**.
   **Xiaomi:** tillåt installation från okända källor när du blir tillfrågad.
4. Öppna appen och tryck **Tillåt** när den frågar om kameran. Klart.

## Pokébollen

En Pokéboll ligger ovanpå Vinted, Tradera, Blocket eller webbläsaren. **Tryck på den** så:

1. tar Android en skärmbild och läser texten på skärmen,
2. letar appen upp kortets **namn och nummer** (t.ex. `Maushold 146/128`) med textigenkänning i telefonen,
3. slår upp kortet i TCGdex (och pokemontcg.io som reserv),
4. hämtar priser från **Cardmarket**, **TCGplayer**, **PriceCharting** och **sålda eBay-annonser**,
5. och visar en ruta med **ungefärligt värde** (mittenvärdet av källorna) och priset från varje källa.

Syns bara namnet får du välja rätt version i en lista. Står annonsens pris på skärmen jämförs det med värdet
(fynd / rimligt / för dyrt). Tryck utanför rutan för att stänga den.

Dra bollen vart du vill; vid kanten glider den in till hälften. Bollen bor i assistenttjänsten som Android själv
håller igång, så den stängs inte av batterisparläget.

### Första gången (två steg i appen)

1. Välj Pokémon-skanner som **digital assistent-app** – Androids officiella sätt att låta en app läsa skärmen
   (samma som Gemini använder). Ingen skärminspelning eller tillgänglighetstjänst.
2. Tillåt **Visa över andra appar** så syns bollen. Xiaomi: slå också på *Visa popup-fönster när appen körs i bakgrunden*.

Att hålla in sidoknappen (om den är satt på digital assistent) gör samma sak som att trycka på bollen.

### Prishistorik
Varje skanning sparas i en databas i telefonen. Under **Historik** finns en tabell
med ett kort per rad: senaste värde, ändring sedan förra skanningen, Cardmarkets 7- och 30-dagarssnitt och om
marknadspriset stiger eller sjunker. Tryck på ett kort för att se alla skanningar av det. Längre ner finns
**Skannade annonser** med annonspris, kortens värde och skillnaden i kronor.

## Kostnad

Gratis. Inget konto, ingen nyckel.

## Bygga själv

Projektet byggs automatiskt av GitHub Actions (`.github/workflows/build-apk.yml`) när
det pushas till `main`. APK-filen läggs upp under *Releases*. Lokalt:

```
./gradlew assembleDebug
# → app/build/outputs/apk/debug/app-debug.apk
```

Kräver JDK 17 och Android SDK 35.
