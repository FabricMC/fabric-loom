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

package net.fabricmc.loom.test.integration

import spock.lang.Specification
import spock.lang.Unroll

import net.fabricmc.loom.test.util.GradleProjectTestTrait
import net.fabricmc.loom.util.ZipUtils

import static net.fabricmc.loom.test.LoomTestConstants.*
import static org.gradle.testkit.runner.TaskOutcome.FAILED
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS

class AccessWidenerTest extends Specification implements GradleProjectTestTrait {
	@Unroll
	def "accesswidener (gradle #version)"() {
		setup:
		def gradle = gradleProject(project: "accesswidener", version: version)
		when:
		def result = gradle.run(task: "build")
		then:
		result.task(":build").outcome == SUCCESS
		gradle.getOutputZipEntry("fabric-example-mod-1.0.0.jar", "modid.accesswidener") == expected().replaceAll('\r', '')
		where:
		version << STANDARD_TEST_VERSIONS
	}

	String expected() {
		new File("src/test/resources/accesswidener/expected.accesswidener").text
	}

	@Unroll
	def "transitive accesswidener (gradle #version)"() {
		setup:
		def gradle = gradleProject(project: "transitiveAccesswidener", version: version)
		ZipUtils.pack(new File(gradle.projectDir, "dummyDependency").toPath(), new File(gradle.projectDir, "dummy.jar").toPath())

		when:
		def result = gradle.run(task: "build")

		then:
		result.task(":build").outcome == SUCCESS

		where:
		version << STANDARD_TEST_VERSIONS
	}

	@Unroll
	def "transitive accesswidener official production (gradle #version)"() {
		setup:
		def gradle = gradleProject(project: "transitiveAccesswidenerOfficialProd", version: version)
		ZipUtils.pack(new File(gradle.projectDir, "dummyDependency").toPath(), new File(gradle.projectDir, "dummy.jar").toPath())

		when:
		def result = gradle.run(task: "build")

		then:
		result.task(":build").outcome == SUCCESS

		where:
		version << STANDARD_TEST_VERSIONS
	}

	@Unroll
	def "transitive accesswidener official production genSources (gradle #version)"() {
		setup:
		def gradle = gradleProject(project: "transitiveAccesswidenerOfficialProd", version: version)
		ZipUtils.pack(new File(gradle.projectDir, "dummyDependency").toPath(), new File(gradle.projectDir, "dummy.jar").toPath())

		when:
		def result = gradle.run(task: "genSources")

		then:
		result.task(":genSources").outcome == SUCCESS

		where:
		version << STANDARD_TEST_VERSIONS
	}

	def "changing the access widener deletes the previously processed minecraft jar"() {
		setup:
		def gradle = gradleProject(project: "accesswidener", version: DEFAULT_GRADLE)
		def processedRoot = new File(gradle.projectDir, ".gradle/loom-cache/minecraftMaven/net/minecraft")
		def processedArtifacts = {
			processedRoot.listFiles({ File f ->
				f.directory
			} as FileFilter)*.name.toSet()
		}

		when:
		gradle.run(task: "help")
		def before = processedArtifacts()

		new File(gradle.projectDir, "src/main/resources/modid.accesswidener").append("\n# changed\n")
		gradle.run(task: "help")
		def after = processedArtifacts()

		then:
		!before.isEmpty()
		after.size() == before.size()
		before.intersect(after).isEmpty()
	}

	def "check fails for an invalid access widener"() {
		setup:
		def gradle = gradleProject(project: "accesswidener", version: DEFAULT_GRADLE)
		new File(gradle.projectDir, "src/main/resources/modid.accesswidener").append('accessible\tclass\tnet/minecraft/DoesntExists')

		when:
		def result = gradle.run(task: "check", expectFailure: true)

		then:
		result.task(":validateAccessWidener").outcome == FAILED
		result.output.contains("Could not find class (net/minecraft/DoesntExists) on line 10")
		result.output.contains("access-widener validation failed for modid.accesswidener")
	}
}
