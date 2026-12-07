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

package net.fabricmc.loom.test.unit.providers

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

import spock.lang.Specification
import spock.lang.TempDir

import net.fabricmc.loom.configuration.providers.minecraft.mapped.ProcessedMinecraftCacheCleaner

class ProcessedMinecraftCacheCleanerTest extends Specification {
	@TempDir
	Path tempDir

	Path repo
	Path projectA
	Path projectB

	def setup() {
		repo = Files.createDirectories(tempDir.resolve("minecraftMaven"))
		projectA = Files.createDirectories(tempDir.resolve("a"))
		projectB = Files.createDirectories(tempDir.resolve("b"))
	}

	def "deletes the previous artifact when the project switches to a new one"() {
		given:
		def old = artifact("minecraft-merged-aaaa", "1.21.1-mappings")
		def current = artifact("minecraft-merged-bbbb", "1.21.1-mappings")

		when:
		update("a", projectA, [old])
		update("a", projectA, [current])

		then:
		Files.notExists(old)
		Files.notExists(old.parent) // empty artifact directory is removed too
		Files.exists(current)
	}

	def "keeps artifacts that another project still uses"() {
		given:
		def shared = artifact("minecraft-merged-aaaa", "1.21.1-mappings")
		def current = artifact("minecraft-merged-bbbb", "1.21.1-mappings")

		when:
		update("a", projectA, [shared])
		update("b", projectB, [shared])
		update("a", projectA, [current])

		then:
		Files.exists(shared)
		Files.exists(current)

		when: "the last user moves away too"
		update("b", projectB, [current])

		then:
		Files.notExists(shared)
		Files.exists(current)
	}

	def "only deletes the version directory, not sibling versions of the same artifact"() {
		given:
		def oldVersion = artifact("minecraft-merged-aaaa", "1.21.1-mappings")
		def otherVersion = artifact("minecraft-merged-aaaa", "1.20.1-mappings")

		when:
		update("a", projectA, [oldVersion])
		update("b", projectB, [otherVersion])
		update("a", projectA, [])

		then:
		Files.notExists(oldVersion)
		Files.exists(otherVersion)
	}

	def "releasing removes the owner file"() {
		given:
		def old = artifact("minecraft-merged-aaaa", "1.21.1-mappings")

		when:
		update("a", projectA, [old])
		update("a", projectA, [])

		then:
		Files.notExists(old)
		Files.notExists(repo.resolve(".owners/a"))
	}

	def "deletes artifacts left behind without an owner"() {
		given:
		def legacy = create(artifact("minecraft-merged-cccc", "1.21.1-mappings"))
		def current = artifact("minecraft-merged-bbbb", "1.21.1-mappings")

		when:
		update("a", projectA, [current])

		then:
		Files.notExists(legacy)
		Files.exists(current)
	}

	def "drops owners whose project directory no longer exists"() {
		given:
		def abandoned = artifact("minecraft-merged-aaaa", "1.21.1-mappings")
		def current = artifact("minecraft-merged-bbbb", "1.21.1-mappings")
		update("b", projectB, [abandoned])
		Files.delete(projectB)

		when:
		update("a", projectA, [current])

		then:
		Files.notExists(abandoned)
		Files.notExists(repo.resolve(".owners/b"))
		Files.exists(current)
	}

	def "leaves unrelated files in the repo alone"() {
		given:
		def other = Files.createDirectories(repo.resolve("net/minecraft/something-else/1.0"))
		def otherGroup = Files.createDirectories(repo.resolve("loom/mappings/1.0"))

		when:
		update("a", projectA, [])

		then:
		Files.exists(other)
		Files.exists(otherGroup)
	}

	def "rejects artifact directories outside the repo"() {
		when:
		update("a", projectA, [tempDir.resolve("elsewhere")])

		then:
		thrown(IllegalArgumentException)
	}

	def "waits for a lock held by another process"() {
		given:
		def old = artifact("minecraft-merged-aaaa", "1.21.1-mappings")
		update("a", projectA, [old])

		def holder = tempDir.resolve("LockHolder.java")
		holder.text = """
			import java.nio.channels.FileChannel;
			import java.nio.file.Path;
			import java.nio.file.StandardOpenOption;

			public class LockHolder {
				public static void main(String[] args) throws Exception {
					try (var channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.CREATE, StandardOpenOption.WRITE); var lock = channel.lock()) {
						System.out.println("locked");
						System.out.flush();
						System.in.read();
					}
				}
			}
		"""
		def java = ProcessHandle.current().info().command().orElseThrow()
		def process = new ProcessBuilder(java, holder.toString(), repo.resolve(".owners/.lock").toString()).start()
		assert process.inputReader().readLine() == "locked"

		when:
		def cleanup = CompletableFuture.runAsync { update("a", projectA, []) }
		Thread.sleep(2000)
		def blocked = !cleanup.isDone()
		process.outputStream.close()
		cleanup.get(30, TimeUnit.SECONDS)

		then:
		blocked
		Files.notExists(old)

		cleanup:
		process?.destroyForcibly()
	}

	// Mirrors Loom: a project claims its artifact directories before it writes them.
	private void update(String owner, Path projectDir, List<Path> artifacts) {
		ProcessedMinecraftCacheCleaner.update(repo, owner, projectDir, artifacts)
		artifacts.each { create(it) }
	}

	private Path artifact(String name, String version) {
		return repo.resolve("net/minecraft/$name/$version")
	}

	private static Path create(Path dir) {
		Files.createDirectories(dir)
		Files.writeString(dir.resolve("${dir.parent.fileName}-${dir.fileName}.jar"), "jar")
		return dir
	}
}
