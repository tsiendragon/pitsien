/**
 * Types for the plain-JS BM25 ranker (`bm25.mjs`, copied verbatim from the validated probe).
 */
export interface RankDocument {
	name: string;
	text: string;
	namespaceText?: string;
}

export interface RankMatch {
	name: string;
	score: number;
}

export function tokenize(text: string): string[];

export class Bm25Ranker {
	constructor(options?: { k1?: number; b?: number });
	rank(query: string, documents: RankDocument[], limit: number): RankMatch[];
}

export const TOOL_SEARCH_TOOL_NAME: string;
export const DEFAULT_TOOL_SEARCH_LIMIT: number;