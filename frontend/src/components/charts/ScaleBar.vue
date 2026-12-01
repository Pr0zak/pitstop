<script setup lang="ts">
// A value on its scale, the way a dash gauge reads: a tick-marked track, the
// reading as a filled bar, a white tick for "your normal" and the limit in
// redline. It replaces sparklines and bare numbers where the question is
// "is this reading normal?" rather than "how did it move?". Red appears only
// where a needle could actually reach it (the limit zone), never as decoration.
import { computed } from "vue";

const props = defineProps<{
  value: number | null;
  min: number;
  max: number;
  /** Where the "your normal" tick sits (e.g. your average), or null. */
  normal?: number | null;
  /** Redline zone: values at or past this are the limit. */
  limit?: number | null;
  /** Which end the limit zone is at: "high" (coolant, rpm) or "low" (fuel, battery). */
  limitSide?: "high" | "low";
  /** Accessible name, e.g. "Coolant temperature". */
  label: string;
  /** Spoken value, e.g. "185 °F" (falls back to the raw number). */
  valueText?: string;
}>();

function frac(v: number): number {
  const span = props.max - props.min;
  if (!(span > 0)) return 0;
  return Math.max(0, Math.min(1, (v - props.min) / span));
}

const valueFrac = computed(() => (props.value == null ? null : frac(props.value)));
const normalFrac = computed(() => (props.normal == null ? null : frac(props.normal)));
const limitZone = computed(() => {
  if (props.limit == null) return null;
  const f = frac(props.limit);
  return props.limitSide === "low" ? { left: 0, width: f } : { left: f, width: 1 - f };
});
const atLimit = computed(() => {
  if (props.value == null || props.limit == null) return false;
  return props.limitSide === "low" ? props.value <= props.limit : props.value >= props.limit;
});
const TICKS = [0, 0.25, 0.5, 0.75, 1];
</script>

<template>
  <div
    class="scale"
    role="meter"
    :aria-label="label"
    :aria-valuemin="min"
    :aria-valuemax="max"
    :aria-valuenow="value ?? undefined"
    :aria-valuetext="value == null ? 'no reading' : (valueText ?? String(value))"
  >
    <div class="track">
      <span
        v-if="limitZone"
        class="limit"
        :style="{ left: limitZone.left * 100 + '%', width: limitZone.width * 100 + '%' }"
      />
      <span
        v-if="valueFrac != null"
        class="fill"
        :class="{ hot: atLimit }"
        :style="{ width: valueFrac * 100 + '%' }"
      />
      <span
        v-if="normalFrac != null"
        class="normal"
        :style="{ left: normalFrac * 100 + '%' }"
        title="your normal"
      />
    </div>
    <div class="ticks" aria-hidden="true">
      <span v-for="t in TICKS" :key="t" :style="{ left: t * 100 + '%' }" />
    </div>
  </div>
</template>

<style scoped>
.scale {
  position: relative;
  width: 100%;
  padding-bottom: 5px;
}
.track {
  position: relative;
  height: 6px;
  border-radius: 1px;
  background: var(--c-bg4);
  overflow: visible;
}
.limit {
  position: absolute;
  top: 0;
  bottom: 0;
  background: var(--c-accent);
  opacity: 0.55;
}
.fill {
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  background: var(--c-ink1);
  border-radius: 1px;
}
.fill.hot {
  background: var(--c-accent);
}
.normal {
  position: absolute;
  top: -4px;
  width: 2px;
  height: 14px;
  margin-left: -1px;
  background: var(--c-ink0);
  box-shadow: 0 0 0 1.5px var(--c-bg2);
}
.ticks {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 4px;
}
.ticks span {
  position: absolute;
  width: 1px;
  height: 4px;
  background: var(--c-ink4);
}
.ticks span:last-child {
  margin-left: -1px;
}
</style>
