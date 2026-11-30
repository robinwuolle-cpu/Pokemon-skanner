# Pokémon-skanner (Android)

En Pokéboll som ligger ovanpå andra appar. Tryck på den och sedan **Skanna**, så läser
appen kortnumren på skärmen (t.ex. `025/198`) med textigenkänning i telefonen, slår upp
korten och Cardmarket-priset via pokemontcg.io, räknar om till kronor och visar värdet per
kort och totalt – direkt ovanpå annonsen.

**Helt gratis:** inget konto, ingen API-nyckel och ingen AI-tjänst. Textigenkänningen
(Google ML Kit) körs i telefonen och skärmbilden lämnar aldrig enheten.

## Installera på Samsung Galaxy S25

1. Ladda ner den senaste `pokemon-skanner-build-N.apk` under Releases till telefonen och öppna filen.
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

1. Installera och öppna appen. Ingen nyckel behövs.
2. Slå på Pokébollen (tillgänglighetstjänst – ingen fråga om skärminspelning):
   - **Samsung:** tryck **Öppna Tillgänglighet** i appen → *Installerade appar* → **Pokémon-skanner (Pokébollen)** → slå på → **Tillåt**.
   - **Xiaomi (HyperOS/MIUI):** Inställningar → *Ytterligare inställningar* → *Tillgänglighet* → *Nedladdade appar* → **Pokémon-skanner** → slå på.
   - Är reglaget grått eller står det *Begränsad inställning*? Det är Androids skydd för appar som inte kommer från Play Butik.
     Tryck **Öppna appinfo** i appen → **⋮** uppe till höger → **Tillåt begränsade inställningar**, och försök igen.
3. Öppna Tradera, Blocket, Vinted, Facebook eller vad du vill. Tryck på Pokébollen och sedan **Skanna skärmen**.
   Efter några sekunder visas korten och värdet. Tryck på ett kort för att öppna det på Cardmarket.

- **Dra** Pokébollen vart du vill. Släpper du den nära vänster eller höger kant glider den in så att ungefär 60 % göms bakom kanten. Trycker du på den glider den ut och skannermenyn visas. När du stänger menyn eller resultatet går den tillbaka in mot kanten.
- I menyn finns också **Senaste resultat**, **Historik** och **Stäng av**.

### Så skannas skärmen
Appen läser texten som syns på skärmen (rubrik, beskrivning) och kör textigenkänning på en skärmbild.
I texten letar den efter samlarnummer som `025/198`, `TG05/TG30` eller `SWSH050`, slår upp dem på
pokemontcg.io och väljer det kort vars namn också står på skärmen. Skicket hämtas ur texten
(NM, Near Mint, LP, nyskick …); står det inget används Near Mint-pris. Ingenting läses förrän du själv
trycker **Skanna skärmen**.

**Tips:** gratisläget behöver kortnumret. Står det inte i annonsen, öppna bilden och zooma in på kortets
nedre hörn innan du skannar.

### Fynd eller för dyrt?
Visar skärmen en annons läser appen också av priset (nuvarande bud, köp nu, utropspris eller fast pris, plus
frakt om den syns). Panelen jämför priset inklusive frakt med kortens sammanlagda värde:

- **Fynd!** – priset är minst 15 % under värdet
- **Rimligt pris** – inom ±15 % av värdet
- **För dyrt** – mer än 15 % över värdet

### Prishistorik
Varje skanning sparas i en databas i telefonen. Under **Historik** (i bollens meny eller i appen) finns en tabell
med ett kort per rad: senaste värde, ändring sedan förra skanningen, Cardmarkets 7- och 30-dagarssnitt och om
marknadspriset stiger eller sjunker. Tryck på ett kort för att se alla skanningar av det. Längre ner finns
**Skannade annonser** med annonspris, kortens värde och skillnaden i kronor.

### Reserv: skärminspelning
Går tillgänglighetstjänsten inte att slå på kan du starta bollen med **Starta med skärminspelning** i appen.
Den kräver behörigheten *Visa över andra appar* (på Xiaomi även *Visa popup-fönster*) och att du godkänner
skärminspelning (välj **Hela skärmen**) varje gång bollen startas.

## Kostnad

Gratis. Pokémon TCG API fungerar utan nyckel; vill du göra väldigt många uppslag per dag kan du lägga in en
gratis nyckel från <https://dev.pokemontcg.io> i appen.

## Bygga själv

Projektet byggs automatiskt av GitHub Actions (`.github/workflows/build-apk.yml`) när
det pushas till `main`. APK-filen läggs upp under *Releases*. Lokalt:

```
./gradlew assembleDebug
# → app/build/outputs/apk/debug/app-debug.apk
```

Kräver JDK 17 och Android SDK 35.
