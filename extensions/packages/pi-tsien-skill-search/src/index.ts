/**
 * `search_skills`: BM25 retrieval over skill name and bilingual description.
 *
 * Skills are not declared to the model up front; the model searches by task intent and then reads
 * the returned SKILL.md. Only the name and the description are indexed, never the body.
 */
import type { ExtensionAPI } from "@earendil-works/pi-coding-agent";
import { Type } from "typebox";
import { loadSkills, searchSkills, type SkillMatch } from "./loader.ts";

export const DEFAULT_SKILL_SEARCH_LIMIT = 3;

export const SKILL_SEARCH_DESCRIPTION = [
	"Search available skills by task intent. Query should be YOUR CURRENT UNDERSTANDING of the task, not a verbatim copy of the user's message.",
	"Use mixed Chinese and English keywords, e.g. '不等式 反例 refute', '证明 迭代 复审 proof loop'.",
	"Returns top-3 matches with file paths. Read the SKILL.md file to load the full instructions before using a skill.",
	"Do NOT search for skill content - only name and description are indexed.",
].join("\n\n");

export const skillSearchSchema = Type.Object({
	query: Type.String({
		description: "Your understanding of the current task, in mixed Chinese and English keywords.",
	}),
	limit: Type.Optional(
		Type.Number({
			description: `Maximum number of skills to return. Defaults to ${DEFAULT_SKILL_SEARCH_LIMIT}.`,
		}),
	),
});

/** One line per match: name, first line of the description, and the SKILL.md path. */
export function formatMatches(matches: SkillMatch[]): string {
	if (matches.length === 0) return "No matching skills found.";
	return matches
		.map((match) => {
			const firstLine = match.description.trim().split(/\r?\n/)[0] ?? "";
			return `- ${match.name}: ${firstLine}  file: ${match.filePath}`;
		})
		.join("\n");
}

export default function skillSearch(pi: ExtensionAPI) {
	pi.registerTool({
		name: "search_skills",
		label: "search_skills",
		description: SKILL_SEARCH_DESCRIPTION,
		parameters: skillSearchSchema,
		async execute(_toolCallId, params) {
			const query = String(params?.query ?? "").trim();
			if (query === "") throw new Error("query must not be empty");
			const max = params?.limit ?? DEFAULT_SKILL_SEARCH_LIMIT;
			if (!Number.isInteger(max) || max <= 0) throw new Error("limit must be a positive integer");

			const matches = searchSkills(query, max, loadSkills());
			return {
				content: [{ type: "text" as const, text: formatMatches(matches) }],
				details: {
					matches: matches.map((match) => ({
						name: match.name,
						filePath: match.filePath,
						score: match.score,
					})),
				},
			};
		},
	});
}