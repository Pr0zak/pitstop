import { describe, expect, it } from "vitest";
import { speedBucket, speedBucketColor, SPEED_BUCKET_COLORS } from "./speedBuckets";

describe("speedBucket", () => {
  it("uses the shared 1 / 10 / 24.6 m/s cutoffs", () => {
    expect(speedBucket(0)).toBe(0);
    expect(speedBucket(0.99)).toBe(0);
    expect(speedBucket(1)).toBe(1);
    expect(speedBucket(9.99)).toBe(1);
    expect(speedBucket(10)).toBe(2);
    expect(speedBucket(24.59)).toBe(2);
    expect(speedBucket(24.6)).toBe(3);
  });
  it("treats a missing speed as stopped", () => {
    expect(speedBucket(null)).toBe(0);
    expect(speedBucket(Number.NaN)).toBe(0);
  });
  it("never paints stopped in the redline colour", () => {
    expect(speedBucketColor(0)).not.toBe(SPEED_BUCKET_COLORS[3]);
  });
});
