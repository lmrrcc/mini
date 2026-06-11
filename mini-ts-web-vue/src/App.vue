<script setup lang="ts">
import { onMounted, ref } from "vue";

import { displayAddressUsdt } from "mini-ts-lib-price";

const props = defineProps<{
  apiBase: string;
  address: string;
  timestamp?: number;
}>();

const value = ref("…");
const errorMessage = ref("");

onMounted(async () => {
  try {
    value.value = await displayAddressUsdt(props.apiBase, props.address, props.timestamp);
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : "Could not load the USDT value.";
    value.value = errorMessage.value;
  }
});
</script>

<template>
  <div data-testid="usdt-value">{{ value }}</div>
  <div v-if="errorMessage" data-testid="error-message">{{ errorMessage }}</div>
</template>
