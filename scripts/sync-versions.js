#!/usr/bin/env node

/**
 * Validates lockstep versions for published packages, then synchronizes
 * exact internal dependency versions in all workspace packages, including private ones,
 * and in the apps next to the packages directory (`apps/*`, never published).
 * Only dependencies on published packages are rewritten: private packages, such as the
 * fixtures in Chord's examples, are referenced by path or git URL and must stay that way.
 * The root and coding-agent installer lockfiles are synchronized without consulting npm.
 */

import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { findPackageDirectories } from "./package-workspaces.mjs";
import { getPublicWorkspacePackages } from "./release-packages.mjs";

const GENERATED_PACKAGE_SUFFIXES = [join("coding-agent", "install-lock")];

function readManifests(directories) {
	return directories.map((directory) => {
		const path = join(directory, "package.json");
		return { data: JSON.parse(readFileSync(path, "utf8")), path };
	});
}

const packageRoot = process.argv[2] ?? "packages";
const repositoryRoot = dirname(packageRoot);
const workspacePackages = readManifests(
	findPackageDirectories(packageRoot).filter(
		(directory) => !GENERATED_PACKAGE_SUFFIXES.some((suffix) => directory.endsWith(suffix)),
	),
);
// Apps pin the workspace packages exactly too; stale pins would make npm install them from the registry.
const appRoot = join(repositoryRoot, "apps");
const appPackages = existsSync(appRoot) ? readManifests(findPackageDirectories(appRoot)) : [];
// Not a filter over workspacePackages: that walk also finds leftover build output, such as
// packages/coding-agent/binaries/<platform>, which holds non-private copies of a package's manifest.
const publishedPackages = readManifests(getPublicWorkspacePackages(packageRoot).map(({ directory }) => directory));
const versionMap = new Map(publishedPackages.map((pkg) => [pkg.data.name, pkg.data.version]));

function isNonRegistrySpecifier(specifier) {
	return (
		specifier === "*" ||
		specifier === "latest" ||
		specifier.startsWith("workspace:") ||
		specifier.includes("://") ||
		/^(?:file:|git[+]|github:|npm:|git@)/.test(specifier)
	);
}

console.log("Current versions:");
for (const pkg of [...publishedPackages].sort((a, b) => a.data.name.localeCompare(b.data.name))) {
	console.log(`  ${pkg.data.name}: ${pkg.data.version}`);
}

const versions = new Set(publishedPackages.map((pkg) => pkg.data.version));
if (versions.size > 1) {
	console.error("\nERROR: Not all non-private packages have the same version.");
	console.error("Expected lockstep versioning. Run one of:");
	console.error("  npm run version:patch");
	console.error("  npm run version:minor");
	console.error("  npm run version:major");
	process.exit(1);
}

console.log("\nAll non-private packages are at the same version (lockstep).");

let totalUpdates = 0;
const updatedPackages = new Set();
for (const pkg of [...workspacePackages, ...appPackages]) {
	for (const dependencyType of ["dependencies", "devDependencies", "optionalDependencies"]) {
		const dependencies = pkg.data[dependencyType];
		if (!dependencies) {
			continue;
		}

		for (const [dependencyName, currentSpecifier] of Object.entries(dependencies)) {
			// Registry aliases such as `npm:@earendil-works/pi-ai@0.1.2` are never workspace-linked,
			// so lockstep bumping them would point at a version that is not published yet.
			const newSpecifier = versionMap.get(dependencyName);
			if (
				!newSpecifier ||
				currentSpecifier === newSpecifier ||
				isNonRegistrySpecifier(currentSpecifier)
			) {
				continue;
			}

			console.log(`\n${pkg.data.name}:`);
			console.log(
				`  ${dependencyName}: ${currentSpecifier} → ${newSpecifier}${dependencyType === "dependencies" ? "" : ` (${dependencyType})`}`,
			);
			dependencies[dependencyName] = newSpecifier;
			updatedPackages.add(pkg);
			totalUpdates++;
		}
	}
}

for (const pkg of updatedPackages) {
	writeFileSync(pkg.path, `${JSON.stringify(pkg.data, null, "\t")}\n`);
}

