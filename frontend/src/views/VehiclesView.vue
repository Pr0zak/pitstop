<script setup lang="ts">
import { computed, ref, useId, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useVehiclesStore } from "@/stores/vehicles";
import { useUnitsStore } from "@/stores/units";
import { fmtOdoKm, fmtInt } from "@/composables/useFormat";
import { agoLabel } from "@/composables/useNow";
import { Plus, Pencil, X } from "lucide-vue-next";
import * as api from "@/api/endpoints";
import type { Vehicle } from "@/api/types";
import ConfirmDialog from "@/components/ConfirmDialog.vue";
import StateCard from "@/components/StateCard.vue";
import { useModalA11y } from "@/composables/useModalA11y";
import { useToastStore, errMessage } from "@/stores/toast";
import { PSI_PER_KPA, kpaToPsi } from "@/lib/vehicleSignals";

const store = useVehiclesStore();
const units = useUnitsStore();
const route = useRoute();
const router = useRouter();
const toast = useToastStore();

const L_PER_GAL = 3.785411784;

// Fillup counts for the table. Newer backends put fillup_count on the
// vehicle row; otherwise one limit=1 list per vehicle reads X-Total-Count.
const fillupCounts = ref<Record<string, number>>({});
watch(
  () => store.vehicles.map((v) => v.id).join(","),
  async () => {
    const out: Record<string, number> = {};
    await Promise.all(
      store.vehicles.map(async (v) => {
        if (v.fillup_count != null) {
          out[v.id] = v.fillup_count;
          return;
        }
        try {
          out[v.id] = (await api.listFillups({ vehicle_id: v.id, limit: 1 })).total;
        } catch {
          /* leave blank */
        }
      }),
    );
    fillupCounts.value = out;
  },
  { immediate: true },
);

/** Dash-equivalent odometer (PCM reading minus the calibrated offset). */
function dashOdoKm(v: Vehicle): number | null {
  if (v.latest_odo_km == null) return null;
  return v.latest_odo_km - (v.odometer_offset_km ?? 0);
}

const KM_PER_MI = 1.609344;
const KM_TO_MI = (km: number) => km / KM_PER_MI;
const MI_TO_KM = (mi: number) => mi * KM_PER_MI;

/** `v-model.number` leaves the raw string in place when it doesn't parse, so a
 *  cleared numeric input arrives here as "" rather than undefined. Collapse
 *  every non-numeric shape to null — for the odometer offset that's meaningful:
 *  NULL means "not calibrated", which is distinct from a measured 0. */
function toNumOrNull(v: unknown): number | null {
  if (v === "" || v == null) return null;
  const n = Number(v);
  return Number.isFinite(n) ? n : null;
}

const showModal = ref(false);
const editing = ref<Vehicle | null>(null);

/** Distance unit for the odometer-offset input. Honours an explicit
 *  metric/imperial preference; under 'auto' it reads the vehicle being edited,
 *  because the units store's own auto-resolution follows the *selected*
 *  vehicle, which isn't necessarily the row whose modal is open. */
const editorImperial = computed<boolean>(() => {
  if (units.preference === "metric") return false;
  if (units.preference === "imperial") return true;
  const v = editing.value;
  if (!v) return units.resolved === "imperial";
  return v.dist_unit === 1 || v.fuel_unit === 1 || v.fuel_unit === 2;
});
const offsetUnit = computed(() => (editorImperial.value ? "mi" : "km"));
const tankUnit = computed(() => (editorImperial.value ? "gal" : "L"));
function litresToTankInput(l: number | null | undefined): number | undefined {
  if (l == null) return undefined;
  const v = editorImperial.value ? l / L_PER_GAL : l;
  return Math.round(v * 10) / 10;
}
function tankInputToLitres(raw: unknown): number | null {
  const n = toNumOrNull(raw);
  if (n == null) return null;
  return Math.round((editorImperial.value ? n * L_PER_GAL : n) * 100) / 100;
}

/** km (storage) → the offset input's display unit. undefined for an
 *  uncalibrated vehicle so the input renders blank rather than "0". */
