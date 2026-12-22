"""Pydantic v2 schemas for the pitstop REST API.

All models share ``model_config = ConfigDict(from_attributes=True)`` so they
can be constructed directly from asyncpg ``Record`` rows (which support both
attribute and item access).
"""

from __future__ import annotations

import re
from datetime import date, datetime
from decimal import Decimal
from typing import Any, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator

# ---------------------------------------------------------------------------
# Vehicles
# ---------------------------------------------------------------------------


_SLUG_RE = re.compile(r"^[a-z0-9_-]+$")


def _slugify(s: str) -> str:
    """Best-effort slug from a free-text name. Lowercases, swaps non-allowed
    chars for ``-``, collapses runs, strips leading/trailing ``-``. Returns
    ``""`` for input that has no slug-able characters at all so the caller
    can decide whether to fall back further (e.g. random UUID prefix)."""
    import re

    out = re.sub(r"[^a-z0-9_-]+", "-", s.lower())
    out = re.sub(r"-{2,}", "-", out).strip("-")
    return out


class VehicleBase(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    slug: str
    name: str
    description: str | None = None
    make: str | None = None
    model: str | None = None
    year: int | None = None
    vin: str | None = None
    plate: str | None = None
    fuelio_guid: str | None = None
    dist_unit: int = 1
    fuel_unit: int = 1
    consumption_unit: int = 1
    tank_count: int = 1
    tank1_type: int | None = None
    tank2_type: int | None = None
    tank1_capacity: float | None = None
    tank2_capacity: float | None = None
    active: bool = True
    pid_profile_id: UUID | None = None
    # Tachometer redline for the RPM gauges (0023 migration). NULL = not
    # configured; clients fall back to their own default. Range mirrors
    # the ck_vehicles_redline_rpm_range CHECK.
    redline_rpm: int | None = Field(default=None, ge=1000, le=20000)

    @field_validator("slug")
    @classmethod
    def _slug_format(cls, v: str) -> str:
        if not _SLUG_RE.match(v):
            raise ValueError("slug must match [a-z0-9_-]+")
        return v


class VehicleCreate(VehicleBase):
    # On create only, slug is optional — we'll derive it from `name` if blank.
    slug: str | None = None  # type: ignore[assignment]
    # Door-placard cold tire pressure, kPa (0025); optional on create.
    tire_placard_front_kpa: float | None = Field(default=None, ge=50, le=1000)
    tire_placard_rear_kpa: float | None = Field(default=None, ge=50, le=1000)

    @field_validator("slug")
    @classmethod
    def _slug_optional_format(cls, v: str | None) -> str | None:
        if v is None or v == "":
            return None
        if not _SLUG_RE.match(v):
            raise ValueError("slug must match [a-z0-9_-]+")
        return v

    def effective_slug(self) -> str:
        """Either the explicit slug, or one derived from ``name``."""
        if self.slug:
            return self.slug
        derived = _slugify(self.name)
        if not derived:
            raise ValueError(
                "could not derive slug from name; slug required"
            )
        return derived


class VehicleUpdate(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    slug: str | None = None
    name: str | None = None
    description: str | None = None
    make: str | None = None
    model: str | None = None
    year: int | None = None
    vin: str | None = None
    plate: str | None = None
    fuelio_guid: str | None = None
    dist_unit: int | None = None
    fuel_unit: int | None = None
    consumption_unit: int | None = None
    tank_count: int | None = None
    tank1_type: int | None = None
    tank2_type: int | None = None
    tank1_capacity: float | None = None
    tank2_capacity: float | None = None
    active: bool | None = None
    pid_profile_id: UUID | None = None
    purchase_price: float | None = None
    purchase_date: date | None = None
    epa_mpg_combined: float | None = None
    odometer_offset_km: float | None = None
    redline_rpm: int | None = Field(default=None, ge=1000, le=20000)
    # Door-placard cold tire pressure, kPa (0025). Range mirrors the CHECK.
    tire_placard_front_kpa: float | None = Field(default=None, ge=50, le=1000)
    tire_placard_rear_kpa: float | None = Field(default=None, ge=50, le=1000)

    @field_validator("slug")
    @classmethod
    def _slug_format(cls, v: str | None) -> str | None:
        if v is None:
            return v
        if not _SLUG_RE.match(v):
            raise ValueError("slug must match [a-z0-9_-]+")
        return v


class ProfileBrief(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    name: str
    description: str | None = None


class VehicleOut(VehicleBase):
    id: UUID
    last_seen_at: datetime | None = None
    last_metric: str | None = None
    latest: dict[str, Any] = Field(default_factory=dict)
    pid_profile: ProfileBrief | None = None
    # Lifetime odometer reading (Task #100). Updated by trip_deriver
    # on each cycle from the freshest pid_readings odometer value;
    # also bumped on fillup save when the user provides an odo.
    latest_odo_km: float | None = None
    latest_odo_at: datetime | None = None
    # Lifetime cost-of-ownership inputs (Task #98).
    purchase_price: float | None = None
    purchase_date: date | None = None
    # EPA combined MPG sticker for "rated vs actual" overlay (Task #90).
    epa_mpg_combined: float | None = None
    # User-measured (PCM odometer − dash cluster odometer), in km (0020
    # migration). The PCM and instrument cluster are separate modules with
    # separate counters; fillup odos are typed off the dash while
    # latest_odo_km / the `odometer` metric come from the PCM, so mixing
    # sources corrupts the Δodo that recomputed MPG divides by. NULL means
    # "not calibrated". Presentation/prefill correction only — stored
    # pid_readings are never adjusted server-side.
    odometer_offset_km: float | None = None
    # Per-vehicle fuel-level calibration ceiling (0016 migration).
    # Honda PID 0x2F caps below 100 even on a physically full tank;
    # this is the raw % observed at the most recent is_full=true
    # fillup. The /vehicles endpoint normalizes latest.fuel_level
    # against this so the UI reads 100 % when actually full.
    fuel_level_calibration_pct: float = 100.0
    fuel_level_empty_pct: float | None = None
    # Hybrid fuel-level estimator state (0017 migration).
    # tank_capacity_l is configured usable volume; the estimate is
    # the in-liters running prediction maintained by fillup-reset,
    # trip-decrement, and sensor-snap operations. NULL on either
    # field means the hybrid estimate isn't seeded yet — the
    # frontend falls back to the raw smoothed sensor display.
    tank_capacity_l: float | None = None
    fuel_level_estimate_l: float | None = None
    fuel_level_estimate_updated_at: datetime | None = None
    # What last set the estimate (0028 migration): cluster | sensor |
    # fillup_full | fillup | trip; NULL for estimates written before it.
    fuel_level_estimate_source: str | None = None
    # The gauge's full-tank ceiling in litres (0028): the cluster reads at
    # most this on a full tank, so a reading near it means "at least this".
    fuel_cluster_max_l: float | None = None
    # Instrument-cluster fuel quantity (ADR-025 amendment): newest
    # phone-captured ``fuel_level_l`` reading (Honda DID 7029, litres —
    # the dash gauge's own damped figure) within the last 7 days, and
    # its capture time. NULL when the phone hasn't captured one.
    fuel_cluster_l: float | None = None
    fuel_cluster_at: datetime | None = None
    # What every client shows as "fuel in tank", picked server-side so
    # web and phone agree (services.fuel_state.fuel_display): the cluster
    # reading when it is < 10 min old or newer than the estimate (but not
    # from before the last fill-up, nor pinned at the ceiling under a
    # higher estimate); else the estimate, labelled 'cluster' when a gauge
    # snap set it and nothing changed it since. NULL when neither exists.
    # fuel_display_pct is against fuel_full_l, the litres at which the car's
    # own gauge reads full (its learned ceiling, else the tank size).
    fuel_display_l: float | None = None
    fuel_display_pct: float | None = None
    fuel_full_l: float | None = None
    fuel_display_source: Literal["cluster", "estimate"] | None = None
    fuel_display_at: datetime | None = None
    # Door-placard (manufacturer recommended, COLD) tire pressure per axle,
    # in kPa (0025 migration). NULL = not configured: clients hide every
    # placard baseline / verdict. Front = fl/fr, rear = rl/rr.
    tire_placard_front_kpa: float | None = None
    tire_placard_rear_kpa: float | None = None


# ---------------------------------------------------------------------------
# PID profiles
# ---------------------------------------------------------------------------


class PidProfileCreate(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    name: str
    description: str | None = None
    profile: dict[str, Any]


class PidProfileUpdate(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    description: str | None = None
    profile: dict[str, Any]


class PidProfileBrief(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    name: str
    description: str | None = None


class PidProfileOut(PidProfileBrief):
    profile: dict[str, Any]
    created_at: datetime
    updated_at: datetime


# ---------------------------------------------------------------------------
# Readings
# ---------------------------------------------------------------------------


class ReadingOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    time: datetime
    value_num: float | None
    value_text: str | None
    source: str


class LatestReadingOut(BaseModel):
    """One metric's newest reading (GET /readings/latest)."""

    metric: str
    value: float | str | None
    time: datetime
    source: str


class AggregateOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    bucket: datetime
    avg: float | None
    min: float | None
    max: float | None
    count: int


# ---------------------------------------------------------------------------
# Trips
# ---------------------------------------------------------------------------


class TripOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    vehicle_id: UUID
    started_at: datetime
    ended_at: datetime | None
    duration_s: int | None
    distance_km: float | None
    max_rpm: float | None
    max_speed_kph: float | None
    avg_speed_kph: float | None
    avg_coolant_c: float | None
    fuel_used_l: float | None
    dtc_count: int
    # Seconds the engine was on with vehicle speed < 1 m/s (Task #91).
    # Populated by compute_trip_stats; null for pre-migration rows
    # until the deriver re-runs on them.
    idle_s: int | None = None
    category: str | None
    notes: str | None
    # Load condition, not a purpose — a towing trip is still a commute or a
    # road trip, so this is its own flag rather than a `category` value.
    # Defaulted rather than optional: a trip either was towing or it wasn't.
    is_towing: bool = False
    # Derived, never user-set: no engine data existed for this window, so the
    # phone recorded it alone. Users tag PURPOSE via `category`; the system
    # tags PROVENANCE.
    gps_only: bool = False
    # Per-trip weather observation captured at trip-open via the
    # Open-Meteo fetcher (Task #78). All nullable until the
    # backfiller catches up on historical rows.
    weather_temp_c: float | None = None
    weather_humidity_pct: int | None = None
    weather_precip_mm: float | None = None
    weather_wind_kph: float | None = None
    weather_code: int | None = None
    # Provenance (Task #116). 'phone_batch' for atomic uploads from
    # the phone, 'deriver' for legacy/WiCAN-only post-processing.
    # 'incomplete' is true when the phone sealed without an
    # engine_off event (phone died mid-drive) — frontend badges
    # these so the user knows the trip stats may be partial.
    source: str = "deriver"
    incomplete: bool = False


class TripUpdate(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    notes: str | None = None
    category: str | None = None
    # PATCHable so a trip can be tagged after the fact — you know you were
    # towing when you get home, not while the trip is being derived.
    is_towing: bool | None = None


class TripSamplePoint(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    time: datetime
    metric: str
    value_num: float | None


class TripTireCorner(BaseModel):
    """One wheel's TPMS readings inside a trip window. Pressures are kPa and
    temps °C as stored -- clients convert (pressure always to whole psi).
    Every field is null when that sensor reported nothing in the window."""

    corner: str  # "fl" | "fr" | "rl" | "rr"
    pressure_start_kpa: float | None = None
    pressure_end_kpa: float | None = None
    pressure_min_kpa: float | None = None
    pressure_max_kpa: float | None = None
    temp_start_c: float | None = None
    temp_end_c: float | None = None
    # Door-placard verdict (pitstop/tires.py placard_verdict), judged on the
    # START pressure. placard_kpa null = no placard for this axle; then
    # below_placard_psi is null and both flags false.
    placard_kpa: float | None = None
    below_placard_psi: float | None = None  # psi UNDER placard; < 0 = above
    under_inflated: bool = False  # >= under_inflated_fraction below placard
    below_spec: bool = False  # >= below_spec_psi under placard


class TripTires(BaseModel):
    """Per-trip TPMS summary. `corners` is always the four wheels in
    FL, FR, RL, RR order. `low_corners` applies the shared low rule (a tire
    >= low_delta_psi below the highest of the four, needs >= 2 reporting) to
    each corner's END pressure -- the latest reading within the trip."""

    corners: list[TripTireCorner]
    low_corners: list[str] = Field(default_factory=list)
    low_delta_psi: float = 2.0
    placard_front_kpa: float | None = None
    placard_rear_kpa: float | None = None
    under_inflated_fraction: float = 0.25
    below_spec_psi: float = 3.0


class TripDetail(TripOut):
    samples: list[TripSamplePoint] = Field(default_factory=list)
    # TPMS summary over the trip window; null when no tire sensor reported
    # during the trip (most phone-only drives without Mode 22 polling).
    tires: TripTires | None = None
    # Braking, from raw brake_pressure (bar). All null -- not 0 -- when the
    # trip has no brake_pressure samples. A press = rising edge above 5 bar,
    # re-presses within 1 s of release merged; hard = press peak >= 60 bar
    # (provisional threshold); braking_s = time spent above 5 bar.
    brake_events: int | None = None
    hard_brake_events: int | None = None
    max_brake_bar: float | None = None
    braking_s: float | None = None
    # Closest odometer reading within ±15 min of trip start / end.
    # Null when WiCAN didn't publish during the window. (Task #99)
    odo_start_km: float | None = None
    odo_end_km: float | None = None
    # DTCs that first fired during this trip's window. (Task #110)
    dtcs: list[dict[str, Any]] = Field(default_factory=list)
    # Fuel-level gauge reading at trip boundaries, normalized against
    # the vehicle's calibration ceiling so 100 % == full tank.
    # (v0.1.167 trip-summary expansion)
    fuel_level_start_pct: float | None = None
    fuel_level_end_pct: float | None = None


# ---------------------------------------------------------------------------
# DTCs
# ---------------------------------------------------------------------------


class DtcOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    vehicle_id: UUID
    trip_id: UUID | None
    code: str
    description: str | None
    seen_at: datetime
    cleared_at: datetime | None


# ---------------------------------------------------------------------------
# Settings
# ---------------------------------------------------------------------------


class HASettings(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    enabled: bool = False
    url: str | None = None
    token_set: bool = False
    discovery_prefix: str = "homeassistant"
    per_pid_toggles: dict[str, bool] = Field(default_factory=dict)


class HASettingsUpdate(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    enabled: bool | None = None
    url: str | None = None
    token: str | None = None  # optional plaintext set; "" clears
    discovery_prefix: str | None = None
    per_pid_toggles: dict[str, bool] | None = None


class PlacesSettings(BaseModel):
    """Google Places API (New) — live nearby fuel prices.

    The key is never returned; clients see ``key_set`` plus this month's
    call count against the service's hard cap."""

    model_config = ConfigDict(from_attributes=True)

    key_set: bool = False
    month_calls: int = 0
    monthly_cap: int = 0


class PlacesSettingsUpdate(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    # A non-blank string sets the key; explicit null clears it. "" is
    # ignored so a form saved before its fields loaded can't wipe it.
    api_key: str | None = None


class HomeLocation(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    lat: float | None = None
    lon: float | None = None


class SettingsOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    ha: HASettings = Field(default_factory=HASettings)
    home: HomeLocation = Field(default_factory=HomeLocation)
    places: PlacesSettings = Field(default_factory=PlacesSettings)
    disk_alert_pct: int = 70
    # Auto-purge thresholds. None = no auto-purge for that stream;
    # the manual /admin/purge endpoints still work either way.
    retention_readings_days: int | None = None
    retention_logs_days: int | None = None
    # Aggressive cutoff for level='debug' rows specifically — debug
    # dominates client_logs volume so we age it out faster than
    # warn/info/error (which follow retention_logs_days).
    retention_logs_debug_days: int | None = None


class SettingsUpdate(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    ha: HASettingsUpdate | None = None
    home: HomeLocation | None = None
    places: PlacesSettingsUpdate | None = None
    disk_alert_pct: int | None = None
    retention_readings_days: int | None = None
    retention_logs_days: int | None = None
    retention_logs_debug_days: int | None = None


# Forward-compat: AnalyticsWindow is referenced by Task #16 endpoints.
AnalyticsWindow = Literal["month", "3m", "year", "all"]


# ---------------------------------------------------------------------------
# Fillups
# ---------------------------------------------------------------------------


class FillupBase(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    vehicle_id: UUID
    fillup_date: datetime
    odo: float
    fuel_volume: float
    is_full: bool = True
    is_missed: bool = False
    price_total: Decimal | None = None
    price_per_unit: Decimal | None = None
    lat: float | None = None
    lon: float | None = None
    city: str | None = None
    station_id: int | None = None
    tank_number: int = 1
    fuel_type: int | None = None
    weather: str | None = None
    notes: str | None = None


class FillupCreate(FillupBase):
    pass


class FillupUpdate(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    fillup_date: datetime | None = None
    odo: float | None = None
    fuel_volume: float | None = None
    is_full: bool | None = None
    is_missed: bool | None = None
    price_total: Decimal | None = None
    price_per_unit: Decimal | None = None
    lat: float | None = None
    lon: float | None = None
    city: str | None = None
    station_id: int | None = None
    tank_number: int | None = None
    fuel_type: int | None = None
    weather: str | None = None
    notes: str | None = None


class FillupOut(FillupBase):
    id: UUID
    fuelio_guid: str | None = None
    mpg_reported: float | None = None
    mpg: float | None = None  # recomputed by API; None on partial fillups
    # Per-fillup weather observation (Task #78). NULL until the
    # backfiller / realtime-save fetches Open-Meteo. Distinct from
    # FillupBase.weather (Fuelio's free-text field).
    weather_temp_c: float | None = None
    weather_humidity_pct: int | None = None
    weather_precip_mm: float | None = None
    weather_wind_kph: float | None = None
    weather_code: int | None = None


# ---------------------------------------------------------------------------
# Expenses
# ---------------------------------------------------------------------------


class ExpenseBase(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    vehicle_id: UUID
    expense_date: date
    odo: float | None = None
    cost_type_id: int | None = None
    title: str | None = None
    notes: str | None = None
    cost: Decimal
    is_income: bool = False
    is_template: bool = False
    remind_odo: float | None = None
    remind_date: date | None = None
    repeat_odo: float | None = None
    repeat_months: float | None = None
    flag: int = 0


class ExpenseCreate(ExpenseBase):
    pass


class ExpenseUpdate(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    expense_date: date | None = None
    odo: float | None = None
    cost_type_id: int | None = None
    title: str | None = None
    notes: str | None = None
    cost: Decimal | None = None
    is_income: bool | None = None
    is_template: bool | None = None
    remind_odo: float | None = None
    remind_date: date | None = None
    repeat_odo: float | None = None
    repeat_months: float | None = None
    flag: int | None = None


class ExpenseOut(ExpenseBase):
    id: UUID
    fuelio_guid: str | None = None


class ExpenseCategoryOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: int
    name: str
    priority: int = 0
    color: str | None = None


# ---------------------------------------------------------------------------
# Maintenance
# ---------------------------------------------------------------------------


class ReminderOverdue(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    expense_id: UUID
    title: str | None
    category: str | None
    current_odo: float | None
    remind_odo: float | None
    remind_date: date | None
    miles_over: float | None
    days_over: int | None
    notes: str | None


class ReminderUpcoming(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    expense_id: UUID
    title: str | None
    category: str | None
    current_odo: float | None
    remind_odo: float | None
    remind_date: date | None
    miles_until: float | None
    days_until: int | None
    notes: str | None


class RemindersOut(BaseModel):
    overdue: list[ReminderOverdue]
    upcoming: list[ReminderUpcoming]


# ---------------------------------------------------------------------------
# Client logs (centralized log depot)
# ---------------------------------------------------------------------------


LogSource = Literal["phone", "web", "backend", "wican", "test"]
LogLevel = Literal["debug", "info", "warn", "error"]


class ClientLogEntry(BaseModel):
    """One inbound log line from a client. ``ts`` is optional — when present
    we store it as ``client_ts`` and let the server stamp ``ts`` itself so
    the tail view sees server-arrival order.

    Lenient validators on ``ts`` and ``vehicle_id`` coerce empty strings
    (which the Android Retrofit/kotlinx-serialization layer can produce
    when a field is "optional" but serialised regardless) to ``None``,
    so the client doesn't have to mint a real UUID just to hit the
    endpoint.
    """

    model_config = ConfigDict(from_attributes=True)

    ts: datetime | None = None
    # Defaults make the field optional on the wire — the Android client
    # sometimes omits these because kotlinx.serialization elides fields
    # equal to their declared default ("phone" for source, "info" for level).
    source: str = "phone"
    level: str = "info"
    message: str = Field(default="(empty)", max_length=4000)
    vehicle_id: UUID | None = None
    device_id: str | None = Field(default=None, max_length=128)
    context: dict[str, Any] | None = None

    @field_validator("ts", "vehicle_id", "device_id", mode="before")
    @classmethod
    def _empty_string_is_none(cls, v: Any) -> Any:
        if isinstance(v, str) and v.strip() == "":
            return None
        return v

    @field_validator("message", mode="before")
    @classmethod
    def _empty_message_placeholder(cls, v: Any) -> Any:
        if v is None or (isinstance(v, str) and v.strip() == ""):
            return "(empty)"
        if isinstance(v, str) and len(v) > 4000:
            return v[:4000]
        return v

    @field_validator("source", mode="before")
    @classmethod
    def _normalise_source(cls, v: Any) -> str:
        s = (str(v) if v is not None else "phone").strip().lower()
        if s in {"phone", "web", "backend", "wican", "test"}:
            return s
        return "phone"  # unknown source falls back rather than 422

    @field_validator("level", mode="before")
    @classmethod
    def _normalise_level(cls, v: Any) -> str:
        s = (str(v) if v is not None else "info").strip().lower()
        # Accept synonyms — Java's Level.WARNING, Python's WARNING, etc.
        m = {
            "warning": "warn", "warn": "warn",
            "err": "error", "error": "error",
            "info": "info",
            "debug": "debug", "trace": "debug", "verbose": "debug",
            "fatal": "error", "critical": "error",
        }
        return m.get(s, "info")

    def context_or_empty(self) -> dict[str, Any]:
        return self.context if self.context is not None else {}


class ClientLogIngest(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    entries: list[ClientLogEntry] = Field(min_length=1, max_length=500)


class ClientLogIngestResult(BaseModel):
    accepted: int


class ClientLogOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    ts: datetime
    source: str
    level: str
    message: str
    vehicle_id: UUID | None = None
    device_id: str | None = None
    context: dict[str, Any] = Field(default_factory=dict)
    client_ts: datetime | None = None


class ClientLogDeleteResult(BaseModel):
    deleted: int
