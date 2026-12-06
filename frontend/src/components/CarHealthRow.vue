<script setup lang="ts">
// One-line answer to "is anything wrong with the car?" for the Overview:
// trouble codes, tires, oil life and service due, each a status and a link to
// its page. It used to take four pages to answer, and the tire slow-leak flag
// lived only on Analytics while Overview said all four tires looked good.
//
// A signal whose request is pending or failed reads "—" / "couldn't load",
// never as a clean bill of health.
import { computed, type Ref } from "vue";
import { RouterLink } from "vue-router";
import { AlertTriangle, Gauge, Droplet, Wrench } from "lucide-vue-next";
import * as api from "@/api/endpoints";
import { useAsync } from "@/composables/useAsync";
import { useVehiclesStore } from "@/stores/vehicles";
import { OIL_LIFE_METRIC, oilLifeStatus } from "@/lib/vehicleSignals";

const props = defineProps<{ vehicleId: string | null }>();
const vehicles = useVehiclesStore();
const vid = computed(() => props.vehicleId);

const dtcsQ = useAsync(
  () => (vid.value ? api.listDtcs(vid.value, true) : Promise.resolve(null)),
  [vid],
);
const remindersQ = useAsync(
  () => (vid.value ? api.listReminders(vid.value) : Promise.resolve(null)),
  [vid],
);
const tiresQ = useAsync(
  () => (vid.value ? api.getTireAnalytics(vid.value, 90) : Promise.resolve(null)),
  [vid],
);

type Status = "ok" | "warn" | "bad" | "unknown";
interface Signal {
  key: string;
  label: string;
  status: Status;
  detail: string;
  to: string;
  icon: typeof AlertTriangle;
}

function pending(q: { loading: Ref<boolean>; error: Ref<string | null> }): string {
  return q.error.value ? "couldn't load" : "—";
}

const CORNER = { fl: "front left", fr: "front right", rl: "rear left", rr: "rear right" } as const;

const signals = computed<Signal[]>(() => {
  const out: Signal[] = [];

  const dtcs = dtcsQ.data.value;
  out.push({
    key: "codes",
    label: "Trouble codes",
    icon: AlertTriangle,
    to: "/dtcs",
    ...(dtcs == null || dtcsQ.error.value
      ? { status: "unknown" as Status, detail: pending(dtcsQ) }
      : dtcs.length === 0
        ? { status: "ok" as Status, detail: "none active" }
        : { status: "bad" as Status, detail: `${dtcs.length} active` }),
  });

  const t = tiresQ.data.value;
  let tire: { status: Status; detail: string };
  if (t == null || tiresQ.error.value) tire = { status: "unknown", detail: pending(tiresQ) };
  else if (!t.has_data) tire = { status: "unknown", detail: "no readings" };
  else {
    const under = t.corners.filter((c) => c.under_inflated);
    const leak = t.corners.filter((c) => c.possible_slow_leak);
    const low = t.corners.filter((c) => c.below_spec);
    if (under.length)
      tire = { status: "bad", detail: `${under.map((c) => CORNER[c.corner]).join(", ")} under-inflated` };
    else if (leak.length)
      tire = { status: "warn", detail: `${leak.map((c) => CORNER[c.corner]).join(", ")} possible slow leak` };
    else if (low.length)
      tire = { status: "warn", detail: `${low.map((c) => CORNER[c.corner]).join(", ")} below placard` };
    else tire = { status: "ok", detail: "pressures normal" };
  }
  out.push({ key: "tires", label: "Tires", icon: Gauge, to: "/analytics#tires", ...tire });

  const e = vehicles.selectedVehicle?.latest?.[OIL_LIFE_METRIC];
  const pct = e?.value_num == null ? null : Number(e.value_num);
  const os = oilLifeStatus(pct);
  out.push({
    key: "oil",
    label: "Oil life",
    icon: Droplet,
    to: "/maintenance",
    ...(os === "none"
      ? { status: "unknown" as Status, detail: "No reading yet" }
      : {
          status: (os === "due_now" ? "bad" : os === "due_soon" ? "warn" : "ok") as Status,
          detail: `${Math.round(pct as number)}%${os === "due_now" ? ", change due now" : os === "due_soon" ? ", change due soon" : ""}`,
        }),
  });

  const r = remindersQ.data.value;
  out.push({
    key: "service",
    label: "Service",
    icon: Wrench,
    to: "/maintenance",
    ...(r == null || remindersQ.error.value
      ? { status: "unknown" as Status, detail: pending(remindersQ) }
      : r.overdue.length > 0
        ? { status: "warn" as Status, detail: `${r.overdue.length} overdue` }
        : os === "due_now" || os === "due_soon"
          // The Minder's oil call is service too: never "nothing due" beside
          // an oil change due soon.
          ? { status: "warn" as Status, detail: os === "due_now" ? "oil change due now" : "oil change due soon" }
          : { status: "ok" as Status, detail: r.upcoming.length ? `${r.upcoming.length} coming up` : "nothing due" }),
  });

  return out;
});

const STATUS_WORD: Record<Status, string> = {
  ok: "OK",
  warn: "Watch",
  bad: "Needs attention",
  unknown: "Unknown",
};
</script>

<template>
  <section class="health" aria-label="Car health">
    <RouterLink
      v-for="s in signals"
      :key="s.key"
      :to="s.to"
      class="sig"
      :class="s.status"
    >
      <component :is="s.icon" :size="16" class="ico" aria-hidden="true" />
      <span class="txt">
        <span class="lbl">{{ s.label }}</span>
        <span class="det">
          <span class="sr-only">{{ STATUS_WORD[s.status] }}: </span>{{ s.detail }}
        </span>
      </span>
    </RouterLink>
  </section>
</template>

<style scoped>
.health {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 0.7rem;
}
@media (max-width: 900px) {
  .health {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
.sig {
  display: flex;
  align-items: flex-start;
  gap: 0.6rem;
  padding: 0.7rem 0.85rem;
  border: 1px solid var(--c-line0);
  border-radius: var(--r-md);
  background: var(--c-bg2);
  color: var(--c-ink1);
  text-decoration: none;
  min-height: 44px;
}
.sig:hover {
  background: var(--c-bg3);
}
.sig:focus-visible {
  outline: none;
  box-shadow: var(--focus-ring);
}
.ico {
  flex: none;
  margin-top: 2px;
  color: var(--c-ink2);
}
.txt {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.lbl {
  font-size: var(--fs-sm);
  color: var(--c-ink2);
}
.det {
  font-size: var(--fs-base);
  font-weight: 500;
}
/* State is carried by the icon colour, a full border and the words, never
   colour alone. */
.sig.ok .ico {
  color: var(--c-success);
}
.sig.warn {
  border-color: rgba(255, 176, 32, 0.45);
}
.sig.warn .ico,
.sig.warn .det {
  color: var(--c-warn);
}
.sig.bad {
  border-color: rgba(255, 58, 46, 0.5);
  background: var(--c-danger-soft);
}
.sig.bad .ico,
.sig.bad .det {
  color: var(--c-danger);
}
.sig.unknown .det {
  color: var(--c-ink2);
}
</style>
