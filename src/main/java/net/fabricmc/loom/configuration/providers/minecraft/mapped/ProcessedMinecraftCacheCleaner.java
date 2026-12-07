/*
 * This file is part of fabric-loom, licensed under the MIT License (MIT).
 *
 * Copyright (c) 2026 FabricMC
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package net.fabricmc.loom.configuration.providers.minecraft.mapped;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.gradle.api.Project;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.fabricmc.loom.LoomGradleExtension;
import net.fabricmc.loom.configuration.providers.minecraft.MinecraftCacheLocks;
import net.fabricmc.loom.util.Checksum;
import net.fabricmc.loom.util.DeletingFileVisitor;

/// Deletes processed Minecraft jars from the project-local Minecraft maven repo once no project uses them anymore.
///
/// The local repo is shared by every project in the build, and projects with different jar processors use different
/// artifacts at the same time. Each project records the artifact directories it uses in an owner file, together with
/// its project directory. On every update, any processed artifact directory not claimed by a live owner is deleted.
/// Owners whose project directory no longer exists are considered abandoned.
public final class ProcessedMinecraftCacheCleaner {
	private static final Logger LOGGER = LoggerFactory.getLogger(ProcessedMinecraftCacheCleaner.class);
	static final String OWNERS_DIR = ".owners";
	private static final String LOCK_FILE = ".lock";
	private static final String PROJECT_HEADER = "#project=";
	private static final String ARTIFACT_PREFIX = "minecraft-";

	private ProcessedMinecraftCacheCleaner() {
	}

	/// Records that the project now uses exactly the given artifact directories, and deletes unused ones.
	public static void update(Project project, Collection<Path> artifactDirectories) {
		final Path repo = LoomGradleExtension.get(project).getFiles().getLocalMinecraftRepo().toPath();

		try {
			update(repo, Checksum.of(project).sha1().hex(16), project.getProjectDir().toPath(), artifactDirectories);
		} catch (IOException e) {
			LOGGER.warn("Failed to clean up unused processed Minecraft jars in {}", repo, e);
		}
	}

	/// Records that the project no longer uses any processed Minecraft jars.
	public static void release(Project project) {
		update(project, List.of());
	}

	static void update(Path repo, String ownerId, Path projectDir, Collection<Path> artifactDirectories) throws IOException {
		final Path ownersDir = repo.resolve(OWNERS_DIR);
		Files.createDirectories(ownersDir);

		// The JVM lock serializes Loom classloaders in this daemon, the file lock serializes other processes (e.g. IDE sync).
		synchronized (MinecraftCacheLocks.getCacheLock(repo)) {
			try (FileChannel channel = FileChannel.open(ownersDir.resolve(LOCK_FILE), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
					FileLock ignored = channel.lock()) {
				final Set<String> used = new TreeSet<>();

				for (Path directory : artifactDirectories) {
					used.add(toEntry(repo, directory));
				}

				writeOwner(ownersDir.resolve(ownerId), projectDir, used);
				used.addAll(readLiveOwners(ownersDir, ownerId));
				deleteUnused(repo, used);
			}
		}
	}

	private static void writeOwner(Path ownerFile, Path projectDir, Set<String> entries) throws IOException {
		if (entries.isEmpty()) {
			Files.deleteIfExists(ownerFile);
			return;
		}

		final List<String> lines = new ArrayList<>();
		lines.add(PROJECT_HEADER + projectDir.toAbsolutePath().normalize());
		lines.addAll(entries);
		Files.write(ownerFile, lines, StandardCharsets.UTF_8);
	}

	private static Set<String> readLiveOwners(Path ownersDir, String ownerId) throws IOException {
		final Set<String> used = new HashSet<>();
		final List<Path> ownerFiles;

		try (Stream<Path> files = Files.list(ownersDir)) {
			ownerFiles = files.filter(path -> !path.getFileName().toString().startsWith(".")).toList();
		}

		for (Path ownerFile : ownerFiles) {
			final List<String> lines = Files.readAllLines(ownerFile, StandardCharsets.UTF_8);
			final Path ownerProjectDir = readProjectDir(lines);

			if (!ownerFile.getFileName().toString().equals(ownerId) && (ownerProjectDir == null || Files.notExists(ownerProjectDir))) {
				LOGGER.info("Removing processed Minecraft jar owner for missing project {}", ownerProjectDir);
				Files.deleteIfExists(ownerFile);
				continue;
			}

			for (String line : lines) {
				if (!line.isBlank() && !line.startsWith("#")) {
					used.add(line.trim());
				}
			}
		}

		return used;
	}

	private static @Nullable Path readProjectDir(List<String> lines) {
		if (lines.isEmpty() || !lines.getFirst().startsWith(PROJECT_HEADER)) {
			return null;
		}

		return Path.of(lines.getFirst().substring(PROJECT_HEADER.length()));
	}

	// Sweeps net/minecraft/minecraft-*/<version>, which also removes jars left behind by Loom versions without this cleanup.
	private static void deleteUnused(Path repo, Set<String> used) throws IOException {
		final Path group = repo.resolve("net/minecraft");

		if (!Files.isDirectory(group)) {
			return;
		}

		for (Path artifact : listDirectories(group)) {
			if (!artifact.getFileName().toString().startsWith(ARTIFACT_PREFIX)) {
				continue;
			}

			for (Path version : listDirectories(artifact)) {
				if (used.contains(toEntry(repo, version))) {
					continue;
				}

				try {
					LOGGER.info("Deleting unused processed Minecraft jars: {}", version);
					DeletingFileVisitor.deleteDirectory(version);
				} catch (IOException e) {
					// Typically a jar locked by an IDE on Windows, the next update will retry.
					LOGGER.warn("Failed to delete unused processed Minecraft jars in {}", version, e);
				}
			}

			if (isEmpty(artifact)) {
				Files.deleteIfExists(artifact);
			}
		}
	}

	private static List<Path> listDirectories(Path directory) throws IOException {
		try (Stream<Path> children = Files.list(directory)) {
			return children.filter(Files::isDirectory).toList();
		}
	}

	private static boolean isEmpty(Path directory) throws IOException {
		try (Stream<Path> children = Files.list(directory)) {
			return children.findAny().isEmpty();
		}
	}

	private static String toEntry(Path repo, Path directory) {
		final Path relative = repo.toAbsolutePath().normalize().relativize(directory.toAbsolutePath().normalize());

		if (relative.getNameCount() == 0 || relative.startsWith("..")) {
			throw new IllegalArgumentException("%s is not inside %s".formatted(directory, repo));
		}

		return relative.toString().replace('\\', '/');
	}
}
