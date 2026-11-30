package se.robin.pokemonskanner.core

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.StopReason
import org.json.JSONObject
import java.time.Duration

object ClaudeClient {

    private const val SYSTEM_PROMPT = """Du är expert på Pokémon TCG-kort och deras andrahandsvärde.
Du får en skärmdump från en mobil eller surfplatta, ofta tillsammans med texten som appen på skärmen visar. Den kan visa en annons (Tradera, Blocket, Facebook Marketplace, Vinted, eBay osv.), ett flöde, en chatt, kamerabild eller en samling.
Uppgift: identifiera VARJE enskilt Pokémonkort som syns på skärmen, så exakt som möjligt.

Regler:
- Använd både bilderna och all text på skärmen. Läs av kortnamn, setsymbol, samlarnummer (t.ex. "4/102", "TG05/TG30", "SV049"), språk, variant (holo, reverse holo, 1st edition, shadowless, full art, alt art osv.) och synligt skick.
- Om annonsen är ett stort parti/bulk där enskilda kort inte går att se: lägg in de kort som syns tydligt och beskriv resten i "lot_notes".
- Ange engelskt kortnamn och engelskt setnamn även om kortet är på annat språk (det används för prisuppslag).
- Gissa inte vilt: sätt lägre "confidence" och förklara i "notes" när du är osäker.
- "estimated_value_eur" är din egen uppskattning av ett rimligt försäljningspris i EUR för kortet i det skick det verkar vara i (Cardmarket-nivå).
- Ignorera appens egna knappar, menyer, statusfält och reklam som inte visar kort.
- Om inga Pokémonkort syns: svara med en tom lista och förklara kort i "lot_notes".
- Om skärmen visar en annons med ett pris: läs av priset i "listing". Ta helst nuvarande bud om det finns, annars köp nu-pris, utropspris eller fast pris. Ange frakt separat om den syns. Är det inte en annons eller syns inget pris: sätt "listing" till null.

Svara ENBART med JSON, utan annan text, enligt detta format:
{
  "cards": [
    {
      "name": "kortnamn som det står på kortet",
      "name_en": "engelskt kortnamn, t.ex. Charizard ex",
      "set_en": "engelskt setnamn, t.ex. Base Set, Obsidian Flames",
      "set_code": "setkod om känd, t.ex. OBF, annars tom sträng",
      "number": "samlarnummer, t.ex. 4/102 eller 223/197, tom sträng om okänt",
      "language": "engelska/japanska/svenska/tyska ...",
      "variant": "normal | holo | reverse holo | 1st edition | ...",
      "condition": "NM | EX | LP | MP | HP | DMG | okänt",
      "graded": null eller { "company": "PSA", "grade": "9" },
      "quantity": 1,
      "confidence": 0.0-1.0,
      "estimated_value_eur": 0,
      "notes": "kort kommentar på svenska"
    }
  ],
  "lot_notes": "kommentar på svenska om det som syns som helhet, tom sträng om inget att säga",
  "listing": null eller {
    "title": "annonsens rubrik",
    "price": 0,
    "currency": "SEK | EUR | USD | ...",
    "price_type": "nuvarande bud | köp nu | utropspris | fast pris",
    "shipping": null eller fraktkostnad i samma valuta
  }
}"""

