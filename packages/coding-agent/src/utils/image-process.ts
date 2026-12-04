import { convertImageBytesToPng } from "./image-convert.ts";
import { formatDimensionNote, type ImageResizeOptions, resizeImage } from "./image-resize.ts";

export interface ProcessImageOptions {
	/** Whether to resize images to inline provider limits. Default: true */
	autoResizeImages?: boolean;
	/** Optional resize overrides. Uses resizeImage defaults when omitted. */
	resizeOptions?: ImageResizeOptions;
}

export type ProcessImageResult =
	| {
			ok: true;
			data: string;
			mimeType: string;
			hints: string[];
	  }
	| {
			ok: false;
			message: string;
	  };

interface NormalizedImage {
	bytes: Uint8Array;
	mimeType: string;
	convertedFrom?: string;
}

function baseMimeType(mimeType: string): string {
	return mimeType.split(";")[0]?.trim().toLowerCase() ?? mimeType.toLowerCase();
}

function normalizeSupportedImageMimeType(mimeType: string): string | null {
	switch (baseMimeType(mimeType)) {
		case "image/png":
			return "image/png";
		case "image/jpeg":
		case "image/jpg":
			return "image/jpeg";
		case "image/gif":
			return "image/gif";
		case "image/webp":
			return "image/webp";
		default:
			return null;
	}
}

async function normalizeImage(bytes: Uint8Array, mimeType: string): Promise<NormalizedImage | null> {
	const normalizedMimeType = normalizeSupportedImageMimeType(mimeType);
	if (normalizedMimeType) {
		return { bytes, mimeType: normalizedMimeType };
	}

	const pngBytes = await convertImageBytesToPng(bytes);
	if (!pngBytes) {
		return null;
	}

	return {
		bytes: pngBytes,
		mimeType: "image/png",
		convertedFrom: baseMimeType(mimeType),
	};
}

function errorMessage(error: unknown): string {
	return error instanceof Error ? error.message : String(error);
}

function conversionHint(from: string | undefined, to: string): string | undefined {
	if (!from || from === to) return undefined;
	return `[Image converted from ${from} to ${to}.]`;
}

export async function processImage(
	bytes: Uint8Array,
	mimeType: string,
	options?: ProcessImageOptions,
): Promise<ProcessImageResult> {
	const autoResizeImages = options?.autoResizeImages ?? true;
	let normalized: NormalizedImage | null;
	try {
		normalized = await normalizeImage(bytes, mimeType);
		if (!normalized) {
			throw new Error("Could not convert the image to PNG");
		}
	} catch (error) {
		return { ok: false, message: `[Image omitted: image conversion failed: ${errorMessage(error)}.]` };
	}

	if (autoResizeImages) {
		try {
			const resized = await resizeImage(normalized.bytes, normalized.mimeType, options?.resizeOptions);
			if (!resized) {
				return {
					ok: false,
					message: "[Image omitted: could not be resized below the inline image size limit.]",
				};
			}

			const hints: string[] = [];
			const convertedHint = conversionHint(normalized.convertedFrom, resized.mimeType);
			if (convertedHint) hints.push(convertedHint);
			const dimensionNote = formatDimensionNote(resized);
			if (dimensionNote) hints.push(dimensionNote);

			return {
				ok: true,
				data: resized.data,
				mimeType: resized.mimeType,
				hints,
			};
		} catch (error) {
			const message = errorMessage(error);
			return {
				ok: false,
				message: `[Image omitted: ${message.startsWith("Could not ") ? message : `image resize failed: ${message}`}.]`,
			};
		}
	}

	const hints: string[] = [];
	const convertedHint = conversionHint(normalized.convertedFrom, normalized.mimeType);
	if (convertedHint) hints.push(convertedHint);

	return {
		ok: true,
		data: Buffer.from(normalized.bytes).toString("base64"),
		mimeType: normalized.mimeType,
		hints,
	};
}
