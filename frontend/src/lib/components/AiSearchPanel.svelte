<script lang="ts">
	import { onDestroy, onMount } from 'svelte';
	import { goto } from '$app/navigation';
	import {
		Search,
		Loader2,
		Sparkles,
		PencilLine,
		SearchCheck,
		ListChecks,
		Lightbulb
	} from 'lucide-svelte';
	import { isLoggedIn } from '$lib/stores/auth';
	import {
		searchStudiesWithAi,
		AI_SEARCH_MAX_LENGTH,
		type AiSearchResult
	} from '$lib/api/aiSearch';
	import AiRecommendationCard from './AiRecommendationCard.svelte';
	import { AI_SEARCH_STATE_KEY } from '$lib/api/aiSearch';

	/** 일반 검색으로 전환 요청, 404 시 AI 모드 비활성화 요청 */
	export let onSwitchToGeneral: () => void;
	export let onNotEnabled: () => void;

	type View =
		| { type: 'idle' }
		| { type: 'result'; data: AiSearchResult }
		| { type: 'login' }
		| { type: 'unavailable' }
		| { type: 'error'; message: string };

	let message = '';
	let loading = false;
	let view: View = { type: 'idle' };
	let cooldown = 0; // 429 재시도까지 남은 초
	let cooldownMessage = '';
	let timer: ReturnType<typeof setInterval> | null = null;

	$: trimmed = message.trim();
	$: canSubmit = trimmed.length > 0 && !loading && cooldown === 0;
	$: if (!$isLoggedIn && view.type !== 'login' && view.type !== 'idle') view = { type: 'login' };

	function startCooldown(seconds: number) {
		stopTimer();
		cooldown = seconds;
		timer = setInterval(() => {
			cooldown -= 1;
			if (cooldown <= 0) {
				cooldown = 0;
				stopTimer();
			}
		}, 1000);
	}

	function stopTimer() {
		if (timer) clearInterval(timer);
		timer = null;
	}

	onDestroy(stopTimer);

	// 상세 페이지에서 뒤로가기로 돌아왔을 때 결과를 복원 (탭 sessionStorage, 1회성)
	function saveState() {
		if (view.type !== 'result') return;
		try {
			sessionStorage.setItem(
				AI_SEARCH_STATE_KEY,
				JSON.stringify({
					message,
					data: view.data,
					scrollY: window.scrollY,
					historyIndex: history.state?.['sveltekit:history'] ?? null
				})
			);
		} catch {}
	}

	onMount(() => {
		try {
			const raw = sessionStorage.getItem(AI_SEARCH_STATE_KEY);
			if (!raw) return;
			sessionStorage.removeItem(AI_SEARCH_STATE_KEY);
			const saved = JSON.parse(raw) as { message: string; data: AiSearchResult; scrollY?: number };
			if (!saved?.data?.status) return;
			message = saved.message ?? '';
			view = { type: 'result', data: saved.data };
			const y = saved.scrollY ?? 0;
			requestAnimationFrame(() =>
				requestAnimationFrame(() => window.scrollTo({ top: y, left: 0, behavior: 'auto' }))
			);
		} catch {}
	});

	function formatWait(sec: number) {
		if (sec < 60) return `${sec}초`;
		const m = Math.ceil(sec / 60);
		return sec % 60 === 0 ? `${sec / 60}분` : `약 ${m}분`;
	}

	async function submit() {
		if (loading || cooldown > 0 || trimmed.length === 0) return;
		if (!$isLoggedIn) {
			view = { type: 'login' };
			return;
		}

		loading = true;
		try {
			const outcome = await searchStudiesWithAi(trimmed);
			switch (outcome.kind) {
				case 'ok':
					view = { type: 'result', data: outcome.data };
					break;
				case 'rate_limited':
					cooldownMessage = outcome.message;
					startCooldown(outcome.retryAfterSeconds);
					view = { type: 'idle' };
					break;
				case 'unavailable':
					view = { type: 'unavailable' };
					break;
				case 'unauthorized':
					view = { type: 'login' };
					break;
				case 'not_enabled':
					onNotEnabled();
					break;
				default:
					view = { type: 'error', message: outcome.message };
			}
		} finally {
			loading = false;
		}
	}

	const EXAMPLES = [
		'Spring Boot로 백엔드 프로젝트를 하고 싶어',
		'코딩테스트를 같이 준비할 사람을 찾고 있어',
		'정보처리기사 실기를 함께 공부하고 싶어'
	];

	const STEPS = [
		{
			no: '01',
			icon: PencilLine,
			title: '원하는 공부 입력',
			desc: '관심 분야나 목표를 자유롭게 설명해요.'
		},
		{
			no: '02',
			icon: SearchCheck,
			title: '스터디 탐색',
			desc: '입력한 내용과 관련된 모집글을 검색해요.'
		},
		{
			no: '03',
			icon: ListChecks,
			title: '추천 결과 확인',
			desc: '추천 이유와 함께 스터디를 비교해 보세요.'
		}
	];

	let inputEl: HTMLInputElement;

	// 예시 문장은 입력창에 채우기만 하고 검색은 실행하지 않는다
	function fillExample(text: string) {
		message = text;
		inputEl?.focus();
	}

	function clearMessage() {
		message = '';
		inputEl?.focus();
	}

	// 입력을 모두 지우면 이전 결과/오류를 비우고 초기 안내 화면으로 돌아간다
	$: if (
		trimmed.length === 0 &&
		!loading &&
		(view.type === 'result' || view.type === 'error' || view.type === 'unavailable')
	) {
		view = { type: 'idle' };
	}

	function onKeydown(e: KeyboardEvent) {
		// 한글 IME 조합 중 Enter 는 무시
		if (e.key === 'Enter' && !e.isComposing) {
			e.preventDefault();
			submit();
		}
	}
