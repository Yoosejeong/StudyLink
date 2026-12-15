<script lang="ts">
	import { Sparkles } from 'lucide-svelte';
	import { CAT_LABEL } from '$lib/constants/category';
	import type { AiRecommendation } from '$lib/api/aiSearch';

	export let item: AiRecommendation;
	export let onSelect: (() => void) | undefined = undefined;
</script>

<a
	href={`/studies/${item.studyPostId}`}
	on:click={() => onSelect?.()}
	class="block w-full rounded-xl bg-white p-4 text-left shadow-md transition hover:shadow-lg focus:ring-2 focus:ring-gray-200 focus:outline-none"
>
	<div class="mb-3">
		<span class="inline-block rounded bg-indigo-100 px-2 py-1 text-xs text-indigo-800">
			{CAT_LABEL[item.category] ?? item.category}
		</span>
	</div>
	<h3 class="line-clamp-2 leading-tight font-semibold text-gray-900">{item.title}</h3>

	{#if item.reason}
		<div class="mt-4 rounded-lg bg-gray-50 p-3">
			<div class="mb-1 flex items-center gap-1.5 text-xs font-medium text-gray-500">
				<Sparkles size={14} aria-hidden="true" />
				추천 이유
			</div>
			<p class="text-sm leading-relaxed text-gray-700">{item.reason}</p>
		</div>
	{/if}
</a>
