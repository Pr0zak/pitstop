// The four speed buckets, shared by the trip route map, the route heatmap,
// the trip's speed distribution bar and (on the phone) TripDetailHelpers.kt.
// Cutoffs are the app-wide 2 / 22 / 55 mph (1 / 10 / 24.6 m/s), the same
// boundaries as /analytics/mpg-by-speed-class.
//
// Colours run cool to hot and never use red for "stopped": red is the
// redline accent everywhere else. They replace a continuous HSL rainbow that
// painted stopped red and highway magenta and disagreed with the bucket bar.
export const SPEED_BUCKET_COLORS = ["#8a909b", "#4d9de0", "#e8b33c", "#ff5b3a"] as const;

/** 0 stopped, 1 city, 2 suburban, 3 highway. */
export function speedBucket(speedMps: number | null | undefined): 0 | 1 | 2 | 3 {
  if (speedMps == null || !Number.isFinite(speedMps)) return 0;
  if (speedMps < 1) return 0;
  if (speedMps < 10) return 1;
  if (speedMps < 24.6) return 2;
  return 3;
}

export function speedBucketColor(speedMps: number | null | undefined): string {
  return SPEED_BUCKET_COLORS[speedBucket(speedMps)];
}

/** Bucket labels with the cutoffs in the display unit. */
export function speedBucketLabels(imperial: boolean): [string, string, string, string] {
  if (imperial) {
    return ["Stopped (<2 mph)", "City (2–22 mph)", "Suburban (22–55 mph)", "Highway (≥55 mph)"];
  }
  return ["Stopped (<4 km/h)", "City (4–36 km/h)", "Suburban (36–89 km/h)", "Highway (≥89 km/h)"];
}
