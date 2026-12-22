import { describe, expect, it } from "vitest";
import { dashOdometer } from "./odometer";

describe("dashOdometer", () => {
  it("subtracts the offset in km before converting", () => {
    expect(dashOdometer({ latest_odo_km: 100_051.5, odometer_offset_km: 51.5 }, "km")).toBe(100_000);
    expect(dashOdometer({ latest_odo_km: 100_051.5, odometer_offset_km: 51.5 }, "mi")).toBe(62_137);
  });
  it("applies no correction without an offset", () => {
    expect(dashOdometer({ latest_odo_km: 100_000, odometer_offset_km: null }, "km")).toBe(100_000);
  });
  it("is null when there is no reading", () => {
    expect(dashOdometer({ latest_odo_km: null, odometer_offset_km: 5 }, "mi")).toBeNull();
    expect(dashOdometer(null, "mi")).toBeNull();
  });
});
