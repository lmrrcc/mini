<script setup lang="ts">
import { onMounted, ref } from "vue";

import { displayAddressUsdt } from "mini-ts-lib-price";

const props = defineProps<{
  apiBase: string;
  address: string;
  timestamp?: number;
}>();

const value = ref("…");
const change = ref<string>();
const errorMessage = ref("");

onMounted(async () => {
  try {
    const formatted = await displayAddressUsdt(props.apiBase, props.address, props.timestamp);
    value.value = formatted.value;
    change.value = formatted.change;
  } catch (error) {
    value.value = "error";
    errorMessage.value = error instanceof Error ? error.message : "error";
  }
});
</script>

<template>
  <div data-testid="usdt-value">{{ value }}</div>
  <div v-if="change" data-testid="usdt-change">{{ change }} since the day before</div>
  <div v-if="errorMessage" data-testid="error-message">{{ errorMessage }}</div>
</template>
