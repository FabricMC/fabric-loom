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

package net.fabricmc.loom.decompilers.vineflower;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.jetbrains.java.decompiler.main.extern.IContextSource;
import org.jetbrains.java.decompiler.main.extern.IResultSaver;

record JarBatchSource(ZipFile jar, String archiveName, List<Entry> classes) implements IContextSource {
	static List<JarBatchSource> split(ZipFile jar, String archiveName, int batchSize) {
		Map<String, List<Entry>> outerClasses = new LinkedHashMap<>();

		jar.stream()
				.map(ZipEntry::getName)
				.filter(name -> name.endsWith(CLASS_SUFFIX))
				.map(name -> Entry.parse(name.substring(0, name.length() - CLASS_SUFFIX.length())))
				.forEach(entry -> outerClasses.computeIfAbsent(getOuterClass(entry.path()), key -> new ArrayList<>()).add(entry));

		List<JarBatchSource> batches = new ArrayList<>();
		List<Entry> batch = new ArrayList<>();

		for (List<Entry> entries : outerClasses.values()) {
			batch.addAll(entries);

			if (batch.size() >= batchSize) {
				batches.add(new JarBatchSource(jar, archiveName, List.copyOf(batch)));
				batch.clear();
			}
		}

		if (!batch.isEmpty()) {
			batches.add(new JarBatchSource(jar, archiveName, List.copyOf(batch)));
		}

		return batches;
	}

	private static String getOuterClass(String className) {
		int separator = className.indexOf('$', className.lastIndexOf('/') + 2);
		return separator < 0 ? className : className.substring(0, separator);
	}

	@Override
	public String getName() {
		return "archive " + jar.getName();
	}

	@Override
	public Entries getEntries() {
		return new Entries(classes, List.of(), List.of());
	}

	@Override
	public InputStream getInputStream(String resource) throws IOException {
		ZipEntry entry = jar.getEntry(resource);
		return entry == null ? null : jar.getInputStream(entry);
	}

	@Override
	public IOutputSink createOutputSink(IResultSaver saver) {
		return new IOutputSink() {
			@Override
			public void begin() {
			}

			@Override
			public void acceptClass(String qualifiedName, String fileName, String content, int[] mapping) {
				saver.saveClassEntry("", archiveName, qualifiedName, fileName, content, mapping);
			}

			@Override
			public void acceptDirectory(String directory) {
			}

			@Override
			public void acceptOther(String path) {
			}

			@Override
			public void close() {
			}
		};
	}
}
