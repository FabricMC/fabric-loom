/*
 * This file is part of fabric-loom, licensed under the MIT License (MIT).
 *
 * Copyright (c) 2024 FabricMC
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

package net.fabricmc.loom.decompilers.cache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.fabricmc.loom.decompilers.ClassLineNumbers;
import net.fabricmc.loom.util.FileSystemUtil;

public record CachedJarProcessor(CachedFileStore<CachedData> fileStore, String baseHash) {
	private static final Logger LOGGER = LoggerFactory.getLogger(CachedJarProcessor.class);

	public WorkRequest prepareJob(Path inputJar) throws IOException {
		Path existingSourcesJar = createTempJarPath("loom-cache-existingSources");
		// Sources name -> hash
		Map<String, String> outputNameMap = new HashMap<>();
		Map<String, ClassLineNumbers.Entry> lineNumbersMap = new HashMap<>();
		List<ClassEntry> hits = new ArrayList<>();
		List<ClassEntry> misses = new ArrayList<>();

		try (FileSystemUtil.Delegate inputFs = FileSystemUtil.getJarFileSystem(inputJar, false)) {
			final List<ClassEntry> inputClasses = JarWalker.findClasses(inputFs);
			final Map<String, String> rawEntryHashes = getEntryHashes(inputClasses, inputFs.getRoot());

			try (FileSystemUtil.Delegate existingSourcesFs = FileSystemUtil.getJarFileSystem(existingSourcesJar, true)) {
				for (ClassEntry entry : inputClasses) {
					String outputFileName = entry.sourcesFileName();
					String entryHash = entry.hashSuperHierarchy(rawEntryHashes);
					String fullHash = "%s/%s/%s".formatted(baseHash, entryHash.substring(0, 2), entryHash);
					CachedData entryData = fileStore.getEntry(fullHash);

					if (entryData == null) {
						outputNameMap.put(outputFileName, fullHash);
						misses.add(entry);
						LOGGER.debug("Cached entry ({}) not found, going to process {}", fullHash, outputFileName);
						continue;
					}

					Path outputPath = existingSourcesFs.getPath(outputFileName);
					createParentDirectories(outputPath);
					Files.writeString(outputPath, entryData.sources());

					if (entryData.lineNumbers() != null) {
						lineNumbersMap.put(entryData.className(), entryData.lineNumbers());
					} else {
						LOGGER.info("Cached entry ({}) does not have line numbers", outputFileName);
					}

					hits.add(entry);
					LOGGER.debug("Cached entry ({}) found: {}", fullHash, outputFileName);
				}
			}

			var stats = new CacheStats(hits.size(), misses.size());
			ClassLineNumbers lineNumbers = lineNumbersMap.isEmpty() ? null : new ClassLineNumbers(Collections.unmodifiableMap(lineNumbersMap));

			if (misses.isEmpty()) {
				LOGGER.info("All cached entries found, using completed work job");
				return new CompletedWorkJob(existingSourcesJar).asRequest(stats, lineNumbers);
			}

			Path outputJar = createTempJarPath("loom-cache-output");

			if (hits.isEmpty()) {
				Files.delete(existingSourcesJar);
				LOGGER.info("No cached entries found, going to process the whole jar");
				return new FullWorkJob(inputJar, outputJar, outputNameMap).asRequest(stats, lineNumbers);
			}

			Path incompleteJar = copyClasses(inputFs.getRoot(), misses, "loom-cache-incomplete");
			Path existingClassesJar = copyClasses(inputFs.getRoot(), hits, "loom-cache-existingClasses");
			LOGGER.info("Some cached entries found, using partial work job");
			return new PartialWorkJob(incompleteJar, existingSourcesJar, existingClassesJar, outputJar, outputNameMap)
					.asRequest(stats, lineNumbers);
		}
	}

	private static Path createTempJarPath(String prefix) throws IOException {
		Path path = Files.createTempFile(prefix, ".jar");
		// ZipFS needs a missing file to create a new archive.
		Files.delete(path);
		return path;
	}

	private static Path copyClasses(Path inputRoot, List<ClassEntry> entries, String prefix) throws IOException {
		Path jar = createTempJarPath(prefix);

		try (FileSystemUtil.Delegate outputFs = FileSystemUtil.getJarFileSystem(jar, true)) {
			for (ClassEntry entry : entries) {
				entry.copyTo(inputRoot, outputFs.getRoot());
			}
		}

		return jar;
	}

	private static Map<String, String> getEntryHashes(List<ClassEntry> entries, Path root) throws IOException {
		final Map<String, String> rawEntryHashes = new HashMap<>();

		for (ClassEntry entry : entries) {
			String hash = entry.hash(root);
			rawEntryHashes.put(entry.name(), hash);

			for (String s : entry.innerClasses()) {
				rawEntryHashes.put(s, hash);
			}
		}

		return Collections.unmodifiableMap(rawEntryHashes);
	}

	public void completeJob(Path output, WorkJob workJob, ClassLineNumbers lineNumbers) throws IOException {
		if (workJob instanceof CompletedWorkJob completedWorkJob) {
			// Fully complete, nothing new to cache
			Files.move(completedWorkJob.completed(), output);
			return;
		}

		// Work has been done, we need to cache the newly processed items
		if (workJob instanceof WorkToDoJob workToDoJob) {
			// Sources name -> hash
			Map<String, String> outputNameMap = workToDoJob.outputNameMap();

			try (FileSystemUtil.Delegate outputFs = FileSystemUtil.getJarFileSystem(workToDoJob.output(), false);
					Stream<Path> walk = Files.walk(outputFs.getRoot())) {
				Iterator<Path> iterator = walk.iterator();

				while (iterator.hasNext()) {
					final Path fsPath = iterator.next();

					if (fsPath.startsWith("/META-INF/")) {
						continue;
					}

					if (!Files.isRegularFile(fsPath)) {
						continue;
					}

					final String hash = outputNameMap.get(fsPath.toString().substring(outputFs.getRoot().toString().length()));

					if (hash == null) {
						throw new IllegalStateException("Unexpected output: " + fsPath);
					}

					// Trim the leading / and the .java extension
					final String className = fsPath.toString().substring(1, fsPath.toString().length() - ".java".length());
					final String sources = Files.readString(fsPath);

					ClassLineNumbers.Entry lineMapEntry = null;

					if (lineNumbers != null) {
						lineMapEntry = lineNumbers.lineMap().get(className);
					}

					if (lineMapEntry == null) {
						LOGGER.info("No line numbers generated for class: {}", className);
					}

					final var cachedData = new CachedData(className, sources, lineMapEntry);
					fileStore.putEntry(hash, cachedData);

					LOGGER.debug("Saving processed entry ({}) to cache: {}", hash, fsPath);
				}
			}
		} else {
			throw new IllegalStateException();
		}

		if (workJob instanceof PartialWorkJob partialWorkJob) {
			// Copy all the existing items to the output jar
			try (FileSystemUtil.Delegate outputFs = FileSystemUtil.getJarFileSystem(partialWorkJob.output(), false);
					FileSystemUtil.Delegate existingFs = FileSystemUtil.getJarFileSystem(partialWorkJob.existingSources(), false);
					Stream<Path> walk = Files.walk(existingFs.getRoot())) {
				Iterator<Path> iterator = walk.iterator();

				while (iterator.hasNext()) {
					Path existingPath = iterator.next();

					if (!Files.isRegularFile(existingPath)) {
						continue;
					}

					final Path outputPath = outputFs.getRoot().resolve(existingPath.toString());

					LOGGER.debug("Copying existing entry to output: {}", existingPath);
					createParentDirectories(outputPath);
					Files.write(outputPath, Files.readAllBytes(existingPath), StandardOpenOption.CREATE_NEW);
				}
			}

			Files.delete(partialWorkJob.existingSources());
			Files.delete(partialWorkJob.existingClasses());
			Files.move(partialWorkJob.output(), output);
		} else if (workJob instanceof FullWorkJob fullWorkJob) {
			// Nothing to merge, just use the output jar
			Files.move(fullWorkJob.output, output);
		} else {
			throw new IllegalStateException();
		}
	}

	public record WorkRequest(WorkJob job, CacheStats stats, @Nullable ClassLineNumbers lineNumbers) {
	}

	public record CacheStats(int hits, int misses) {
	}

	public sealed interface WorkJob permits CompletedWorkJob, WorkToDoJob {
		default WorkRequest asRequest(CacheStats stats, @Nullable ClassLineNumbers lineNumbers) {
			return new WorkRequest(this, stats, lineNumbers);
		}
	}

	public sealed interface WorkToDoJob extends WorkJob permits PartialWorkJob, FullWorkJob {
		/**
		 * A path to jar file containing all the classes to be processed.
		 */
		Path incomplete();

		/**
		 * @return A jar file to be written to during processing
		 */
		Path output();

		/**
		 * @return A map of sources name to hash
		 */
		Map<String, String> outputNameMap();
	}

	/**
	 * No work to be done, all restored from cache.
	 *
	 * @param completed
	 */
	public record CompletedWorkJob(Path completed) implements WorkJob {
	}

	/**
	 * Some work needs to be done.
	 *
	 * @param incomplete A path to jar file containing all the classes to be processed
	 * @param existingSources A path pointing to a jar containing existing sources that have previously been processed
	 * @param existingClasses A path pointing to a jar containing existing classes that have previously been processed
	 * @param output A path to a temporary jar where work output should be written to
	 * @param outputNameMap A map of sources name to hash
	 */
	public record PartialWorkJob(Path incomplete, Path existingSources, Path existingClasses, Path output, Map<String, String> outputNameMap) implements WorkToDoJob {
	}

	/**
	 * The full jar must be processed.
	 *
	 * @param incomplete A path to jar file containing all the classes to be processed
	 * @param output A path to a temporary jar where work output should be written to
	 * @param outputNameMap A map of sources name to hash
	 */
	public record FullWorkJob(Path incomplete, Path output, Map<String, String> outputNameMap) implements WorkToDoJob {
	}

	private static void createParentDirectories(Path path) throws IOException {
		final Path parent = path.getParent();

		if (parent == null) {
			return;
		}

		Files.createDirectories(parent);
	}
}
