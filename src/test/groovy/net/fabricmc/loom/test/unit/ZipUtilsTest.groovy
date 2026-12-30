/*
 * This file is part of fabric-loom, licensed under the MIT License (MIT).
 *
 * Copyright (c) 2021 FabricMC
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

package net.fabricmc.loom.test.unit

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.ZoneId
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

import com.google.gson.JsonObject
import org.gradle.api.tasks.bundling.ZipEntryCompression
import spock.lang.Specification

import net.fabricmc.loom.util.Checksum
import net.fabricmc.loom.util.FileSystemUtil
import net.fabricmc.loom.util.Pair
import net.fabricmc.loom.util.ZipReprocessorUtil
import net.fabricmc.loom.util.ZipUtils

class ZipUtilsTest extends Specification {
	def "pack"() {
		given:
		def dir = File.createTempDir()
		def zip = File.createTempFile("loom-zip-test", ".zip").toPath()
		new File(dir, "test.txt").text = "This is a test of packing"

		when:
		ZipUtils.pack(dir.toPath(), zip)

		then:
		Files.exists(zip)
		ZipUtils.contains(zip, "test.txt")
		!ZipUtils.contains(zip, "nope.txt")
		new String(ZipUtils.unpack(zip, "test.txt"), StandardCharsets.UTF_8) == "This is a test of packing"
	}

	def "transform string"() {
		given:
		def dir = File.createTempDir()
		def zip = File.createTempFile("loom-zip-test", ".zip").toPath()
		new File(dir, "test.txt").text = "This is a test of transforming"

		when:
		ZipUtils.pack(dir.toPath(), zip)
		def transformed = ZipUtils.transformString(zip, [
			new Pair<String, ZipUtils.UnsafeUnaryOperator<String>>("test.txt", new ZipUtils.UnsafeUnaryOperator<String>() {
				@Override
				String apply(String arg) throws IOException {
					return arg.toUpperCase()
				}
			})
		])

		then:
		transformed == 1
		ZipUtils.contains(zip, "test.txt")
		new String(ZipUtils.unpack(zip, "test.txt"), StandardCharsets.UTF_8) == "THIS IS A TEST OF TRANSFORMING"
	}

	def "replace string"() {
		given:
		def dir = File.createTempDir()
		def zip = File.createTempFile("loom-zip-test", ".zip").toPath()
		new File(dir, "test.txt").text = "This has not been replaced"

		when:
		ZipUtils.pack(dir.toPath(), zip)
		ZipUtils.replace(zip, "test.txt", "This has been replaced".bytes)

		then:
		ZipUtils.contains(zip, "test.txt")
		new String(ZipUtils.unpack(zip, "test.txt"), StandardCharsets.UTF_8) == "This has been replaced"
	}

	def "add file"() {
		given:
		def dir = File.createTempDir()
		def zip = File.createTempFile("loom-zip-test", ".zip").toPath()
		new File(dir, "test.txt").text = "This is original"

		when:
		ZipUtils.pack(dir.toPath(), zip)
		ZipUtils.add(zip, "test2.txt", "This has been added".bytes)

		then:
		ZipUtils.contains(zip, "test.txt")
		ZipUtils.contains(zip, "test2.txt")
		new String(ZipUtils.unpack(zip, "test.txt"), StandardCharsets.UTF_8) == "This is original"
		new String(ZipUtils.unpack(zip, "test2.txt"), StandardCharsets.UTF_8) == "This has been added"
	}

	def "unpack all"() {
		given:
		def input = File.createTempDir()
		def output = File.createTempDir()

		def zip = File.createTempFile("loom-zip-test", ".zip").toPath()
		new File(input, "test.txt").text = "This is a test of unpacking all"

		def outputFile = new File(output, "test.txt")

		when:
		ZipUtils.pack(input.toPath(), zip)
		ZipUtils.unpackAll(zip, output.toPath())

		then:
		outputFile.exists()
		outputFile.text == "This is a test of unpacking all"
	}

	def "unpack reads unsaved changes from an open file system"() {
		given:
		def dir = File.createTempDir()
		def zip = File.createTempFile("loom-zip-test", ".zip").toPath()
		new File(dir, "test.txt").text = "saved"
		ZipUtils.pack(dir.toPath(), zip)

		when:
		def fs = FileSystemUtil.getJarFileSystem(zip, false)
		Files.writeString(fs.getPath("test2.txt"), "unsaved")
		def unsaved = ZipUtils.unpack(zip, "test2.txt")
		fs.close()

		then:
		unsaved == "unsaved".bytes
		ZipUtils.unpack(zip, "test.txt") == "saved".bytes
	}

	def "is zip"() {
		setup:
		// Create zip
		def dir = Files.createTempDirectory("loom-zip-test")
		def zip = Files.createTempFile("loom-zip-test", ".zip")
		def fileInside = dir.resolve("text.txt")
		Files.writeString(fileInside, "hello world")
		ZipUtils.pack(dir, zip)

		when:
		def result = ZipUtils.isZip(zip)

		then:
		result
	}

	def "is not zip"() {
		setup:
		def textFile = Files.createTempFile("loom-zip-test", ".txt")
		Files.writeString(textFile, "hello world")

		when:
		def result = ZipUtils.isZip(textFile)

		then:
		!result
	}

	def "append zip entry"() {
		given:
		def currentTimezone = TimeZone.getDefault()
		TimeZone.setDefault(TimeZone.getTimeZone(ZoneId.of(timezone)))

		// Create a reproducible input zip
		def dir = Files.createTempDirectory("loom-zip-test")
		def zip = Files.createTempFile("loom-zip-test", ".zip")
		def fileInside = dir.resolve("text.txt")
		Files.writeString(fileInside, "hello world")
		ZipUtils.pack(dir, zip)
		ZipReprocessorUtil.reprocessZip(zip, true, false)

		when:
		// Add an entry to it
		ZipReprocessorUtil.appendZipEntry(zip, "fabric.mod.json", "Some text".getBytes(StandardCharsets.UTF_8))

		// Reset the timezone back
		TimeZone.setDefault(currentTimezone)

		then:
		ZipUtils.unpack(zip, "text.txt") == "hello world".bytes
		ZipUtils.unpack(zip, "fabric.mod.json") == "Some text".bytes
		Checksum.of(zip).sha1().hex() == "1b06cc0aaa65ab2b0d423fe33431ff5bd14bf9c8"

		where:
		timezone | _
		"UTC" | _
		"US/Central" | _
		"Europe/London" | _
		"Australia/Sydney" | _
		"Etc/GMT-6" | _
		"Etc/GMT+9" | _
	}

	def "transform zip entry copies the other entries without recompressing them"() {
		given:
		def zip = Files.createTempFile("loom-zip-test", ".zip")
		def content = ("hello world " * 100).bytes
		new ZipOutputStream(Files.newOutputStream(zip)).withCloseable { output ->
			output.setLevel(Deflater.NO_COMPRESSION)
			["a.txt", "b.txt", "c.txt"].each { name ->
				output.putNextEntry(new ZipEntry(name))
				output.write(content)
				output.closeEntry()
			}
		}
		def original = new ZipFile(zip.toFile()).withCloseable { file ->
			Collections.list(file.entries())
		}

		when:
		ZipReprocessorUtil.transformZipEntry(zip, "b.txt") { bytes ->
			"changed".bytes
		}
		def entries = new ZipFile(zip.toFile()).withCloseable { file ->
			Collections.list(file.entries())
		}

		then:
		ZipUtils.unpack(zip, "a.txt") == content
		ZipUtils.unpack(zip, "b.txt") == "changed".bytes
		ZipUtils.unpack(zip, "c.txt") == content
		entries*.name == ["a.txt", "b.txt", "c.txt"]
		entries[0].compressedSize == original[0].compressedSize
		entries[2].compressedSize == original[2].compressedSize
	}

	def "transform zip entry in a zip64 file"() {
		given:
		def zip = Files.createTempFile("loom-zip-test", ".zip")
		def count = 0x10000
		new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(zip))).withCloseable { output ->
			count.times { index ->
				output.putNextEntry(new ZipEntry(index + ".txt"))
				output.closeEntry()
			}
		}

		when:
		ZipReprocessorUtil.transformZipEntry(zip, "5.txt") { bytes ->
			"changed".bytes
		}
		def size = new ZipFile(zip.toFile()).withCloseable { file ->
			file.size()
		}

		then:
		ZipUtils.unpack(zip, "5.txt") == "changed".bytes
		size == count
	}

	def "transform json"() {
		given:
		def dir = File.createTempDir()
		def zip = File.createTempFile("loom-zip-test", ".zip").toPath()
		new File(dir, "test.json").text = """
		{
			"test": "This is a test of transforming"
		}
		"""
		ZipUtils.pack(dir.toPath(), zip)

		when:
		ZipUtils.transformJson(JsonObject.class, zip, "test.json") { json ->
			def test = json.get("test").getAsString()
			json.addProperty("test", test.toUpperCase())
			json
		}

		def transformed = ZipUtils.unpackJson(zip, "test.json", JsonObject.class)

		then:
		transformed.get("test").asString == "THIS IS A TEST OF TRANSFORMING"
	}

	// Also see: ClosedZipFSReproducer
	def "unrecoverable error"() {
		given:
		def dir = File.createTempDir()
		def zip = File.createTempFile("loom-zip-test", ".zip").toPath()
		new File(dir, "test.json").text = """
		{
			"test": "This is a test of transforming"
		}
		"""
		ZipUtils.pack(dir.toPath(), zip)

		when:
		ZipUtils.transformJson(JsonObject.class, zip, "test.json") { json ->
			// Before we close the ZipFS do something to prevent the zip from being written on close
			// E.G lock the file
			Files.delete(zip)
			Files.createDirectories(zip)
			Files.createFile(zip.resolve("lock"))

			json
		}
		then:
		thrown FileSystemUtil.UnrecoverableZipException
	}

	def "reprocess uncompressed"() {
		given:
		// Create a reproducible input zip
		def dir = Files.createTempDirectory("loom-zip-test")
		def zip = Files.createTempFile("loom-zip-test", ".zip")
		def fileInside = dir.resolve("text.txt")
		Files.writeString(fileInside, "hello world")
		ZipUtils.pack(dir, zip)

		when:
		ZipReprocessorUtil.reprocessZip(zip, true, false, ZipEntryCompression.STORED)

		then:
		ZipUtils.unpack(zip, "text.txt") == "hello world".bytes
		Checksum.of(zip).sha1().hex() == "e699fa52a520553241aac798f72255ac0a912b05"
	}

	def "transform async"() {
		given:
		def dir = File.createTempDir()
		def zip = File.createTempFile("loom-zip-test", ".zip").toPath()
		new File(dir, "a.txt").text = "one"
		new File(dir, "b.txt").text = "two"

		when:
		ZipUtils.pack(dir.toPath(), zip)
		def transformed = ZipUtils.transformAsync(zip, [
			new Pair<String, ZipUtils.UnsafeUnaryOperator<byte[]>>("a.txt", new ZipUtils.UnsafeUnaryOperator<byte[]>() {
				@Override
				byte[] apply(byte[] arg) throws IOException {
					return new String(arg, StandardCharsets.UTF_8).toUpperCase().getBytes(StandardCharsets.UTF_8)
				}
			}),
			new Pair<String, ZipUtils.UnsafeUnaryOperator<byte[]>>("b.txt", new ZipUtils.UnsafeUnaryOperator<byte[]>() {
				@Override
				byte[] apply(byte[] arg) throws IOException {
					return new String(arg, StandardCharsets.UTF_8).toUpperCase().getBytes(StandardCharsets.UTF_8)
				}
			})
		])

		then:
		transformed == 2
		new String(ZipUtils.unpack(zip, "a.txt"), StandardCharsets.UTF_8) == "ONE"
		new String(ZipUtils.unpack(zip, "b.txt"), StandardCharsets.UTF_8) == "TWO"
	}

	def "transform async throws"() {
		given:
		def dir = File.createTempDir()
		def zip = File.createTempFile("loom-zip-test", ".zip").toPath()
		new File(dir, "a.txt").text = "one"

		when:
		ZipUtils.pack(dir.toPath(), zip)
		ZipUtils.transformAsync(zip, [
			new Pair<String, ZipUtils.UnsafeUnaryOperator<byte[]>>("a.txt", new ZipUtils.UnsafeUnaryOperator<byte[]>() {
				@Override
				byte[] apply(byte[] arg) throws IOException {
					throw new RuntimeException("Test exception")
				}
			})
		])

		then:
		thrown(RuntimeException)
	}
}
