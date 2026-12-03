/**
 * Skill loading: scan skill roots for `<dir>/SKILL.md`, parse the frontmatter, and build the
 * documents the BM25 ranker indexes (name plus bilingual description).
 *
 * Frontmatter is parsed with a small hand-written reader - skill frontmatter is a flat
 * `key: value` block plus indented continuation lines, so a YAML dependency is not needed.
 */
import { existsSync, readFileSync, readdirSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { Bm25Ranker } from "./bm25.mjs";
import { ZH_TRIGGERS } from "./triggers.ts";

/**
 * Default skill roots. `PI_SKILLS_DIR` (colon separated) replaces the built-in list, so a
 * machine-specific checkout can be pointed at without hardcoding a home directory here.
 */
export function defaultSkillRoots(env: NodeJS.ProcessEnv = process.env): string[] {
	const configured = (env.PI_SKILLS_DIR ?? "")
		.split(":")
		.map((path) => path.trim())
		.filter((path) => path.length > 0);
	if (configured.length > 0) return configured;
	return [join(homedir(), ".pi/agent/skills"), join(homedir(), ".agents/skills")];
}

export interface SkillRecord {
	/** `name` from the frontmatter (falls back to the directory name). */
	name: string;
	description: string;
	/** Absolute path of the skill's SKILL.md. */
	filePath: string;
}

export interface SkillDocument {
	name: string;
	text: string;
}

export interface SkillMatch {
	name: string;
	filePath: string;
	description: string;
	score: number;
}

/** Skill roots: `PI_SKILLS_DIR` (or the `~/.pi/agent/skills` defaults), plus any extra roots in `PI_SKILL_PATHS` (colon separated). */
export function resolveSkillRoots(env: NodeJS.ProcessEnv = process.env): string[] {
	const extra = (env.PI_SKILL_PATHS ?? "")
		.split(":")
		.map((path) => path.trim())
		.filter((path) => path.length > 0);
	return [...defaultSkillRoots(env), ...extra];
}

/** Parse the leading `---` frontmatter block. Returns `{}` when there is none. */
export function parseFrontmatter(raw: string): Record<string, string> {
	const text = raw.replace(/^\uFEFF/, "");
	const match = text.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n?/);
	if (!match) return {};
	const meta: Record<string, string> = {};
	let key: string | null = null;
	for (const line of match[1].split(/\r?\n/)) {
		const kv = line.match(/^([A-Za-z_][\w-]*)\s*:\s*(.*)$/);
		if (kv) {
			key = kv[1];
			meta[key] = kv[2].trim().replace(/^["']|["']$/g, "");
		} else if (key !== null && /^\s+\S/.test(line)) {
			meta[key] = `${meta[key]} ${line.trim()}`.trim();
		}
	}
	return meta;
}

/** Every `<dir>/SKILL.md` under `roots`, skipping `disableModelInvocation: true`. */
export function loadSkills(roots: string[] = resolveSkillRoots()): SkillRecord[] {
	const skills: SkillRecord[] = [];
	for (const root of roots) {
		if (!existsSync(root)) continue;
		let entries;
		try {
			entries = readdirSync(root, { withFileTypes: true });
		} catch {
			continue;
		}
		for (const entry of entries) {
			if (!entry.isDirectory()) continue;
			const filePath = join(root, entry.name, "SKILL.md");
			if (!existsSync(filePath)) continue;
			let meta: Record<string, string>;
			try {
				meta = parseFrontmatter(readFileSync(filePath, "utf8"));
			} catch {
				continue;
			}
			if (String(meta.disableModelInvocation ?? "").toLowerCase() === "true") continue;
			const name = (meta.name ?? "").trim() || entry.name;
			skills.push({ name, description: (meta.description ?? "").trim(), filePath });
		}
	}
	return skills.sort((a, b) => a.name.localeCompare(b.name));
}

/** Ranked documents: the name, and the description plus its Chinese trigger string. */
export function createSkillDocuments(skills: SkillRecord[]): SkillDocument[] {
	return skills.map((skill) => ({
		name: skill.name,
		text: [skill.description, ZH_TRIGGERS[skill.name] ?? ""].filter(Boolean).join(" "),
	}));
}

/** BM25 search over the loaded skills, best first. */
export function searchSkills(query: string, limit = 3, skills: SkillRecord[] = loadSkills()): SkillMatch[] {
	const documents = createSkillDocuments(skills);
	const byName = new Map(skills.map((skill) => [skill.name, skill]));
	return new Bm25Ranker()
		.rank(query, documents, limit)
		.flatMap((match) => {
			const skill = byName.get(match.name);
			return skill ? [{ ...skill, score: match.score }] : [];
		});
}