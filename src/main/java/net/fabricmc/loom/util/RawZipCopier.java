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

package net.fabricmc.loom.util;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

final class RawZipCopier {
	private static final int LOCAL_HEADER_SIGNATURE = 0x04034b50;
	private static final int LOCAL_HEADER_SIZE = 30;
	private static final int DATA_DESCRIPTOR_SIGNATURE = 0x08074b50;
	private static final int DATA_DESCRIPTOR_FLAG = 1 << 3;
	private static final int CENTRAL_HEADER_SIGNATURE = 0x02014b50;
	private static final int CENTRAL_HEADER_SIZE = 46;
	private static final int END_SIGNATURE = 0x06054b50;
	private static final int END_SIZE = 22;
	private static final int ZIP64_VERSION = 45;
	private static final int UNSIGNED_SHORT_MAX = 0xFFFF;

	private RawZipCopier() {
	}

	static boolean copy(Path input, byte[] changes, Path output) throws IOException {
		try (FileChannel channel = FileChannel.open(input, StandardOpenOption.READ);
				Arena arena = Arena.ofConfined()) {
			if (channel.size() > Integer.MAX_VALUE) {
				return false;
			}

			ByteBuffer inputBuffer = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size(), arena).asByteBuffer();
			Map<String, RawEntry> entries = readEntries(inputBuffer);
			Map<String, RawEntry> changedEntries = readEntries(ByteBuffer.wrap(changes));

			if (entries == null || changedEntries == null) {
				return false;
			}

			entries.putAll(changedEntries);

			if (entries.size() >= UNSIGNED_SHORT_MAX) {
				return false;
			}

			write(entries.values(), output);
			return true;
		}
	}

	private static @Nullable Map<String, RawEntry> readEntries(ByteBuffer zip) {
		zip.order(ByteOrder.LITTLE_ENDIAN);
		int end = findEnd(zip);

		if (end < 0) {
			return null;
		}

		int count = getUnsignedShort(zip, end + 10);
		int position = zip.getInt(end + 16);

		if (count == UNSIGNED_SHORT_MAX || position < 0 || position + zip.getInt(end + 12) != end) {
			return null;
		}

		Map<String, RawEntry> entries = new LinkedHashMap<>();

		for (int i = 0; i < count; i++) {
			int nameLength = getUnsignedShort(zip, position + 28);
			int headerLength = CENTRAL_HEADER_SIZE + nameLength + getUnsignedShort(zip, position + 30) + getUnsignedShort(zip, position + 32);
			ByteBuffer localEntry = readLocalEntry(zip, position);

			if (localEntry == null) {
				return null;
			}

			String name = StandardCharsets.UTF_8.decode(zip.slice(position + CENTRAL_HEADER_SIZE, nameLength)).toString();

			if (entries.put(name, new RawEntry(localEntry, zip.slice(position, headerLength))) != null) {
				return null;
			}

			position += headerLength;
		}

		return entries;
	}

	private static @Nullable ByteBuffer readLocalEntry(ByteBuffer zip, int centralHeader) {
		int compressedSize = zip.getInt(centralHeader + 20);
		int start = zip.getInt(centralHeader + 42);

		if (zip.getInt(centralHeader) != CENTRAL_HEADER_SIGNATURE || compressedSize < 0 || start < 0) {
			return null;
		}

		if (zip.getInt(start) != LOCAL_HEADER_SIGNATURE || getUnsignedShort(zip, start + 4) >= ZIP64_VERSION) {
			return null;
		}

		int length = LOCAL_HEADER_SIZE + getUnsignedShort(zip, start + 26) + getUnsignedShort(zip, start + 28) + compressedSize;

		if ((getUnsignedShort(zip, start + 6) & DATA_DESCRIPTOR_FLAG) != 0) {
			length += zip.getInt(start + length) == DATA_DESCRIPTOR_SIGNATURE ? 16 : 12;
		}

		return zip.slice(start, length);
	}

	private static int findEnd(ByteBuffer zip) {
		int last = zip.limit() - END_SIZE;

		for (int position = last; position >= Math.max(0, last - UNSIGNED_SHORT_MAX); position--) {
			if (zip.getInt(position) == END_SIGNATURE && position + getUnsignedShort(zip, position + 20) == last) {
				return position;
			}
		}

		return -1;
	}

	private static void write(Collection<RawEntry> entries, Path output) throws IOException {
		var centralDirectory = new ByteArrayOutputStream();
		int position = 0;

		try (var outputStream = new BufferedOutputStream(Files.newOutputStream(output))) {
			for (RawEntry entry : entries) {
				byte[] localEntry = getBytes(entry.localEntry());
				byte[] centralHeader = getBytes(entry.centralHeader());
				ByteBuffer.wrap(centralHeader).order(ByteOrder.LITTLE_ENDIAN).putInt(42, position);

				outputStream.write(localEntry);
				centralDirectory.writeBytes(centralHeader);
				position += localEntry.length;
			}

			ByteBuffer end = ByteBuffer.allocate(END_SIZE).order(ByteOrder.LITTLE_ENDIAN);
			end.putInt(0, END_SIGNATURE);
			end.putShort(8, (short) entries.size());
			end.putShort(10, (short) entries.size());
			end.putInt(12, centralDirectory.size());
			end.putInt(16, position);

			centralDirectory.writeTo(outputStream);
			outputStream.write(end.array());
		}
	}

	private static byte[] getBytes(ByteBuffer buffer) {
		byte[] bytes = new byte[buffer.remaining()];
		buffer.get(bytes);
		return bytes;
	}

	private static int getUnsignedShort(ByteBuffer buffer, int index) {
		return Short.toUnsignedInt(buffer.getShort(index));
	}

	private record RawEntry(ByteBuffer localEntry, ByteBuffer centralHeader) {
	}
}
