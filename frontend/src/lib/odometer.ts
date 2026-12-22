import type { Vehicle } from "@/api/types";

/**
 * The vehicle's current odometer as its DASH shows it, in the vehicle's own
 * unit, rounded.
 *
 * `latest_odo_km` comes from the engine computer, which keeps a separate
 * counter from the dash. `odometer_offset_km` is the measured (computer −
 * dash) difference in kilometres, so it is subtracted before the unit
 * conversion. Null offset = not calibrated = no correction. Everything typed
 * or compared as an odometer (fill-ups, services, reminders) is dash-based.
 *
 * Phone counterpart: Maintenance.currentOdo().
 */
export function dashOdometer(
  v: Pick<Vehicle, "latest_odo_km" | "odometer_offset_km"> | null | undefined,
  unit: "mi" | "km",
): number | null {
  const raw = v?.latest_odo_km;
  if (raw == null || !Number.isFinite(raw)) return null;
  const km = raw - (v?.odometer_offset_km ?? 0);
  return Math.round(unit === "mi" ? km * 0.621371 : km);
}
