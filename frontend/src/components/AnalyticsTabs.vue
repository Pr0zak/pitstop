<script setup lang="ts">
// Analytics, Insights and the route Map were three sidebar entries answering
// overlapping questions. They are one destination now: this strip sits at the
// top of each and the sidebar shows Analytics only. Routes are unchanged so
// bookmarks keep working.
import { RouterLink, useRoute } from "vue-router";

const route = useRoute();
const TABS = [
  { to: "/analytics", label: "Charts" },
  { to: "/insights", label: "Insights" },
  { to: "/heatmap", label: "Map" },
];
</script>

<template>
  <nav class="atabs" aria-label="Analytics views">
    <RouterLink
      v-for="t in TABS"
      :key="t.to"
      :to="t.to"
      class="atab"
      :class="{ on: route.path === t.to }"
      :aria-current="route.path === t.to ? 'page' : undefined"
    >{{ t.label }}</RouterLink>
  </nav>
</template>

<style scoped>
.atabs {
  display: flex;
  gap: 0.25rem;
  border-bottom: 1px solid var(--c-line1);
  margin-bottom: 0.25rem;
}
.atab {
  padding: 0.55rem 0.9rem;
  min-height: 40px;
  display: inline-flex;
  align-items: center;
  color: var(--c-ink2);
  text-decoration: none;
  font-weight: 500;
  border-bottom: 2px solid transparent;
  margin-bottom: -1px;
}
.atab:hover {
  color: var(--c-ink0);
}
.atab.on {
  color: var(--c-ink0);
  border-bottom-color: var(--c-accent);
}
.atab:focus-visible {
  outline: none;
  box-shadow: var(--focus-ring);
  border-radius: var(--r-sm);
}
</style>