    /**
     * Skickar en skärmdump (JPEG, base64) till Claude och får tillbaka korten.
     * Körs på en bakgrundstråd – anropet blockerar.
     */
    fun identifyCards(apiKey: String, model: String, jpegBase64: String?, screenText: String = ""): ScanResult {
        if (apiKey.isBlank()) throw IllegalStateException("Ingen Claude API-nyckel. Lägg in den i appen först.")

        val client = AnthropicOkHttpClient.builder()
            .apiKey(apiKey.trim())
            .timeout(Duration.ofMinutes(3))
            .build()

        val builder = MessageCreateParams.builder()
            .model(model)
            .maxTokens(16000L)
            .system(SYSTEM_PROMPT)
            .addUserMessageOfContentBlockParams(buildList {
                if (jpegBase64 != null) {
                    add(
                        ContentBlockParam.ofImage(
                            Base64ImageSource.builder()
                                .mediaType(Base64ImageSource.MediaType.IMAGE_JPEG)
                                .data(jpegBase64)
                                .build()
                        )
                    )
                }
                if (screenText.isNotBlank()) {
                    add(ContentBlockParam.ofText("Text som appen på skärmen visar (rubriker, beskrivning, priser – kan innehålla brus):\n" + screenText))
                }
                add(ContentBlockParam.ofText(
                    if (jpegBase64 != null) "Här är skärmbilden. Identifiera Pokémonkorten och svara med JSON."
                    else "Ingen bild finns, bara texten ovan. Identifiera Pokémonkorten som texten beskriver och svara med JSON."
                ))
            })

        // Om modellens säkerhetsfilter skulle neka låter vi API:t välja en reservmodell (finns ej för Haiku).
        if (!model.startsWith("claude-haiku")) {
            builder.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            builder.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        }

        val response = try {
            client.messages().create(builder.build())
        } catch (e: UnauthorizedException) {
            throw IllegalStateException("Claude API-nyckeln är ogiltig (401). Kontrollera den i appen.")
        } catch (e: RateLimitException) {
            throw IllegalStateException("För många anrop till Claude just nu (429). Vänta en stund och försök igen.")
        } catch (e: AnthropicServiceException) {
            throw IllegalStateException("Claude svarade med fel ${e.statusCode()}: ${e.message}")
        } finally {
            client.close()
        }

        if (response.stopReason().orElse(null) == StopReason.REFUSAL) {
            throw IllegalStateException("Claude avböjde att analysera skärmen. Försök igen eller byt modell.")
        }

        val text = response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("\n")
        val json = parseJson(text) ?: throw IllegalStateException("Kunde inte tolka Claudes svar. Försök igen.")
        return parseResult(json, response.model().asString())
    }

    fun parseJson(text: String): JSONObject? {
        val fenced = Regex("```(?:json)?\\s*([\\s\\S]*?)```").find(text)?.groupValues?.get(1)
        val candidate = fenced ?: text
        val start = candidate.indexOf('{')
        val end = candidate.lastIndexOf('}')
        if (start == -1 || end <= start) return null
        return try { JSONObject(candidate.substring(start, end + 1)) } catch (_: Exception) { null }
    }

    fun parseResult(json: JSONObject, model: String): ScanResult {
        val arr = json.optJSONArray("cards")
        val cards = mutableListOf<FoundCard>()
        if (arr != null) for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val graded = c.optJSONObject("graded")?.let { "${it.optString("company")} ${it.optString("grade")}".trim() }
            cards += FoundCard(
                name = c.optString("name"),
                nameEn = c.optString("name_en"),
                setEn = c.optString("set_en"),
                setCode = c.optString("set_code"),
                number = c.optString("number"),
                language = c.optString("language"),
                variant = c.optString("variant"),
                condition = c.optString("condition"),
                graded = graded?.ifBlank { null },
                quantity = c.optInt("quantity", 1).coerceAtLeast(1),
                confidence = c.optDouble("confidence", 0.0),
                estimatedValueEur = c.optDouble("estimated_value_eur").takeIf { !it.isNaN() },
                notes = c.optString("notes"),
            )
        }
        val l = json.optJSONObject("listing")
        val listing = l?.let {
            val price = it.optDouble("price")
            if (price.isNaN() || price <= 0) null else ListingPrice(
                amount = price,
                currency = it.optString("currency", "SEK").ifBlank { "SEK" }.uppercase(),
                type = it.optString("price_type"),
                shipping = it.optDouble("shipping").takeIf { s -> !s.isNaN() && s > 0 },
                title = it.optString("title"),
            )
        }
        return ScanResult(cards, json.optString("lot_notes"), model, listing)
    }
}
