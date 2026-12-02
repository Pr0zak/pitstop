import { describe, expect, it } from "vitest";
import {
  TIRE_BELOW_SPEC_PSI,
  TIRE_UNDER_INFLATED_FRACTION,
  belowPlacardPsi,
  fmtPlacardDelta,
  isBelowSpec,
  isUnderInflated,
  placardBaselinesPsi,
  placardKpa,
  placardLabel,
  placardPsiText,
  TIRE_SLOW_LEAK_PSI_PER_WEEK,
  HARD_BRAKE_BAR,
  barToPsi,
  fmtBrakePsi,
  fmtPsiPerDay,
  fmtPsiPerWeek,
  fmtTempRiseC,
  isSlowLeak,
  tireSpreadPsi,
  cylindersLabel,
  fmtTempF,
  fmtTirePressure,
  gearLabel,
  tpmsReadings,
  vcmActive,
  tireHeadline,
  tireStatus,
  placardCaption,
  tireIsLast,
} from "./vehicleSignals";

describe("gearLabel", () => {
  it("maps the ZF 9HP codes", () => {
    expect(gearLabel(0)).toBe("P/N");
    expect(gearLabel(15)).toBe("R");
    expect(gearLabel(1)).toBe("D1");
    expect(gearLabel(2)).toBe("D2"); // stopped in D: launches in 2nd, shown as-is
    expect(gearLabel(9)).toBe("D9");
  });
  it("shows unknown codes raw and missing as a dash", () => {
    expect(gearLabel(12)).toBe("12");
    expect(gearLabel(null)).toBe("—");
    expect(gearLabel(Number.NaN)).toBe("—");
  });
});

describe("cylindersLabel", () => {
  it("flags VCM below six", () => {
    expect(cylindersLabel(6)).toBe("6");
    expect(cylindersLabel(3)).toBe("3 (VCM)");
    expect(vcmActive(3)).toBe(true);
    expect(vcmActive(6)).toBe(false);
    expect(vcmActive(0)).toBe(false);
    expect(cylindersLabel(null)).toBe("—");
  });
});

describe("fmtTempF", () => {
  it("passes °F through for imperial and converts for metric", () => {
    expect(fmtTempF(68, "imperial")).toBe("68 °F");
    expect(fmtTempF(68, "metric")).toBe("20 °C");
    expect(fmtTempF(null, "imperial")).toBe("—");
  });
});

describe("tpmsReadings", () => {
  const psi = (p: number) => p / 0.145038;
  it("marks a tire 2 psi or more below the highest as low", () => {
    const r = tpmsReadings({ fl: psi(35), fr: psi(35), rl: psi(33), rr: psi(33.5) });
    expect(r.map((t) => t.low)).toEqual([false, false, true, false]);
  });
  it("flags the tire the Pilot's dash warned about (2026-10-21, kPa as stored)", () => {
    const r = tpmsReadings({ fl: 213, fr: 196, rl: 209, rr: 205 });
    expect(r.map((t) => t.low)).toEqual([false, true, false, false]);
  });
  it("does not flag a uniform drop or a single reading", () => {
    expect(tpmsReadings({ fl: psi(30), fr: psi(30), rl: psi(30), rr: psi(30) }).some((t) => t.low)).toBe(false);
    expect(tpmsReadings({ fl: psi(20) }).some((t) => t.low)).toBe(false);
  });
  it("keeps corner order and carries temps", () => {
    const r = tpmsReadings({ rr: 240 }, { rr: 21 });
    expect(r.map((t) => t.label)).toEqual(["FL", "FR", "RL", "RR"]);
    expect(r[3]).toMatchObject({ pressureKpa: 240, tempC: 21, low: false });
    expect(r[0].pressureKpa).toBeNull();
  });
  it("formats whole psi / kPa", () => {
    // Always psi, whatever the unit system.
    expect(fmtTirePressure(241.3)).toBe("35 psi");
    expect(fmtTirePressure(196)).toBe("28 psi");
  });
});