function kmToOffsetInput(km: number | null | undefined): number | undefined {
  if (km == null) return undefined;
  const v = editorImperial.value ? KM_TO_MI(km) : km;
  return Math.round(v * 10) / 10;
}

/** The offset input's display unit → km (storage). */
function offsetInputToKm(raw: unknown): number | null {
  const n = toNumOrNull(raw);
  if (n == null) return null;
  const km = editorImperial.value ? MI_TO_KM(n) : n;
  return Math.round(km * 1000) / 1000;
}

const form = ref({
  name: "",
  slug: "",
  slug_touched: false,
  description: "",
  year: undefined as number | undefined,
  make: "",
  model: "",
  vin: "",
  fuelio_guid: "",
  active: true,
  purchase_price: undefined as number | undefined,
  purchase_date: "" as string,
  epa_mpg_combined: undefined as number | undefined,
  // Usable tank volume in the editor's unit (gal for imperial, L for
  // metric); stored as tank_capacity_l, which the hybrid fuel-level
  // estimator (migration 0017) reads. Converted on load and save.
  tank_capacity: undefined as number | undefined,
  redline_rpm: undefined as number | undefined,
  // Door-placard cold tire pressure in psi (stored kPa). Blank = not set.
  placard_front_psi: undefined as number | undefined,
  placard_rear_psi: undefined as number | undefined,
  // Odometer offset in the USER'S distance unit (see [editorImperial]) — the
  // column is km, so this is converted on load and on save. undefined = the
  // field is blank = "not calibrated" (stored as NULL), which is deliberately
  // distinct from a measured 0.
  odometer_offset: undefined as number | undefined,
});

// Placard pressure: entered in psi (as printed on the door jamb), stored kPa.
function kpaToPsiInput(kpa: number | null | undefined): number | undefined {
  return kpa == null ? undefined : Math.round(kpaToPsi(kpa) * 10) / 10;
}
function psiInputToKpa(psi: number | null | undefined | string): number | null {
  const n = toNumOrNull(psi);
  return n == null || !(n > 0) ? null : n / PSI_PER_KPA;
}

function slugify(s: string): string {
  return s
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, "-")
    .replace(/-{2,}/g, "-")
    .replace(/^-+|-+$/g, "");
}

function onNameInput() {
  if (!form.value.slug_touched) {
    form.value.slug = slugify(form.value.name);
  }
}
function onSlugInput() {
  form.value.slug_touched = true;
  form.value.slug = slugify(form.value.slug);
}
const submitError = ref<string | null>(null);
const submitting = ref(false);

function openCreate() {
  editing.value = null;
  form.value = {
    name: "",
    slug: "",
    slug_touched: false,
    description: "",
    year: undefined,
    make: "",
    model: "",
    vin: "",
    fuelio_guid: "",
    active: true,
    purchase_price: undefined,
    purchase_date: "",
    epa_mpg_combined: undefined,
    tank_capacity: undefined,
    redline_rpm: undefined,
    placard_front_psi: undefined,
    placard_rear_psi: undefined,
    odometer_offset: undefined,
  };
  showModal.value = true;
  submitError.value = null;
}

function openEdit(v: Vehicle) {
  editing.value = v;
  form.value = {
    name: v.name ?? "",
    slug: v.slug ?? "",
    slug_touched: true,
    description: v.description ?? "",
    year: v.year ?? undefined,
    make: v.make ?? "",
    model: v.model ?? "",
    vin: v.vin ?? "",
    fuelio_guid: v.fuelio_guid ?? "",
    active: v.active ?? true,
    purchase_price: v.purchase_price ?? undefined,
    purchase_date: v.purchase_date ?? "",
    epa_mpg_combined: v.epa_mpg_combined ?? undefined,
    tank_capacity: litresToTankInput(v.tank_capacity_l),
    redline_rpm: v.redline_rpm ?? undefined,
    placard_front_psi: kpaToPsiInput(v.tire_placard_front_kpa),
    placard_rear_psi: kpaToPsiInput(v.tire_placard_rear_kpa),
    odometer_offset: kmToOffsetInput(v.odometer_offset_km),
  };
  showModal.value = true;
  submitError.value = null;
}

