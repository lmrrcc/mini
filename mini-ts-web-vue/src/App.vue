<script setup lang="ts">
import { onMounted, ref } from "vue";

import { type AddressDisplay, displayAddressUsdt } from "mini-ts-lib-price";

const props = defineProps<{
  apiBase: string;
  address: string;
  timestamp?: number;
}>();

const value = ref("…");
const display = ref<AddressDisplay>();
const errorMessage = ref("");

onMounted(async () => {
  try {
    display.value = await displayAddressUsdt(props.apiBase, props.address, props.timestamp);
    value.value = display.value.value;
  } catch (error) {
    value.value = "error";
    errorMessage.value = error instanceof Error ? error.message : "error";
  }
});
</script>

<template>
  <div data-testid="usdt-value">{{ value }}</div>
  <div v-if="display" data-testid="usdt-fee">Fee {{ display.fee }}</div>
  <div v-if="display" data-testid="usdt-net">Net {{ display.net }}</div>
  <div v-if="errorMessage" data-testid="error-message">{{ errorMessage }}</div>
</template>