describe("tire trend helpers", () => {
  it("formats psi/day from a weekly slope like the phone", () => {
    expect(fmtPsiPerDay(-10.5)).toBe("−1.5 psi/day");
    expect(fmtPsiPerDay(-0.42)).toBe("−0.06 psi/day");
    expect(fmtPsiPerDay(0.01)).toBe("0.0 psi/day");
    expect(fmtPsiPerDay(null)).toBe("—");
  });

  it("formats psi/week with a true minus", () => {
    expect(fmtPsiPerWeek(-0.42)).toBe("−0.4 psi/week");
    expect(fmtPsiPerWeek(0.26)).toBe("+0.3 psi/week");
    expect(fmtPsiPerWeek(0.01)).toBe("0.0 psi/week");
    expect(fmtPsiPerWeek(null)).toBe("—");
  });
  it("flags a slow leak only on enough samples", () => {
    expect(isSlowLeak(TIRE_SLOW_LEAK_PSI_PER_WEEK, 4)).toBe(true);
    expect(isSlowLeak(-0.8, 3)).toBe(false);
    expect(isSlowLeak(-0.4, 10)).toBe(false);
    expect(isSlowLeak(null, 10)).toBe(false);
  });
  it("formats a temperature rise as a delta, not a reading", () => {
    expect(fmtTempRiseC(10, true)).toBe("+18 °F");
    expect(fmtTempRiseC(10, false)).toBe("+10 °C");
    expect(fmtTempRiseC(-2, false)).toBe("−2 °C");
    expect(fmtTempRiseC(0, true)).toBe("±0 °F");
    expect(fmtTempRiseC(null, true)).toBe("—");
  });
  it("measures spread below the highest tire", () => {
    const p = { fl: 213, fr: 196, rl: 209, rr: 205 };
    expect(Math.round(tireSpreadPsi(p, "fr")!)).toBe(-2);
    expect(tireSpreadPsi(p, "fl")).toBe(0);
    expect(tireSpreadPsi({ fl: 213 }, "fl")).toBeNull();
  });
});

describe("fmtBrakePsi", () => {
  it("converts bar to whole psi in every unit system", () => {
    expect(fmtBrakePsi(87.6)).toBe("1271 psi");
    expect(fmtBrakePsi(1)).toBe("15 psi");
    expect(fmtBrakePsi(-0.2)).toBe("0 psi");
    expect(fmtBrakePsi(null)).toBe("—");
    expect(barToPsi(10)).toBeCloseTo(145.038);
  });
  it("labels the hard-press threshold as about 870 psi", () => {
    expect(fmtBrakePsi(HARD_BRAKE_BAR)).toBe("870 psi");
  });
});

describe("door placard", () => {
  const KPA = 1 / 0.145038;
  const P35 = 35 * KPA;
  const placard = { frontKpa: P35, rearKpa: P35 };

  it("maps corners to axles", () => {
    expect(placardKpa("fl", { frontKpa: 241, rearKpa: 230 })).toBe(241);
    expect(placardKpa("fr", { frontKpa: 241, rearKpa: 230 })).toBe(241);
    expect(placardKpa("rr", { frontKpa: 241, rearKpa: 230 })).toBe(230);
    expect(placardKpa("rl", { frontKpa: 241, rearKpa: null })).toBeNull();
    expect(placardKpa("fl", null)).toBeNull();
  });

  it("measures psi under placard and flags", () => {
    expect(belowPlacardPsi(31 * KPA, P35)).toBeCloseTo(4);
    expect(belowPlacardPsi(36 * KPA, P35)).toBeCloseTo(-1);
    expect(belowPlacardPsi(null, P35)).toBeNull();
    expect(isBelowSpec(32 * KPA, P35)).toBe(true);
    expect(isBelowSpec(32.1 * KPA, P35)).toBe(false);
    expect(TIRE_UNDER_INFLATED_FRACTION).toBe(0.25);
    expect(TIRE_BELOW_SPEC_PSI).toBe(3);
    expect(isUnderInflated(26.25 * KPA, P35)).toBe(true);
    expect(isUnderInflated(26.5 * KPA, P35)).toBe(false);
    expect(isUnderInflated(20 * KPA, null)).toBe(false);
  });

  it("formats the delta and labels", () => {
    expect(fmtPlacardDelta(4)).toBe("−4");
    expect(fmtPlacardDelta(-1.2)).toBe("+1");
    expect(fmtPlacardDelta(0.3)).toBe("±0");
    expect(fmtPlacardDelta(null)).toBeNull();
    expect(placardPsiText(P35)).toBe("35");
    expect(placardLabel(placard)).toBe("placard 35 psi");
    expect(placardLabel({ frontKpa: P35, rearKpa: 38 * KPA })).toBe("placard F 35 / R 38 psi");
    expect(placardLabel({})).toBeNull();
    expect(placardBaselinesPsi(placard)).toEqual([35]);
    expect(placardBaselinesPsi(null)).toEqual([]);
  });

  it("tpmsReadings carries the placard verdict", () => {
    const r = tpmsReadings({ fl: 35 * KPA, fr: 31 * KPA, rl: 26 * KPA }, {}, placard);
    const by = Object.fromEntries(r.map((t) => [t.corner, t]));
    expect(by.fr.belowSpec).toBe(true);
    expect(by.fr.underInflated).toBe(false);
    expect(by.rl.underInflated).toBe(true);
    expect(by.rr.belowPlacardPsi).toBeNull();
    expect(by.rr.placardKpa).toBeCloseTo(P35);
    // Without a placard nothing is judged.
    const none = tpmsReadings({ fl: 20 * KPA });
    expect(none[0].placardKpa).toBeNull();
    expect(none[0].underInflated).toBe(false);
  });
});