async function submit() {
  submitError.value = null;
  submitting.value = true;
  try {
    const payload: Partial<Vehicle> = {
      name: form.value.name.trim(),
      slug: form.value.slug.trim() || undefined, // backend derives if blank
      description: form.value.description.trim() || null,
      year: form.value.year ?? null,
      make: form.value.make.trim() || null,
      model: form.value.model.trim() || null,
      vin: form.value.vin.trim() || null,
      fuelio_guid: form.value.fuelio_guid.trim() || null,
      active: form.value.active,
      purchase_price: form.value.purchase_price ?? null,
      purchase_date: form.value.purchase_date || null,
      epa_mpg_combined: form.value.epa_mpg_combined ?? null,
      tank_capacity_l: tankInputToLitres(form.value.tank_capacity),
      redline_rpm: toNumOrNull(form.value.redline_rpm),
      tire_placard_front_kpa: psiInputToKpa(form.value.placard_front_psi),
      tire_placard_rear_kpa: psiInputToKpa(form.value.placard_rear_psi),
      odometer_offset_km: offsetInputToKm(form.value.odometer_offset),
    };
    if (editing.value) {
      await api.updateVehicle(editing.value.id, payload);
    } else {
      await api.createVehicle(payload);
    }
    toast.success(`Saved ${payload.name}`);
    closeModal();
    await store.fetchVehicles();
  } catch (e: unknown) {
    submitError.value = errMessage(e, "save failed");
  } finally {
    submitting.value = false;
  }
}

// Modal a11y + ?edit=<id> deep link (Overview's "Add purchase price →").
const modalPanel = ref<HTMLElement | null>(null);
const modalTitleId = useId();
function closeModal() {
  showModal.value = false;
  if (route.query.edit) {
    const q = { ...route.query };
    delete q.edit;
    void router.replace({ query: q });
  }
}
useModalA11y(showModal, modalPanel, closeModal);
watch(
  [() => route.query.edit, () => store.vehicles.length],
  ([id]) => {
    const want = Array.isArray(id) ? id[0] : id;
    if (!want || showModal.value) return;
    const v = store.vehicles.find((x) => x.id === want || x.slug === want);
    if (v) openEdit(v);
  },
  { immediate: true },
);

// Delete vehicle — in-app confirm instead of native window.confirm/alert.
const deleteTarget = ref<Vehicle | null>(null);
const deleteBusy = ref(false);
const deleteError = ref<string | null>(null);
function requestRemove(v: Vehicle) {
  deleteTarget.value = v;
  deleteError.value = null;
}
async function confirmRemove() {
  const v = deleteTarget.value;
  if (!v) return;
  deleteBusy.value = true;
  deleteError.value = null;
  try {
    await api.deleteVehicle(v.id);
    deleteTarget.value = null;
    await store.fetchVehicles();
  } catch (e: unknown) {
    deleteError.value = e instanceof Error ? e.message : "delete failed";
  } finally {
    deleteBusy.value = false;
  }
}
</script>

