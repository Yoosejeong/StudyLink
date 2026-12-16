import { http } from './http';
import type { CategoryCode } from '$lib/constants/category';

export type AiSearchStatus =
	| 'RECOMMENDED'
	| 'SEARCH_RESULTS_ONLY'
	| 'NO_RESULT'
	| 'NEEDS_CLARIFICATION'
	| 'SEARCH_UNAVAILABLE';

export interface AiRecommendation {
	studyPostId: number;
	title: string;
	category: CategoryCode;
	reason: string | null;
}

export interface AiSearchResult {
	status: AiSearchStatus;
	message: string;
	recommendations: AiRecommendation[];
}

export type AiSearchOutcome =
	| { kind: 'ok'; data: AiSearchResult }
	| { kind: 'rate_limited'; retryAfterSeconds: number; message: string }
	| { kind: 'unavailable' }
	| { kind: 'unauthorized' }
	| { kind: 'not_enabled' }
	| { kind: 'error'; message: string };

export const AI_SEARCH_STATE_KEY = 'ai-search-state';
export const AI_SEARCH_MAX_LENGTH = 1000;
const DEFAULT_RETRY_AFTER = 60;

/** 빌드 시점 노출 플래그. local/dev 빌드에서만 true 로 설정한다. */
export const AI_SEARCH_ENABLED = import.meta.env.VITE_AI_SEARCH_ENABLED === 'true';

function parseRetryAfter(res: Response, body: any): number {
	const header = Number(res.headers.get('Retry-After'));
	if (Number.isFinite(header) && header > 0) return Math.ceil(header);
	const fromBody = Number(body?.result?.retryAfterSeconds);
	if (Number.isFinite(fromBody) && fromBody > 0) return Math.ceil(fromBody);
	return DEFAULT_RETRY_AFTER;
}

export async function searchStudiesWithAi(message: string): Promise<AiSearchOutcome> {
	let res: Response;
	try {
		res = await http.post('/api/ai/search', { message });
	} catch {
		return { kind: 'error', message: '네트워크 오류로 AI 검색에 실패했어요.' };
	}

	const body = await res.json().catch(() => null);

	if (res.ok) {
		const result = body?.result;
		if (body?.isSuccess && result?.status) {
			return {
				kind: 'ok',
				data: {
					status: result.status,
					message: result.message ?? '',
					recommendations: result.recommendations ?? []
				}
			};
		}
		return { kind: 'error', message: 'AI 검색 응답을 처리하지 못했어요.' };
	}

	switch (res.status) {
		case 401:
		case 403:
			return { kind: 'unauthorized' };
		case 404:
			return { kind: 'not_enabled' };
		case 429:
			return {
				kind: 'rate_limited',
				retryAfterSeconds: parseRetryAfter(res, body),
				message: body?.message ?? 'AI 검색 요청이 많아요.'
			};
		case 503:
			return { kind: 'unavailable' };
		default:
			return {
				kind: 'error',
				message: body?.message || `AI 검색에 실패했어요. (${res.status})`
			};
	}
}
