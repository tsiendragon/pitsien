/** Identifies extension API calls made from inside an extension tool's async execution stack. */
import { AsyncLocalStorage } from "node:async_hooks";

const extensionToolExecution = new AsyncLocalStorage<true>();

/** Runs an extension tool with its re-entrant delivery context. */
export function runInExtensionToolContext<T>(execute: () => T): T {
	return extensionToolExecution.run(true, execute);
}

/** Whether the current async call stack belongs to an extension tool execution. */
export function isExtensionToolExecution(): boolean {
	return extensionToolExecution.getStore() === true;
}
