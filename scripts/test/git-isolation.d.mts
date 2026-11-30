/**
 * Types for `git-isolation.mjs`; the extension and coding-agent tests import it from TypeScript.
 */

/** Inherited variables that select a repository, its config or its object store ahead of `-C`. */
export declare const repositorySelectionVariables: readonly string[];

/** Builds a git environment that can only see the sandbox below `home`. */
export declare function isolatedGitEnv(options: {
	home: string;
	baseEnv?: NodeJS.ProcessEnv;
	ceiling?: string;
}): NodeJS.ProcessEnv;

/** Runs `git -C directory args` in `env` and returns stdout. */
export declare function runGit(directory: string, args: readonly string[], env?: NodeJS.ProcessEnv): string;

/** Applies `env`'s isolation to `process.env` and returns a restore function. */
export declare function installProcessGitEnv(env: NodeJS.ProcessEnv): () => void;