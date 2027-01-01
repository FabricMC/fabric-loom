/*
 * This file is part of fabric-loom, licensed under the MIT License (MIT).
 *
 * Copyright (c) 2016-2021 FabricMC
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

package net.fabricmc.loom.util;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Calendar;
import java.util.Comparator;
import java.util.GregorianCalendar;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.gradle.api.tasks.bundling.ZipEntryCompression;
import org.intellij.lang.annotations.MagicConstant;

public class ZipReprocessorUtil {
	private ZipReprocessorUtil() { }

	private static final String META_INF = "META-INF/";

	// See https://docs.oracle.com/en/java/javase/20/docs/specs/jar/jar.html#signed-jar-file
	public static boolean isSpecialFile(String zipEntryName) {
		if (!zipEntryName.startsWith(META_INF)) {
			return false;
		}

		String[] parts = zipEntryName.split("/");

		if (parts.length != 2) {
			return false;
		}

		return parts[1].startsWith("SIG-")
				|| parts[1].endsWith(".SF")
				|| parts[1].endsWith(".DSA")
				|| parts[1].endsWith(".RSA")
				|| parts[1].endsWith(".EC");
	}

	private static int specialOrdering(String name1, String name2) {
		if (name1.equals(name2)) {
			return 0;
		} else if (name1.equals(Constants.Manifest.PATH)) {
			return -1;
		} else if (name2.equals(Constants.Manifest.PATH)) {
			return 1;
		}

		boolean isName1Special = isSpecialFile(name1);
		boolean isName2Special = isSpecialFile(name2);

		if (isName1Special && isName2Special) {
			return name1.compareTo(name2);
		} else if (isName1Special) {
			return -1;
		} else if (isName2Special) {
			return 1;
		}

		return name1.compareTo(name2);
	}

	public static void reprocessZip(Path file, boolean reproducibleFileOrder, boolean preserveFileTimestamps) throws IOException {
		reprocessZip(file, reproducibleFileOrder, preserveFileTimestamps, ZipEntryCompression.DEFLATED);
	}

	public static void reprocessZip(Path file, boolean reproducibleFileOrder, boolean preserveFileTimestamps, ZipEntryCompression zipEntryCompression) throws IOException {
		final Path tempFile = file.resolveSibling(file.getFileName() + ".tmp");

		try (var zipFile = new ZipFile(file.toFile());
				var fileOutputStream = Files.newOutputStream(tempFile)) {
			ZipEntry[] entries;

			if (reproducibleFileOrder) {
				entries = zipFile.stream()
						.sorted(Comparator.comparing(ZipEntry::getName, ZipReprocessorUtil::specialOrdering))
						.toArray(ZipEntry[]::new);
			} else {
				entries = zipFile.stream()
						.toArray(ZipEntry[]::new);
			}

			try (var zipOutputStream = new ZipOutputStream(fileOutputStream)) {
				zipOutputStream.setMethod(zipOutputStreamCompressionMethod(zipEntryCompression));

				for (ZipEntry entry : entries) {
					ZipEntry newEntry = entry;

					if (!preserveFileTimestamps) {
						newEntry = new ZipEntry(entry.getName());
						setConstantFileTime(newEntry);
					}

					newEntry.setMethod(zipEntryCompressionMethod(zipEntryCompression));

					if (zipEntryCompression == ZipEntryCompression.STORED) {
						copyUncompressedZipEntry(zipOutputStream, newEntry, zipFile.getInputStream(entry));
					} else {
						copyZipEntry(zipOutputStream, newEntry, zipFile.getInputStream(entry));
					}
				}
			}
		}

		Files.move(tempFile, file, StandardCopyOption.REPLACE_EXISTING);
	}

	/**
	 * Transforms a single entry in a zip file, preserving the existing entry order.
	 * The transformed entry is written with a constant time stamp to ensure reproducibility.
	 * This method should only be used when a reproducible output is required, use {@link ZipUtils#transform(Path, java.util.Map)} normally.
	 *
	 * @throws IllegalArgumentException if the zip file does not contain the specified entry
	 */
	public static void transformZipEntry(Path file, String path, ZipUtils.UnsafeUnaryOperator<byte[]> transformer) throws IOException {
		final byte[] transformed;

		try (var zipFile = new ZipFile(file.toFile())) {
			ZipEntry entry = zipFile.getEntry(path);

			if (entry == null) {
				throw new IllegalArgumentException("Zip file (%s) does not contain entry (%s)".formatted(file.getFileName().toString(), path));
			}

			transformed = transformer.apply(zipFile.getInputStream(entry).readAllBytes());
		}

		var changes = new ByteArrayOutputStream();

		try (var zipOutputStream = new ZipOutputStream(changes)) {
			writeZipEntry(zipOutputStream, path, new ByteArrayInputStream(transformed));
		}

		applyChanges(file, changes.toByteArray());
	}

	/**
	 * Appends an entry to a zip file, persevering the existing entry order and time stamps.
	 * The new entry is added with a constant time stamp to ensure reproducibility.
	 * This method should only be used when a reproducible output is required, use {@link ZipUtils#add(Path, String, byte[])} normally.
	 */
	public static void appendZipEntry(Path file, String path, byte[] data) throws IOException {
		appendZipEntry(file, path, new ByteArrayInputStream(data));
	}

	/**
	 * Appends an entry to a zip file, persevering the existing entry order and time stamps.
	 * The new entry is added with a constant time stamp to ensure reproducibility.
	 * This method should only be used when a reproducible output is required, use {@link ZipUtils#add(Path, String, byte[])} normally.
	 */
	public static void appendZipEntry(Path file, String path, InputStream data) throws IOException {
		try (var zipFile = new ZipFile(file.toFile())) {
			requireNoEntry(zipFile, file, path);
		}

		var changes = new ByteArrayOutputStream();

		try (var zipOutputStream = new ZipOutputStream(changes)) {
			writeZipEntry(zipOutputStream, path, data);
		}

		applyChanges(file, changes.toByteArray());
	}

	/**
	 * Appends files to a zip file, preserving the existing entry order and time stamps.
	 * The new entries are appended in map iteration order with constant time stamps to ensure reproducibility.
	 * This method should only be used when a reproducible output is required, use {@link ZipUtils#add(Path, Iterable)} normally.
	 */
	public static void appendZipEntries(Path file, Map<String, Path> paths) throws IOException {
		if (paths.isEmpty()) {
			return;
		}

		try (var zipFile = new ZipFile(file.toFile())) {
			for (String path : paths.keySet()) {
				requireNoEntry(zipFile, file, path);
			}
		}

		var changes = new ByteArrayOutputStream();

		try (var zipOutputStream = new ZipOutputStream(changes)) {
			for (Map.Entry<String, Path> path : paths.entrySet()) {
				try (var inputStream = Files.newInputStream(path.getValue())) {
					writeZipEntry(zipOutputStream, path.getKey(), inputStream);
				}
			}
		}

		applyChanges(file, changes.toByteArray());
	}

	private static void requireNoEntry(ZipFile zipFile, Path file, String path) {
		if (zipFile.getEntry(path) != null) {
			throw new IllegalArgumentException("Zip file (%s) already contains entry (%s)".formatted(file.getFileName().toString(), path));
		}
	}

	private static void applyChanges(Path file, byte[] changes) throws IOException {
		final Path tempFile = file.resolveSibling(file.getFileName() + ".tmp");

		if (!RawZipCopier.copy(file, changes, tempFile)) {
			recompressZip(file, changes, tempFile);
		}

		Files.move(tempFile, file, StandardCopyOption.REPLACE_EXISTING);
	}

	private static void recompressZip(Path file, byte[] changes, Path output) throws IOException {
		Map<String, byte[]> changedEntries = new LinkedHashMap<>();

		try (var zipInputStream = new ZipInputStream(new ByteArrayInputStream(changes))) {
			ZipEntry entry;

			while ((entry = zipInputStream.getNextEntry()) != null) {
				changedEntries.put(entry.getName(), zipInputStream.readAllBytes());
			}
		}

		try (var zipFile = new ZipFile(file.toFile());
				var zipOutputStream = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(output)))) {
			for (ZipEntry entry : zipFile.stream().toArray(ZipEntry[]::new)) {
				byte[] changed = changedEntries.remove(entry.getName());

				if (changed != null) {
					writeZipEntry(zipOutputStream, entry.getName(), new ByteArrayInputStream(changed));
				} else {
					copyZipEntry(zipOutputStream, entry, zipFile.getInputStream(entry));
				}
			}

			for (Map.Entry<String, byte[]> newEntry : changedEntries.entrySet()) {
				writeZipEntry(zipOutputStream, newEntry.getKey(), new ByteArrayInputStream(newEntry.getValue()));
			}
		}
	}

	private static void writeZipEntry(ZipOutputStream zipOutputStream, String path, InputStream inputStream) throws IOException {
		var entry = new ZipEntry(path);
		setConstantFileTime(entry);
		copyZipEntry(zipOutputStream, entry, inputStream);
	}

	private static void copyZipEntry(ZipOutputStream zipOutputStream, ZipEntry entry, InputStream inputStream) throws IOException {
		zipOutputStream.putNextEntry(entry);
		inputStream.transferTo(zipOutputStream);
		zipOutputStream.closeEntry();
	}

	private static void copyUncompressedZipEntry(ZipOutputStream zipOutputStream, ZipEntry entry, InputStream inputStream) throws IOException {
		// We need to read the entire input stream to calculate the CRC32 checksum and the size of the entry.
		final byte[] data = inputStream.readAllBytes();

		var crc = new CRC32();
		crc.update(data);
		entry.setCrc(crc.getValue());
		entry.setSize(data.length);
		entry.setCompressedSize(data.length);

		zipOutputStream.putNextEntry(entry);
		zipOutputStream.write(data, 0, data.length);
		zipOutputStream.closeEntry();
	}

	private static void setConstantFileTime(ZipEntry entry) {
		// See https://github.com/openjdk/jdk/blob/master/test/jdk/java/util/zip/ZipFile/ZipEntryTimeBounds.java
		entry.setTime(new GregorianCalendar(1980, Calendar.JANUARY, 1, 0, 0, 0).getTimeInMillis());
	}

	@MagicConstant(valuesFromClass = ZipOutputStream.class)
	private static int zipOutputStreamCompressionMethod(ZipEntryCompression compression) {
		return switch (compression) {
		case STORED -> ZipOutputStream.STORED;
		case DEFLATED -> ZipOutputStream.DEFLATED;
		};
	}

	@MagicConstant(valuesFromClass = ZipEntry.class)
	private static int zipEntryCompressionMethod(ZipEntryCompression compression) {
		return switch (compression) {
		case STORED -> ZipEntry.STORED;
		case DEFLATED -> ZipEntry.DEFLATED;
		};
	}
}