/** Parity with Android TireHeadlineTest. */
describe("tireHeadline", () => {
  const K = 1 / 0.145038;
  const P = { frontKpa: 35 * K, rearKpa: 35 * K };
  const set = (fl: number | null, fr: number | null, rl: number | null, rr: number | null, p: TirePlacardArg = P) =>
    tpmsReadings(
      { fl: fl == null ? null : fl * K, fr: fr == null ? null : fr * K, rl: rl == null ? null : rl * K, rr: rr == null ? null : rr * K },
      {},
      p,
    );
  type TirePlacardArg = { frontKpa: number; rearKpa: number } | null;
  const head = (t: ReturnType<typeof set>, p: TirePlacardArg = P) => tireHeadline(t, p);

  it("names one low tire with its on-screen gap", () => {
    expect(head(set(31, 28, 30, 30))).toEqual({ status: "low", text: "FR is 3 psi lower than the others" });
    expect(head(set(30.9, 28.4, 30, 30))?.text).toBe("FR is 3 psi lower than the others");
  });

  it("under placard only is the softer status; low wins over it", () => {
    const even = set(31, 31, 32, 32);
    expect(tireStatus(even[0])).toBe("placard");
    expect(head(even)?.text).toBe("4 tires under the 35 psi placard");
    expect(head(set(31, 31, 34, 35))?.text).toBe("FL and FR are low");
  });

  it("a tire at or above placard is never low (2026-11-11)", () => {
    // 38/38/37/35 on a 35 placard: RR is 2.8 psi under FR but fully inflated.
    const k = 1 / 0.145038;
    const r = tpmsReadings({ fl: 259, fr: 262, rl: 254, rr: 243 }, {}, P);
    expect(r.map((t) => t.low)).toEqual([false, false, false, false]);
    expect(head(r)?.text).toBe("All four tires at pressure now");
    // Same spread without a placard still flags RR; under placard it still fires.
    expect(tpmsReadings({ fl: 259, fr: 262, rl: 254, rr: 243 }).map((t) => t.low)).toEqual([false, false, false, true]);
    expect(tpmsReadings({ fl: 259, fr: 262, rl: 254, rr: 34.9 * k }, {}, P).map((t) => t.low)).toEqual([false, false, false, true]);
  });

  it("under-inflated beats low", () => {
    expect(head(set(35, 26, 35, 35))).toEqual({ status: "under", text: "FR is under-inflated: add air now" });
  });

  it("good, partial, empty and no placard", () => {
    expect(head(set(35, 35, 35, 36))?.text).toBe("All four tires at pressure now");
    expect(head(set(35, null, 35, 36))?.text).toBe("All reporting tires at pressure now");
    expect(head(set(null, null, null, null))).toBeNull();
    expect(head(set(31, 31, 32, 32, null), null)?.text).toBe("All four tires at pressure now");
    const mixed = { frontKpa: 35 * K, rearKpa: 33 * K };
    expect(head(set(31, 31, 32, 32, mixed), mixed)?.text).toBe("2 tires under the door placard");
    expect(tireStatus(set(null, 1, 1, 1)[0])).toBe("none");
    expect(placardCaption(mixed)).toBe("Door placard 35 front / 33 rear psi cold");
    expect(placardCaption(null)).toBeNull();
  });
});

describe("oil life", () => {
  it("follows the Minder thresholds", async () => {
    const { oilLifeStatus, oilLifeHeadline } = await import("./vehicleSignals");
    expect(oilLifeStatus(null)).toBe("none");
    expect(oilLifeStatus(16)).toBe("good");
    expect(oilLifeStatus(15)).toBe("due_soon");
    expect(oilLifeStatus(6)).toBe("due_soon");
    expect(oilLifeStatus(5)).toBe("due_now");
    expect(oilLifeStatus(0)).toBe("due_now");
    expect(oilLifeHeadline(15)).toBe("Oil change due soon");
    expect(oilLifeHeadline(null)).toBe("No reading yet");
  });
});

describe("tireIsLast", () => {
  it("is false within 3 minutes and true after", () => {
    const now = 1_000_000_000;
    expect(tireIsLast(now - 60_000, now)).toBe(false);
    expect(tireIsLast(now - 3 * 60_000, now)).toBe(false);
    expect(tireIsLast(now - 3 * 60_000 - 1, now)).toBe(true);
  });
  it("never greys without a time or a clock", () => {
    expect(tireIsLast(null, 1)).toBe(false);
    expect(tireIsLast(1, null)).toBe(false);
  });
});
