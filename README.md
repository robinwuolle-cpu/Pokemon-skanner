# Pokémon-skanner (Android)

En liten flytande bubbla som ligger ovanpå andra appar. Tryck på den så tas en
skärmdump, Claude känner igen Pokémonkorten (namn, set, nummer, variant, skick)
och appen slår upp Cardmarket-priset via pokemontcg.io, räknar om till kronor och
visar värdet per kort och totalt – direkt ovanpå annonsen.

Samma prompt och prislogik som Chrome-tillägget `pokemon-kortvarderare`.

## Installera på Samsung Galaxy S25

1. Ladda ner `pokemon-skanner.apk` till telefonen och öppna filen.
2. Samsung frågar om du vill tillåta installation från den här källan (t.ex.
   Mina filer eller Chrome): tryck **Inställningar → Tillåt från denna källa**,
   gå tillbaka och tryck **Installera**. Om *Automatisk blockering* (Auto Blocker)
   är på måste du stänga av den tillfälligt under Inställningar → Säkerhet och
   integritet → Automatisk blockering.
3. Om Play Protect varnar: välj **Mer information → Installera ändå**.

## Installera på Xiaomi-surfplatta (HyperOS / MIUI)

1. Öppna APK-filen och tillåt installation från okända källor när du blir tillfrågad.
2. Efter installationen: öppna appen och tryck **Öppna Xiaomi-behörigheter**. Slå på
   - **Visa popup-fönster när appen körs i bakgrunden**
   - **Visa popup-fönster** (om det finns)
   Annars syns inte bubblan, eller så försvinner den när du byter app.
3. Rekommenderat: Inställningar → Appar → Pokémon-skanner → **Batterisparläge: Inga begränsningar**,
   och lås appen i senaste-appar-vyn, så stänger inte systemet bubblan.

## Komma igång

1. Skapa en Claude API-nyckel på <https://console.anthropic.com> och klistra in den i appen. Tryck **Spara**.
2. Tryck **Tillåt visning över andra appar** och slå på reglaget för Pokémon-skanner.
3. Tryck **Starta skanningsbubblan**. Android frågar om skärminspelning – välj
   **Hela skärmen** och **Starta**.
4. Öppna Tradera, Blocket, Vinted, Facebook eller vad du vill. Tryck på Pokébollen och sedan **Skanna skärmen**.
   Efter några sekunder visas korten och värdet. Tryck på ett kort för att öppna det på Cardmarket.

- **Dra** Pokébollen vart du vill. Släpper du den nära vänster eller höger kant glider den in så att ungefär 60 % göms bakom kanten. Trycker du på den glider den ut och skannermenyn visas. När du stänger menyn eller resultatet går den tillbaka in mot kanten.
- I menyn finns också **Senaste resultat** och **Stäng av**.
- Bubblan kan också stängas från notisen.

Skärminspelningen måste godkännas igen varje gång bubblan startas (det kräver Android).

## Kostnad

Varje skanning är ett anrop till Claude med en skärmdump. Med Claude Opus 5.5 kostar det
ungefär 30 öre till 1 krona per skanning, mindre med Sonnet och betydligt mindre med Haiku. Priserna från pokemontcg.io är gratis.

## Bygga själv

Projektet byggs automatiskt av GitHub Actions (`.github/workflows/build-apk.yml`) när
det pushas till `main`. APK-filen läggs upp under *Releases*. Lokalt:

```
./gradlew assembleDebug
# → app/build/outputs/apk/debug/app-debug.apk
```

Kräver JDK 17 och Android SDK 35.
