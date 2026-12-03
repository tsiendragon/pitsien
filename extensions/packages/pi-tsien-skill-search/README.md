# pi-tsien-skill-search

`search_skills`: BM25 retrieval over skill **name + bilingual description**, returning `SKILL.md`
paths for the agent to `read`.

## Why

Skills are written in English, so Chinese queries have no term overlap with a skill's description.
Appending a per-skill Chinese trigger string at search time (never written back to `SKILL.md`)
takes retrieval from top1 71.9% / top3 78.1% to **top1 96.9% / top3 100%** over 38 scenarios.

## Tool

```
search_skills({ query: string, limit?: number /* default 3 */ })
```

- `query` is required; blank → `query must not be empty`.
- `limit` must be a positive integer → otherwise `limit must be a positive integer`.
- Returns one line per match: `- <name>: <description first line>  file: <absolute SKILL.md path>`,
  or `No matching skills found.`
- `details.matches` = `[{ name, filePath, score }]`.

Only the name and the description are indexed — never the body.

## Skill roots

1. `PI_SKILLS_DIR` — colon separated roots that replace the built-in list when set
2. otherwise `~/.pi/agent/skills` and `~/.agents/skills`
3. plus any extra roots in `PI_SKILL_PATHS` (colon separated)

Every `<root>/<dir>/SKILL.md` is read; frontmatter `name`/`description` are used, and
`disableModelInvocation: true` skips the skill. Frontmatter is parsed by a small local reader, so
there is no YAML dependency.

## Files

- `src/index.ts` — tool registration and output formatting.
- `src/loader.ts` — root resolution, frontmatter parsing, document building, ranking.
- `src/bm25.mjs` — BM25 ranker (name field weighted 3x; question-free, dependency-free).
- `src/triggers.ts` — Chinese trigger strings per skill; unknown skills fall back to the plain
  description.