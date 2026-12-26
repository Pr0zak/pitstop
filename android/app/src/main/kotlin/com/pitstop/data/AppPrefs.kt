package com.pitstop.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.appPrefsStore by preferencesDataStore(name = "pitstop_app_prefs")

/** Last fuel state shown by the combo widget (pct of tank, range miles, reading time). */
@Serializable
data class CachedFuel(val pct: Double?, val rangeMi: Double?, val atMs: Long?, val source: String? = null)

/** One cached metric reading: value + epoch ms. */
@Serializable
data class CachedReading(val v: Double, val t: Long)

/** The range basis a widget / car tile can use without refetching 30 days of trips. */
@Serializable
data class CachedRangeBasis(
    val slug: String,
    val mpg: Double,
    val source: String,
    val tankUsGallons: Double?,
    val atMs: Long,
)

/**
 * UI + notification preferences that are NOT connection config: which
 * vehicle the app is looking at, the three notification toggles, and the
 * dedupe state those notifications need. A separate DataStore from
 * [SettingsRepository] on purpose — that one's whole-object write path and
 * its secret-field rules don't need a fourth kind of field.
 */
@Singleton
class AppPrefs @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private object Keys {
        val viewVehicleSlug = stringPreferencesKey("view_vehicle_slug")
        val driveSummaryNotif = booleanPreferencesKey("notif_drive_summary")
        val serviceReminderNotif = booleanPreferencesKey("notif_service_reminder")
        val vehicleAlertNotif = booleanPreferencesKey("notif_vehicle_alert")
        val pairCardSeen = booleanPreferencesKey("home_pair_card_seen")
        val wicanNeedsBond = booleanPreferencesKey("wican_needs_bluetooth_bond")
        val vehicleNames = stringPreferencesKey("vehicle_names_by_slug")
        fun reminderStates(vehicleId: String) = stringPreferencesKey("notified_reminder_states_$vehicleId")
        fun seenDtcs(vehicleId: String) = stringSetPreferencesKey("seen_dtcs_$vehicleId")
        fun dtcSeeded(vehicleId: String) = booleanPreferencesKey("dtc_seeded_$vehicleId")
        fun rangeBasis(slug: String) = stringPreferencesKey("range_basis_$slug")
        // v2 (2026-11-16): v1 snapshots could hold a WiCAN replay stamped
        // after the drive's real last reading; newest-wins kept it forever.
        // v3 (2026-12-21): v2 could hold the bridge vehicle's live tires under
        // whichever vehicle the app was showing.
        fun tireSnapshot(slug: String) = stringPreferencesKey("tire_snapshot_v3_$slug")
        fun oldTireSnapshots(slug: String) = listOf(
            stringPreferencesKey("tire_snapshot_v2_$slug"),
            stringPreferencesKey("tire_snapshot_$slug"),
        )
        fun fuelSnapshot(slug: String) = stringPreferencesKey("fuel_snapshot_$slug")
        fun dashFuel(slug: String) = stringPreferencesKey("dash_fuel_$slug")
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val stateMap = MapSerializer(String.serializer(), String.serializer())

    /** The vehicle the app is showing; null/blank = the bridge's configured slug. */
    val viewVehicleSlug: Flow<String?> = context.appPrefsStore.data.map { it[Keys.viewVehicleSlug] }

    /** Home's "Pair WiCAN" card has been shown in full once; later visits
     *  render it as one line (the top-bar pill stays the reminder). */
    val pairCardSeen: Flow<Boolean> = context.appPrefsStore.data.map { it[Keys.pairCardSeen] ?: false }

    suspend fun setPairCardSeen() = context.appPrefsStore.edit { it[Keys.pairCardSeen] = true }

    /**
     * Learned, not configured: true once the bridge has seen this WiCAN ask
     * for a Bluetooth bond (firmware 6 — Secure Connections + passkey) or a
     * bond to it has existed. A 4.x WiCAN never asks, so its setup never
     * shows a Bluetooth step. Cleared when a different dongle is picked.
     */
    val wicanNeedsBond: Flow<Boolean> = context.appPrefsStore.data.map { it[Keys.wicanNeedsBond] ?: false }

    suspend fun setWicanNeedsBond(value: Boolean) {
        context.appPrefsStore.edit { it[Keys.wicanNeedsBond] = value }
    }

    /** slug → display name from the last /vehicles fetch, so the top bar
     *  can name the vehicle before this launch's fetch lands. */
    val vehicleNames: Flow<Map<String, String>> = context.appPrefsStore.data.map { p ->
        p[Keys.vehicleNames]?.let { runCatching { json.decodeFromString(stateMap, it) }.getOrNull() }.orEmpty()
    }

    suspend fun setVehicleNames(names: Map<String, String>) {
        context.appPrefsStore.edit { it[Keys.vehicleNames] = json.encodeToString(stateMap, names) }
    }

    /**
     * Last tire readings per vehicle (metric → value + epoch ms), persisted
     * so the tire widget and Home's Tires card never go blank — offline,
     * after a reboot, or between a parked car's rare WiCAN reports. Only
     * ever merged forward (newest per metric wins), never cleared.
     */
    suspend fun tireSnapshot(slug: String): Map<String, CachedReading> =
        context.appPrefsStore.data.first()[Keys.tireSnapshot(slug)]
            ?.let { runCatching { json.decodeFromString(tireMap, it) }.getOrNull() }
            .orEmpty()

