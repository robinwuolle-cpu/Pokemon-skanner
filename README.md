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

## Pokébollen – tryck så läses hela sidan

En Pokéboll ligger ovanpå Vinted, Tradera, Blocket eller webbläsaren. **Tryck på den** så läser appen hela
sidan du tittar på (skärmbild + all text på skärmen) och visar korten med pris. Dra bollen vart du vill;
nära kanten glider den in till hälften. Appen visar två röda steg första gången:

1. Välj Pokémon-skanner som **digital assistent** (ger bollen rätt att läsa skärmen, samma väg som Gemini).
2. Tillåt **Visa över andra appar** (så syns bollen). Xiaomi: slå också på *Visa popup-fönster när appen körs i bakgrunden*.

Bollen bor i assistenttjänsten som Android själv håller igång, så den stängs inte av batterisparläget.
Den kan gömmas under ⓘ.

## Sök på skärmen (som "Ringa in och sök")

Gör appen till telefonens **digitala assistent** en gång: tryck på den röda rutan i appen →
**Öppna inställningar** → *Digital assistent-app* → **Pokémon-skanner**, och slå på
*Analysera text på skärmen* och *Använd skärmbild*. (Samsung: Inställningar → Appar → Välj standardappar.
Kolla också att sidoknappens *Håll intryckt* är satt på digital assistent.)

Sedan: när du tittar på en annons i Vinted, Tradera, Blocket eller webbläsaren, **håll in sidoknappen**
(eller svep in från ett nedre hörn). Skärmen fryses och appen söker direkt på det som syns. **Ringa in
kortet med fingret** för att söka bara på det. Det är Androids officiella assistent-funktion – samma som
Gemini använder – så ingen skärminspelning eller tillgänglighetstjänst behövs. Du kan byta tillbaka till
Gemini när du vill.

Du kan också **dela en annonslänk** eller hålla fingret på en bild → **Dela → Pokémon-skanner**.

Korten slås upp i **TCGdex** (gratis, får nya set snabbt, Cardmarket-priser) och i pokemontcg.io som reserv.
Syns inte numret känns kortet igen på namnet och du får välja rätt version.

## Kameraläge

- **Rikta kameran mot kortet.** Håll det inom ramen så att numret längst ner syns. Priset dyker upp av sig självt.
- **Pokébollen** (knappen i mitten) läser bilden noggrant, och känner då igen kortet på namnet också
  om numret inte går att läsa. Du får då välja rätt kort i en lista.
- **Nyp** för att zooma, **⚡** tänder ficklampan.
- **Bild** väljer bilder från galleriet. Du kan också **dela** en bild till appen: i Vinted, Tradera,
  Blocket m.fl. – spara annonsbilden eller ta en skärmdump och tryck **Dela → Pokémon-skanner**.
- Tryck på ett kort i resultatet för att öppna det på Cardmarket. **ⓘ** visar version och senaste fel.

### Fynd eller för dyrt?
Skriv annonsens pris inklusive frakt i resultatet (läses det av i en skärmdump fylls det i automatiskt):

- **Fynd!** – priset är minst 15 % under värdet
- **Rimligt pris** – inom ±15 % av värdet
- **För dyrt** – mer än 15 % över värdet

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