<template>
  <div class="vehicles">
    <header class="head">
      <h1>Vehicles</h1>
      <button class="primary" type="button" @click="openCreate">
        <Plus :size="14" aria-hidden="true" /> Add vehicle
      </button>
    </header>

    <StateCard v-if="store.loading && store.vehicles.length === 0" state="loading" title="Loading vehicles…" />
    <StateCard v-else-if="store.error" state="error" :message="store.error" @retry="store.fetchVehicles().catch(() => {})" />
    <StateCard v-else-if="store.vehicles.length === 0" state="empty" title="No vehicles yet." message="Add one to get started." />
    <div v-else class="card no-pad">
      <div class="table-scroll">
      <table class="data stack-sm">
        <thead>
          <tr>
            <th>Name</th>
            <th>Year / make / model</th>
            <th class="num">Odometer</th>
            <th class="num">Fill-ups</th>
            <th>Last seen</th>
            <th>Status</th>
            <th><span class="sr-only">Actions</span></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="v in store.vehicles" :key="v.id" class="clickable" @click="openEdit(v)">
            <td data-l="Name">
              <button type="button" class="name-btn" :aria-label="`Edit ${v.name}`" @click.stop="openEdit(v)">
                {{ v.name }}
              </button>
            </td>
            <td data-l="Vehicle">{{ [v.year, v.make, v.model].filter(Boolean).join(" ") || "—" }}</td>
            <td class="num" data-l="Odometer">{{ fmtOdoKm(dashOdoKm(v)) }}</td>
            <td class="num" data-l="Fill-ups">{{ fillupCounts[v.id] != null ? fmtInt(fillupCounts[v.id]) : "—" }}</td>
            <td data-l="Last seen">{{ v.last_seen_at ? agoLabel(Date.parse(v.last_seen_at)) : "never" }}</td>
            <td data-l="Status">
              <span class="badge" :class="v.active === false ? '' : 'success'">
                {{ v.active === false ? "archived" : "active" }}
              </span>
            </td>
            <td class="actions">
              <button class="ghost" type="button" :aria-label="`Edit ${v.name}`" title="Edit" @click.stop="openEdit(v)">
                <Pencil :size="14" />
              </button>
              <button class="ghost" type="button" :aria-label="`Delete ${v.name}`" title="Delete" @click.stop="requestRemove(v)">
                <X :size="14" />
              </button>
            </td>
          </tr>
        </tbody>
      </table>
      </div>
    </div>

    <Teleport to="body">
      <div v-if="showModal" class="modal-mask" @click.self="closeModal">
        <div ref="modalPanel" class="modal" role="dialog" aria-modal="true" :aria-labelledby="modalTitleId">
          <header class="m-head">
            <h3 :id="modalTitleId">{{ editing ? `Edit ${editing.name}` : "New vehicle" }}</h3>
            <button class="ghost" type="button" aria-label="Close" @click="closeModal">
              <X :size="14" />
            </button>
          </header>
          <form @submit.prevent="submit">
            <fieldset>
              <legend>Identity</legend>
              <label>
                Name
                <input v-model="form.name" required autofocus @input="onNameInput" />
              </label>
              <label>
                Slug
                <input
                  v-model="form.slug"
                  placeholder="auto-derived from name"
                  pattern="[a-z0-9_-]+"
                  @input="onSlugInput"
                />
                <small class="muted">
                  Lowercase letters, digits, <code>_</code>, <code>-</code>. The WiCAN topic
                  prefix (<code>wican/&lt;slug&gt;/…</code>).
                </small>
              </label>
              <label>Description<input v-model="form.description" /></label>
              <div class="grid">
                <label>Year<input type="number" v-model.number="form.year" /></label>
                <label>Make<input v-model="form.make" /></label>
                <label>Model<input v-model="form.model" /></label>
              </div>
              <div class="grid two">
                <label>VIN<input v-model="form.vin" autocomplete="off" /></label>
                <label>Fuelio GUID<input v-model="form.fuelio_guid" /></label>
              </div>
              <label class="cb">
                <input type="checkbox" v-model="form.active" /> Active (unticked = archived)
              </label>
            </fieldset>

            <fieldset>
              <legend>Ownership</legend>
              <div class="grid two">
                <label>
                  Purchase price ($)
                  <input type="number" step="0.01" v-model.number="form.purchase_price" placeholder="0.00" />
                  <small class="muted">Drives the lifetime cost-per-distance tile.</small>
                </label>
                <label>
                  Purchase date
                  <input type="date" v-model="form.purchase_date" />
                </label>
              </div>
            </fieldset>

            <fieldset>
              <legend>Calibration</legend>
              <div class="grid two">
                <label>
                  Tank capacity ({{ tankUnit }})
                  <input type="number" step="0.1" v-model.number="form.tank_capacity" :placeholder="tankUnit === 'gal' ? 'e.g. 19.5' : 'e.g. 74'" />
                  <small class="muted">Usable volume. Feeds the fuel-level estimate and range.</small>
                </label>
                <label>
                  Redline (rpm)
                  <input type="number" step="100" min="1000" max="20000" v-model.number="form.redline_rpm" placeholder="6500" />
                  <small class="muted">Scales the Live RPM gauge. Blank = 6,500.</small>
                </label>
                <label>
                  Tire placard, front (psi)
                  <input type="number" step="0.5" min="8" max="145" v-model.number="form.placard_front_psi" placeholder="e.g. 35" />
                  <small class="muted">Door-jamb cold pressure. Baseline on tire charts; blank hides it.</small>
                </label>
                <label>
                  Tire placard, rear (psi)
                  <input type="number" step="0.5" min="8" max="145" v-model.number="form.placard_rear_psi" placeholder="e.g. 35" />
                  <small class="muted">Usually the same as the front.</small>
                </label>
                <label>
                  EPA combined (US mpg)
                  <input type="number" step="0.1" v-model.number="form.epa_mpg_combined" placeholder="e.g. 23" />
                  <small class="muted">Reference line on the economy chart.</small>
                </label>
                <label>
                  Odometer offset ({{ offsetUnit }})
                  <input
                    type="number"
                    step="0.1"
                    v-model.number="form.odometer_offset"
                    :placeholder="editorImperial ? 'e.g. 32' : 'e.g. 51'"
                  />
                  <small class="muted">
                    OBD odometer minus the dash reading — the engine computer and cluster keep
                    separate counters. Negative if OBD reads low; blank if not measured.
                  </small>
                </label>
              </div>
            </fieldset>
            <p v-if="submitError" class="error" role="alert">{{ submitError }}</p>
            <div class="m-actions">
              <button type="button" @click="closeModal">Cancel</button>
              <button type="submit" class="primary" :disabled="submitting">
                {{ submitting ? "Saving…" : "Save" }}
              </button>
            </div>
          </form>
        </div>
      </div>
    </Teleport>

    <ConfirmDialog
      :open="deleteTarget != null"
      :title="deleteTarget ? `Delete vehicle “${deleteTarget.name}”?` : 'Delete vehicle?'"
      :message="deleteError ? deleteError : 'This cannot be undone.'"
      confirm-label="Delete"
      tone="danger"
      :busy="deleteBusy"
      @confirm="confirmRemove"
      @cancel="deleteTarget = null"
    />
  </div>
