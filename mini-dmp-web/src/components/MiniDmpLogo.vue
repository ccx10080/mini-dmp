<template>
  <svg :width="size" :height="size" viewBox="0 0 64 64" fill="none" xmlns="http://www.w3.org/2000/svg">
    <defs>
      <linearGradient id="dmpGrad" x1="8" y1="8" x2="56" y2="56" gradientUnits="userSpaceOnUse">
        <stop offset="0%" stop-color="#165DFF" />
        <stop offset="100%" stop-color="#0FC6C2" />
      </linearGradient>
    </defs>
    <polygon points="32,6 54,18.5 54,45.5 32,58 10,45.5 10,18.5" stroke="url(#dmpGrad)" stroke-width="2.5" fill="url(#dmpGrad)" fill-opacity="0.1" />
    <polygon points="32,16 48,25 32,34 16,25" fill="url(#dmpGrad)" fill-opacity="0.72" />
    <polygon points="32,26 48,35 32,44 16,35" fill="url(#dmpGrad)" fill-opacity="0.45" />
    <line x1="32" y1="34" x2="32" y2="58" stroke="url(#dmpGrad)" stroke-width="2" />
    <line x1="10" y1="18.5" x2="32" y2="31" stroke="url(#dmpGrad)" stroke-width="1.8" stroke-opacity="0.7" />
    <line x1="54" y1="18.5" x2="32" y2="31" stroke="url(#dmpGrad)" stroke-width="1.8" stroke-opacity="0.7" />
  </svg>
</template>

<script setup lang="ts">
withDefaults(defineProps<{ size?: number }>(), { size: 28 });
</script>
