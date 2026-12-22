package com.pitstop.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Locale
import kotlin.math.abs

/** What the on-device model read off a pump display or receipt. Null = not read. */
data class FillupReading(
    val total: Double? = null,
    val volume: Double? = null,
    val price: Double? = null,
    /** The photo's own volume unit, when it was legible. */
    val litres: Boolean? = null,
)

/** Form text from a reading, in display units, and the note shown above the fields. */
data class FillupPhotoFields(
    val total: String = "",
    val price: String = "",
    val volume: String = "",
    val note: String,
    /** The numbers contradict each other or some are missing. */
    val needsCheck: Boolean,
)

/**
 * Turns the model's answer into fill-up fields. The model only transcribes;
 * whether its numbers are usable is decided here: total must equal volume ×
 * price, and a reading that does not add up is shown with a warning, never
 * quietly corrected into something the photo does not say.
 */
object FillupPhoto {
    const val PROMPT =
        "This is a photo of a fuel pump display or a fuel receipt. " +
            "Copy the numbers for this sale exactly as shown. " +
            "Reply with only one JSON object: " +
            "{\"total\": number, \"volume\": number, \"price\": number, \"unit\": \"gal\" or \"L\"}. " +
            "total is the full sale amount in money. volume is the amount of fuel pumped. " +
            "price is the price for one gallon or one liter, with all of its decimals. " +
            "Use null for anything that is not clearly readable. Do not calculate or guess."

    private const val L_PER_GAL = 3.785411784
    private const val CENT_TOLERANCE = 0.021

    fun parse(reply: String): FillupReading? {
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { Json.parseToJsonElement(reply.substring(start, end + 1)) as? JsonObject }
            .getOrNull() ?: return null
        fun num(key: String, max: Double): Double? {
            val p = obj[key] as? JsonPrimitive ?: return null
            if (p is JsonNull) return null
            val text = p.content.trim().removePrefix("$").trim().replace(",", "")
            return text.toDoubleOrNull()?.takeIf { it > 0.0 && it <= max }
        }
        val unit = (obj["unit"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.trim()?.lowercase(Locale.US)
        return FillupReading(
            total = num("total", 2_000.0),
            volume = num("volume", 1_000.0),
            price = num("price", 50.0),
            litres = when {
                unit == null -> null
                unit.startsWith("gal") -> false
                unit == "l" || unit.startsWith("lit") -> true
                else -> null
            },
        ).takeIf { it.total != null || it.volume != null || it.price != null }
    }

    /** Null when nothing was read. [metric] = the form is in litres. */
    fun fields(r: FillupReading, metric: Boolean): FillupPhotoFields? {
        if (r.total == null && r.volume == null && r.price == null) return null
        // US pumps show the 9/10 cent as a small raised digit the model can
        // drop: accept it only when it makes the photo's own numbers agree.
        val price = r.price?.let { p ->
            if (!addsUp(r.total, r.volume, p) && r.litres != true && addsUp(r.total, r.volume, p + 0.009)) p + 0.009 else p
        }
        val litres = r.litres ?: metric
        val volFactor = if (litres == metric) 1.0 else if (metric) L_PER_GAL else 1.0 / L_PER_GAL
        val missing = listOfNotNull(
            "total".takeIf { r.total == null },
            "price".takeIf { price == null },
            "fuel amount".takeIf { r.volume == null },
        )
        val conflict = missing.isEmpty() && !addsUp(r.total, r.volume, price)
        val triple = FuelTriple(
            total = r.total?.let { fmt(it, 2) }.orEmpty(),
            price = price?.let { trim(fmt(it / volFactor, 3)) }.orEmpty(),
            volume = r.volume?.let { trim(fmt(it * volFactor, 3)) }.orEmpty(),
            pinned = when {
                r.volume == null -> listOf(FuelField.Total, FuelField.Price)
                r.total == null -> listOf(FuelField.Price, FuelField.Volume)
                else -> listOf(FuelField.Total, FuelField.Volume)
            },
        ).let { if (missing.size == 1) it.recompute() else it }
        return FillupPhotoFields(
            total = triple.total,
            price = triple.price,
            volume = triple.volume,
            note = when {
                conflict -> "These numbers don't add up. Check them against the pump."
                missing.size == 1 -> "Couldn't read the ${missing[0]}. Calculated from the other two."
                missing.isNotEmpty() -> "Couldn't read the ${missing.joinToString(" or ")}."
                else -> "Read from photo. The numbers add up."
            },
            needsCheck = conflict || missing.isNotEmpty(),
        )
    }

    private fun addsUp(total: Double?, volume: Double?, price: Double?): Boolean =
        total != null && volume != null && price != null && abs(volume * price - total) <= CENT_TOLERANCE

    private fun fmt(x: Double, digits: Int) = String.format(Locale.US, "%.${digits}f", x)
    private fun trim(s: String) = s.trimEnd('0').trimEnd('.')
}
