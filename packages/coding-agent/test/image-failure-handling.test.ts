import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { convertToPng, ensurePngTranscoder, loadPngTranscoder } from "../src/utils/image-convert.ts";
import { processImage } from "../src/utils/image-process.ts";

const mocks = vi.hoisted(() => ({
	getCapabilities: vi.fn(),
	loadPhoton: vi.fn(),
	resizeImage: vi.fn(),
	setImageTranscoder: vi.fn(),
}));

vi.mock("@earendil-works/pi-tui", () => ({
	getCapabilities: mocks.getCapabilities,
	setImageTranscoder: mocks.setImageTranscoder,
}));
vi.mock("../src/utils/photon.ts", () => ({ loadPhoton: mocks.loadPhoton }));
vi.mock("../src/utils/image-resize.ts", () => ({
	formatDimensionNote: vi.fn(() => undefined),
	resizeImage: mocks.resizeImage,
}));

const unhandledRejections: unknown[] = [];
const recordUnhandledRejection = (error: unknown): void => {
	unhandledRejections.push(error);
};

async function expectNoUnhandledRejections(): Promise<void> {
	await new Promise<void>((resolve) => setImmediate(resolve));
	await new Promise<void>((resolve) => setImmediate(resolve));
	expect(unhandledRejections).toEqual([]);
}

describe("image load and transcode failures", () => {
	beforeEach(() => {
		mocks.getCapabilities.mockReset().mockReturnValue({ images: "kitty" });
		mocks.loadPhoton.mockReset();
		mocks.resizeImage.mockReset();
		mocks.setImageTranscoder.mockReset();
		process.on("unhandledRejection", recordUnhandledRejection);
	});

	afterEach(() => {
		process.off("unhandledRejection", recordUnhandledRejection);
	});

	it("returns conversion-stage results when Photon cannot load", async () => {
		mocks.loadPhoton.mockRejectedValue(new Error("Photon fixture could not load"));

		const results = await Promise.all([
			processImage(Buffer.from("BM"), "image/bmp", { autoResizeImages: false }),
			processImage(Buffer.from("BM"), "image/bmp"),
		]);

		expect(results).toEqual([
			{
				ok: false,
				message: "[Image omitted: image conversion failed: Photon fixture could not load.]",
			},
			{
				ok: false,
				message: "[Image omitted: image conversion failed: Photon fixture could not load.]",
			},
		]);
		expect(mocks.resizeImage).not.toHaveBeenCalled();
		await expectNoUnhandledRejections();
	});

	it("returns a conversion-stage result when transcoding fails", async () => {
		mocks.loadPhoton.mockResolvedValue({
			PhotonImage: {
				new_from_byteslice: () => {
					throw new Error("transcode fixture failed");
				},
			},
		});

		await expect(processImage(Buffer.from("BM"), "image/bmp")).resolves.toEqual({
			ok: false,
			message: "[Image omitted: image conversion failed: Could not convert the image to PNG.]",
		});
		expect(mocks.resizeImage).not.toHaveBeenCalled();
		await expectNoUnhandledRejections();
	});

	it("degrades terminal and clipboard-style conversion without unhandled rejections", async () => {
		mocks.loadPhoton.mockRejectedValue(new Error("Photon fixture could not load"));

		await expect(loadPngTranscoder()).resolves.toBeUndefined();
		const onRegistered = vi.fn();
		ensurePngTranscoder(onRegistered);
		ensurePngTranscoder(onRegistered);
		await expect(convertToPng("Qk0=", "image/bmp")).resolves.toBeNull();
		await expectNoUnhandledRejections();

		expect(mocks.setImageTranscoder).not.toHaveBeenCalled();
		expect(onRegistered).not.toHaveBeenCalled();
	});

	it("returns null from a terminal transcoder when an individual image cannot be transcoded", async () => {
		mocks.loadPhoton.mockResolvedValue({
			PhotonImage: {
				new_from_byteslice: () => {
					throw new Error("transcode fixture failed");
				},
			},
		});

		const transcoder = await loadPngTranscoder();
		expect(transcoder?.("Qk0=", "image/bmp")).toBeNull();
		await expectNoUnhandledRejections();
	});

	it("keeps resize exceptions distinct from conversion and size-limit results", async () => {
		mocks.resizeImage.mockRejectedValueOnce(new Error("worker fixture failed"));
		await expect(processImage(Buffer.from("PNG"), "image/png")).resolves.toEqual({
			ok: false,
			message: "[Image omitted: image resize failed: worker fixture failed.]",
		});

		mocks.resizeImage.mockResolvedValueOnce(null);
		await expect(processImage(Buffer.from("PNG"), "image/png")).resolves.toEqual({
			ok: false,
			message: "[Image omitted: could not be resized below the inline image size limit.]",
		});
	});
});
