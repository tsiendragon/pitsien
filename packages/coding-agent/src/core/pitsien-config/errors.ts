export type PitsienConfigErrorCode =
	| "invalid-argument"
	| "invalid-config"
	| "invalid-source"
	| "locked"
	| "conflict"
	| "target-exists"
	| "unsafe"
	| "io";

/** A configuration failure with a stable code and no configuration values in its message. */
export class PitsienConfigError extends Error {
	readonly code: PitsienConfigErrorCode;
	readonly path: string | undefined;

	constructor(code: PitsienConfigErrorCode, message: string, path?: string) {
		super(message);
		this.name = "PitsienConfigError";
		this.code = code;
		this.path = path;
	}
}