</script>

<div>
	<div
		class="flex w-full items-center gap-3 rounded-[10px] border border-[#E1E5EA] bg-white px-4 py-3 sm:px-5"
	>
		<button
			type="button"
			on:click={submit}
			disabled={!canSubmit}
			aria-label="AI 추천 검색"
			class="shrink-0 text-gray-500 hover:text-[#252A32] disabled:cursor-not-allowed disabled:text-gray-300"
		>
			{#if loading}
				<Loader2 size={20} class="animate-spin" aria-hidden="true" />
			{:else}
				<Search size={20} aria-hidden="true" />
			{/if}
		</button>
		<input
			type="text"
			bind:this={inputEl}
			bind:value={message}
			on:keydown={onKeydown}
			maxlength={AI_SEARCH_MAX_LENGTH}
			disabled={loading}
			placeholder="예: Spring Boot로 백엔드 프로젝트를 하고 싶어"
			aria-label="AI 스터디 추천 질문"
			class="min-w-0 flex-1 border-0 bg-transparent py-1 text-[#252A32] shadow-none ring-0 placeholder:text-gray-500 focus:border-0 focus:ring-0 focus:outline-none"
		/>
		{#if message.length > 0 && !loading}
			<button
				type="button"
				on:click={clearMessage}
				aria-label="입력 지우기"
				class="shrink-0 px-1 py-2 text-sm text-gray-500 hover:text-[#252A32]">지우기</button
			>
		{/if}
	</div>

	<div class="mt-6" aria-live="polite">
		{#if loading}
			<div class="flex items-center justify-center gap-2 py-12 text-sm text-gray-500">
				<Loader2 size={18} class="animate-spin" aria-hidden="true" />
				추천 스터디를 찾는 중이에요…
			</div>
		{:else if cooldown > 0}
			<div class="rounded-lg border border-[#E2E5E9] bg-white p-4 text-sm text-gray-700">
				{cooldownMessage || 'AI 검색 요청이 많아요.'}
				<strong class="font-semibold">{formatWait(cooldown)}</strong> 후 다시 시도해 주세요.
			</div>
		{:else if view.type === 'login'}
			<div class="rounded-lg border border-[#E2E5E9] bg-white p-6 text-center">
				<p class="text-gray-700">AI 스터디 추천은 로그인 후 이용할 수 있어요.</p>
				<button
					type="button"
					on:click={() => goto('/auth')}
					class="mt-4 rounded-lg bg-[#252A32] px-5 py-2 text-sm font-medium text-white hover:opacity-90"
					>로그인하기</button
				>
			</div>
		{:else if view.type === 'unavailable'}
			<div class="rounded-lg border border-[#E2E5E9] bg-white p-6 text-center">
				<p class="text-gray-700">AI 검색을 일시적으로 이용할 수 없어요.</p>
				<p class="mt-1 text-sm text-gray-500">잠시 후 다시 시도하거나 일반 검색을 이용해 주세요.</p>
				<button
					type="button"
					on:click={onSwitchToGeneral}
					class="mt-4 rounded-lg border border-gray-300 bg-white px-5 py-2 text-sm font-medium text-gray-700 hover:bg-gray-50"
					>일반 검색으로 이동</button
				>
			</div>
		{:else if view.type === 'error'}
			<div class="rounded-lg border border-red-200 bg-red-50 p-4 text-sm text-red-700" role="alert">
				{view.message}
			</div>
		{:else if view.type === 'result'}
			{@const data = view.data}
			{#if data.status === 'NO_RESULT'}
				<div class="py-12 text-center text-gray-500">
					<p>조건에 맞는 스터디가 없어요.</p>
					<button
						type="button"
						on:click={onSwitchToGeneral}
						class="mt-3 text-sm text-[#252A32] underline">일반 검색으로 찾아보기</button
					>
				</div>
			{:else if data.status === 'SEARCH_UNAVAILABLE'}
				<div class="py-12 text-center text-gray-500" role="alert">
					<p>{data.message}</p>
					<button
						type="button"
						on:click={onSwitchToGeneral}
						class="mt-3 text-sm text-[#252A32] underline">일반 검색으로 찾아보기</button
					>
				</div>
			{:else if data.status === 'NEEDS_CLARIFICATION'}
				<div class="rounded-lg border border-[#E2E5E9] bg-white p-4 text-sm text-gray-700">
					{data.message}
				</div>
			{:else}
				<p class="mb-4 text-sm text-gray-600">{data.message}</p>
				{#if data.recommendations.length === 0}
					<div class="py-12 text-center text-gray-500">표시할 스터디가 없어요.</div>
				{:else}
					<div class="grid grid-cols-1 gap-6 md:grid-cols-2 lg:grid-cols-3">
						{#each data.recommendations as item (item.studyPostId)}
							<AiRecommendationCard {item} onSelect={saveState} />
						{/each}
					</div>
				{/if}
			{/if}
		{/if}
	</div>

	{#if view.type === 'idle' && !loading}
		<section class="mt-10 sm:mt-12" aria-label="AI 스터디 추천 안내">
			<span
				class="inline-flex items-center gap-1.5 rounded-full bg-[#EAF1FF] px-3 py-1 text-xs font-semibold text-[#0060FF]"
			>
				<Sparkles size={13} class="text-[#39D39B]" aria-hidden="true" />
				AI 스터디 추천
			</span>
			<h2
				class="mt-4 text-[22px] leading-tight font-bold tracking-tight text-[#071A3D] min-[400px]:text-[26px] sm:text-[32px]"
			>
				어떤 스터디를 <span class="text-[#0060FF]">찾고 있나요?</span>
			</h2>
			<p class="mt-3 max-w-xl text-[15px] leading-relaxed text-[#778190] sm:text-base">
				관심 있는 분야나 목표를 이야기해 주세요. 나에게 맞는 스터디를 찾아드릴게요.
			</p>

			<div class="mt-8">
				<p class="mb-3 text-sm font-medium text-[#252A32]">이렇게 검색해 보세요</p>
				<div class="flex flex-wrap gap-2.5">
					{#each EXAMPLES as example}
						<button
							type="button"
							on:click={() => fillExample(example)}
							class="rounded-[10px] border border-transparent bg-[#F5F6F8] px-4 py-2.5 text-left text-sm text-gray-700 transition hover:border-[#0060FF]/30 hover:bg-[#EAF1FF] hover:text-[#0060FF] focus:ring-2 focus:ring-[#0060FF]/30 focus:outline-none"
							>“{example}”</button
						>
					{/each}
				</div>
			</div>

			<div class="mt-10 rounded-2xl bg-[#F8F9FB] p-6 sm:p-8">
				<h3 class="flex items-center gap-2 text-lg font-bold text-[#252A32]">
					<Lightbulb size={20} class="text-[#0060FF]" aria-hidden="true" />
					AI 스터디 추천 활용 방법
				</h3>
				<p class="mt-2 text-sm leading-relaxed text-[#778190] sm:text-[15px]">
					정확한 모집글 제목을 몰라도 괜찮아요. 관심 기술, 공부 목표, 함께하고 싶은 활동을
					자연스럽게 입력해 보세요.
				</p>
				<ol class="mt-6 grid grid-cols-1 gap-3 sm:grid-cols-3 sm:gap-4">
					{#each STEPS as step}
						<li class="rounded-xl border border-[#E8EAEE] bg-white p-4">
							<div class="flex items-center gap-2.5">
								<span
									class="flex size-8 items-center justify-center rounded-lg bg-[#EAF1FF] text-[#0060FF]"
								>
									<svelte:component this={step.icon} size={16} aria-hidden="true" />
								</span>
								<span class="text-xs font-bold tracking-wide text-[#778190]">{step.no}</span>
							</div>
							<div class="mt-3 text-[15px] font-bold text-[#252A32]">{step.title}</div>
							<div class="mt-1 text-sm leading-relaxed text-[#778190]">{step.desc}</div>
						</li>
					{/each}
				</ol>
			</div>
		</section>
	{/if}
</div>
