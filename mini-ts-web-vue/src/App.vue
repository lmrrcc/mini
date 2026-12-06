<script setup lang="ts">
import { onMounted, ref } from "vue";

import { displayAddressUsdt, displayPortfolioTotal } from "mini-ts-lib-price";

const props = defineProps<{
  apiBase: string;
  address: string;
  timestamp?: number;
  accessToken?: string;
}>();

const value = ref("…");
const total = ref("…");
const errorMessage = ref("");

onMounted(async () => {
  try {
    value.value = await displayAddressUsdt(props.apiBase, props.address, props.timestamp);
  } catch (error) {
    value.value = "error";
    errorMessage.value = error instanceof Error ? error.message : "error";
  }
});

onMounted(async () => {
  if (!props.accessToken) {
    return;
  }
  try {
    total.value = await displayPortfolioTotal(props.apiBase, props.accessToken, props.timestamp);
  } catch {
    total.value = "error";
  }
});
</script>

<template>
  <div data-testid="usdt-value">{{ value }}</div>
  <div v-if="accessToken" data-testid="portfolio-total">Total {{ total }}</div>
  <div v-if="errorMessage" data-testid="error-message">{{ errorMessage }}</div>
</template>