function syncExactInternalDependencies(entry) {
	let updates = 0;
	for (const dependencyType of ["dependencies", "devDependencies", "optionalDependencies", "peerDependencies"]) {
		for (const [dependencyName, currentSpecifier] of Object.entries(entry[dependencyType] ?? {})) {
			const newSpecifier = versionMap.get(dependencyName);
			if (
				newSpecifier &&
				currentSpecifier !== newSpecifier &&
				/^\d+\.\d+\.\d+(?:[-+][0-9A-Za-z.-]+)?$/.test(currentSpecifier)
			) {
				entry[dependencyType][dependencyName] = newSpecifier;
				updates++;
			}
		}
	}
	return updates;
}

function syncLockfile(path, workspacePaths, rootVersion) {
	if (!existsSync(path)) {
		return;
	}

	const lockfile = JSON.parse(readFileSync(path, "utf8"));
	if (!lockfile.packages) {
		return;
	}

	let updates = 0;
	if (rootVersion) {
		for (const entry of [lockfile, lockfile.packages[""]]) {
			if (entry && entry.version !== rootVersion) {
				entry.version = rootVersion;
				updates++;
			}
		}
	}

	for (const [lockPath, entry] of Object.entries(lockfile.packages)) {
		const workspaceName = lockPath.startsWith("node_modules/") ? lockPath.slice("node_modules/".length) : undefined;
		const workspaceVersion = workspacePaths.get(lockPath);
		if (workspaceVersion) {
			if (entry.version !== workspaceVersion) {
				entry.version = workspaceVersion;
				updates++;
			}
			if (workspaceName) {
				const tarballName = workspaceName.startsWith("@") ? workspaceName.split("/")[1] : workspaceName;
				entry.resolved = `https://registry.npmjs.org/${workspaceName}/-/${tarballName}-${workspaceVersion}.tgz`;
			}
		}

		updates += syncExactInternalDependencies(entry);
	}

	if (updates > 0) {
		writeFileSync(path, `${JSON.stringify(lockfile, null, "\t")}\n`);
		console.log(`\nUpdated ${updates} version reference(s) in ${path}.`);
	}
}

syncLockfile(
	join(repositoryRoot, "package-lock.json"),
	new Map(workspacePackages.map((pkg) => [dirname(pkg.path), pkg.data.version])),
);
const codingAgentPackage = publishedPackages.find((pkg) => pkg.data.name === "@earendil-works/pi-coding-agent");
const installLockDirectory = join(repositoryRoot, "packages", "coding-agent", "install-lock");
const installManifestPath = join(installLockDirectory, "package.json");
if (codingAgentPackage && existsSync(installManifestPath)) {
	const installManifest = JSON.parse(readFileSync(installManifestPath, "utf8"));
	let updates = syncExactInternalDependencies(installManifest);
	if (installManifest.version !== codingAgentPackage.data.version) {
		installManifest.version = codingAgentPackage.data.version;
		updates++;
	}
	if (updates > 0) {
		writeFileSync(installManifestPath, `${JSON.stringify(installManifest, null, "\t")}\n`);
		console.log(`\nUpdated ${updates} version reference(s) in ${installManifestPath}.`);
	}
}
syncLockfile(
	join(installLockDirectory, "package-lock.json"),
	new Map([...versionMap].map(([name, version]) => [`node_modules/${name}`, version])),
	codingAgentPackage?.data.version,
);

if (totalUpdates === 0) {
	console.log("\nAll inter-package dependencies are already in sync.");
} else {
	console.log(`\nUpdated ${totalUpdates} dependency version(s).`);
}

// pi-ai reports its version in the User-Agent without reading package.json, which browsers cannot do.
const aiPackage = workspacePackages.find((pkg) => pkg.data.name === "@earendil-works/pi-ai");
const aiVersionPath = aiPackage && join(dirname(aiPackage.path), "src", "utils", "version.ts");
if (aiVersionPath && existsSync(aiVersionPath)) {
	const content = `// The @earendil-works/pi-ai package version. scripts/sync-versions.js keeps it in sync with package.json.\nexport const PI_AI_VERSION = ${JSON.stringify(aiPackage.data.version)};\n`;
	if (readFileSync(aiVersionPath, "utf8") !== content) {
		writeFileSync(aiVersionPath, content);
		console.log(`\nUpdated ${aiVersionPath} to ${aiPackage.data.version}.`);
	}
}
