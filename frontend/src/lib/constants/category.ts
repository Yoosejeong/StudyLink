export type CategoryCode =
	| 'BACKEND'
	| 'FRONTEND'
	| 'MOBILE'
	| 'DATA_AI'
	| 'CLOUD_DEVOPS'
	| 'ALGORITHM_CS'
	| 'GAME'
	| 'CERT';

export const CAT_LABEL: Record<CategoryCode, string> = {
	BACKEND: '백엔드',
	FRONTEND: '프론트엔드',
	MOBILE: '모바일',
	DATA_AI: '데이터·AI',
	CLOUD_DEVOPS: '클라우드·DevOps',
	ALGORITHM_CS: '알고리즘·CS',
	GAME: '게임·그래픽',
	CERT: '자격증'
};