</template>

<style scoped>
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 1rem;
}
.head .primary {
  display: inline-flex;
  align-items: center;
  gap: 0.35rem;
}
.no-pad {
  padding: 0;
  overflow: hidden;
}
.actions {
  display: flex;
  gap: 0.3rem;
  justify-content: flex-end;
}
.modal-mask {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.55);
  z-index: 100;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 1rem;
}
.modal {
  background: var(--c-surface);
  border: 1px solid var(--c-border);
  border-radius: var(--r-lg);
  width: 100%;
  max-width: 600px;
  padding: 1.2rem;
  max-height: calc(100vh - 2rem);
  overflow-y: auto;
}
fieldset {
  border: 1px solid var(--c-line0);
  border-radius: var(--r-md);
  padding: 0.6rem 0.8rem 0.2rem;
  margin: 0 0 0.8rem;
}
legend {
  padding: 0 0.35rem;
  font-size: 11px;
  font-weight: 500;
  color: var(--c-ink3);
}
.table-scroll {
  overflow-x: auto;
}
.name-btn {
  background: none;
  border: 0;
  padding: 0;
  font-weight: 600;
  color: var(--c-ink0);
}
.name-btn:hover:not(:disabled) {
  background: none;
  text-decoration: underline;
}
.m-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 0.8rem;
}
form label {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
  margin-bottom: 0.7rem;
  font-size: var(--fs-sm);
  color: var(--c-muted);
}
form label.cb {
  flex-direction: row;
  align-items: center;
  gap: 0.4rem;
}
.grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 0 0.6rem;
}
.grid.two {
  grid-template-columns: repeat(2, 1fr);
}
@media (max-width: 560px) {
  .grid,
  .grid.two {
    grid-template-columns: 1fr;
  }
}
.error {
  color: var(--c-danger);
  margin: 0.5rem 0;
}
.m-actions {
  display: flex;
  justify-content: flex-end;
  gap: 0.5rem;
  margin-top: 0.8rem;
}
</style>
