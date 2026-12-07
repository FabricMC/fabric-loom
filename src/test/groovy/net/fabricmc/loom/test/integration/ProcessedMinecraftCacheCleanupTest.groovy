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

package net.fabricmc.loom.test.integration

import spock.lang.Specification

import net.fabricmc.loom.test.util.GradleProjectTestTrait

import static net.fabricmc.loom.test.LoomTestConstants.DEFAULT_GRADLE

class ProcessedMinecraftCacheCleanupTest extends Specification implements GradleProjectTestTrait {
	def "processed minecraft jars are cleaned up across subprojects"() {
		setup:
		def gradle = gradleProject(project: "minimalBase", version: DEFAULT_GRADLE)
		gradle.buildGradle.text = ''
		def settings = new File(gradle.projectDir, 'settings.gradle')
		settings.text = "include 'first', 'second'"

		def repo = new File(gradle.projectDir, '.gradle/loom-cache/minecraftMaven')
		def processedRoot = new File(repo, 'net/minecraft')
		def processed = {
			(processedRoot.listFiles({ File f ->
				f.directory
			} as FileFilter) ?: [])*.name.toSet()
		}
		def owners = {
			(new File(repo, '.owners').listFiles({ File f ->
				!f.name.startsWith('.')
			} as FileFilter) ?: []).size()
		}

		subproject(gradle.projectDir, 'first', 'net/minecraft/world/GameRules$Acceptor')
		subproject(gradle.projectDir, 'second', 'net/minecraft/world/GameRules$Type')

		// Left behind by a Loom version without cleanup
		def legacy = new File(processedRoot, 'minecraft-merged-0123456789/1.16.5-legacy')
		legacy.mkdirs()
		new File(legacy, 'minecraft-merged-0123456789-1.16.5-legacy.jar').text = 'jar'

		when: "both subprojects use differently processed jars"
		gradle.run(task: 'help')
		def initial = processed()

		then:
		initial.size() == 2
		!legacy.parentFile.exists()
		owners() == 2

		when: "the first subproject changes its access widener"
		new File(gradle.projectDir, 'first/src/main/resources/modid.accesswidener').append('\n# changed\n')
		gradle.run(task: 'help')
		def afterChange = processed()

		then: "only the first subproject's old jar is gone"
		afterChange.size() == 2
		initial.intersect(afterChange).size() == 1
		owners() == 2

		when: "the second subproject no longer uses jar processors"
		def secondJar = afterChange.intersect(initial)
		new File(gradle.projectDir, 'second/build.gradle').text = buildGradle(false)
		gradle.run(task: 'help')

		then:
		processed() == afterChange - secondJar
		owners() == 1

		when: "the first subproject is deleted from the build"
		new File(gradle.projectDir, 'first').deleteDir()
		settings.text = "include 'second'"
		gradle.run(task: 'help')

		then:
		processed().isEmpty()
		owners() == 0
	}

	private static void subproject(File root, String name, String accessibleClass) {
		def dir = new File(root, name)
		def resources = new File(dir, 'src/main/resources')
		resources.mkdirs()
		new File(resources, 'modid.accesswidener').text = "accessWidener\tv1\tnamed\naccessible\tclass\t${accessibleClass}\n"
		new File(dir, 'build.gradle').text = buildGradle(true)
	}

	private static String buildGradle(boolean accessWidener) {
		return """
			plugins {
				id 'net.fabricmc.fabric-loom-remap'
			}

			dependencies {
				minecraft 'com.mojang:minecraft:1.16.5'
				mappings 'net.fabricmc:yarn:1.16.5+build.5:v2'
			}
			${accessWidener ? "loom { accessWidenerPath = file('src/main/resources/modid.accesswidener') }" : ''}
		"""
	}
}