    suspend fun mergeTireSnapshot(slug: String, fresh: Map<String, CachedReading>): Map<String, CachedReading> {
        if (slug.isBlank()) return fresh
        var out: Map<String, CachedReading> = fresh
        context.appPrefsStore.edit { p ->
            val cur = p[Keys.tireSnapshot(slug)]
                ?.let { runCatching { json.decodeFromString(tireMap, it) }.getOrNull() }
                .orEmpty()
            val merged = HashMap(cur)
            for ((k, v) in fresh) {
                val old = merged[k]
                if (old == null || v.t >= old.t) merged[k] = v
            }
            out = merged
            p[Keys.tireSnapshot(slug)] = json.encodeToString(tireMap, merged)
            Keys.oldTireSnapshots(slug).forEach { p.remove(it) }
        }
        return out
    }

    private val tireMap = MapSerializer(String.serializer(), CachedReading.serializer())

    /** Last fuel figure for the combo widget, so it never goes blank offline. */
    suspend fun fuelSnapshot(slug: String): CachedFuel? =
        context.appPrefsStore.data.first()[Keys.fuelSnapshot(slug)]
            ?.let { runCatching { json.decodeFromString(CachedFuel.serializer(), it) }.getOrNull() }

    suspend fun setFuelSnapshot(slug: String, fuel: CachedFuel) {
        if (slug.isBlank()) return
        context.appPrefsStore.edit { it[Keys.fuelSnapshot(slug)] = json.encodeToString(CachedFuel.serializer(), fuel) }
    }

    /**
     * The newest dash fuel reading (litres) this phone took from the car
     * itself. Kept on disk because the live values are cleared at key-off,
     * and a Local-only phone may not send the drive for days. Never holds a
     * WiCAN MQTT value: those can be replays (ADR-025).
     */
    fun dashFuel(slug: String): Flow<com.pitstop.domain.DashFuel?> = context.appPrefsStore.data
        .map { it[Keys.dashFuel(slug)] }
        .distinctUntilChanged()
        .map { raw ->
            raw?.let { runCatching { json.decodeFromString(CachedReading.serializer(), it) }.getOrNull() }
                ?.let { com.pitstop.domain.DashFuel(it.v, it.t) }
        }

    suspend fun setDashFuel(slug: String, liters: Double, atMs: Long) {
        if (slug.isBlank()) return
        context.appPrefsStore.edit {
            it[Keys.dashFuel(slug)] = json.encodeToString(CachedReading.serializer(), CachedReading(liters, atMs))
        }
    }

    suspend fun setViewVehicleSlug(slug: String) {
        context.appPrefsStore.edit { it[Keys.viewVehicleSlug] = slug }
    }

    val driveSummaryNotif: Flow<Boolean> = context.appPrefsStore.data.map { it[Keys.driveSummaryNotif] ?: true }
    val serviceReminderNotif: Flow<Boolean> = context.appPrefsStore.data.map { it[Keys.serviceReminderNotif] ?: true }
    val vehicleAlertNotif: Flow<Boolean> = context.appPrefsStore.data.map { it[Keys.vehicleAlertNotif] ?: true }

    suspend fun setDriveSummaryNotif(on: Boolean) = context.appPrefsStore.edit { it[Keys.driveSummaryNotif] = on }
    suspend fun setServiceReminderNotif(on: Boolean) = context.appPrefsStore.edit { it[Keys.serviceReminderNotif] = on }
    suspend fun setVehicleAlertNotif(on: Boolean) = context.appPrefsStore.edit { it[Keys.vehicleAlertNotif] = on }

    /** DTC codes already seen active for [vehicleId], and whether the set was ever seeded. */
    suspend fun seenDtcs(vehicleId: String): Pair<Set<String>, Boolean> {
        val p = context.appPrefsStore.data.first()
        return (p[Keys.seenDtcs(vehicleId)] ?: emptySet()) to (p[Keys.dtcSeeded(vehicleId)] ?: false)
    }

    suspend fun setSeenDtcs(vehicleId: String, codes: Set<String>) {
        context.appPrefsStore.edit {
            it[Keys.seenDtcs(vehicleId)] = codes
            it[Keys.dtcSeeded(vehicleId)] = true
        }
    }

    /** expense_id → last seen DueState name, per vehicle. */
    suspend fun reminderStates(vehicleId: String): Map<String, String> {
        val raw = context.appPrefsStore.data.first()[Keys.reminderStates(vehicleId)] ?: return emptyMap()
        return runCatching { json.decodeFromString(stateMap, raw) }.getOrDefault(emptyMap())
    }

    suspend fun setReminderStates(vehicleId: String, states: Map<String, String>) {
        context.appPrefsStore.edit { it[Keys.reminderStates(vehicleId)] = json.encodeToString(stateMap, states) }
    }

    suspend fun rangeBasis(slug: String): CachedRangeBasis? {
        val raw = context.appPrefsStore.data.first()[Keys.rangeBasis(slug)] ?: return null
        return runCatching { json.decodeFromString(CachedRangeBasis.serializer(), raw) }.getOrNull()
    }

    suspend fun setRangeBasis(b: CachedRangeBasis) {
        context.appPrefsStore.edit {
            it[Keys.rangeBasis(b.slug)] = json.encodeToString(CachedRangeBasis.serializer(), b)
        }
    }
}

/** The slug the app shows: the top-bar pick, else the bridge's configured vehicle. Pure for tests. */
fun effectiveVehicleSlug(viewSlug: String?, configuredSlug: String): String =
    viewSlug?.trim()?.takeIf { it.isNotEmpty() } ?: configuredSlug.trim()
