/*
 * This file is part of fabric-loom, licensed under the MIT License (MIT).
 *
 * Copyright (c) 2016-2022 FabricMC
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

import java.nio.charset.StandardCharsets

import spock.lang.Specification
import spock.lang.Unroll

import net.fabricmc.loom.test.util.GradleProjectTestTrait
import net.fabricmc.loom.util.ZipUtils

import static net.fabricmc.loom.test.LoomTestConstants.*
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS

class DecompileTest extends Specification implements GradleProjectTestTrait {
	static final String MAPPINGS = "21w13a-net.fabricmc.yarn.21w13a.21w13a+build.30-v2"
	static final boolean REMAP_JSR_DEFAULT = true

	@Unroll
	def "#decompiler gradle #version"() {
		setup:
		def gradle = gradleProject(project: "decompile", version: version)

		when:
		def result = gradle.run(task: task)

		then:
		result.task(":${task}").outcome == SUCCESS

		where:
		decompiler | task | version
		'cfr' | "genSourcesWithCfr" | PRE_RELEASE_GRADLE
		'vineflower' | "genSourcesWithVineflower" | PRE_RELEASE_GRADLE
	}

	@Unroll
	def "custom decompiler (gradle #version)"() {
		setup:
		def gradle = gradleProject(project: "minimalBase", version: version)
		gradle.buildSrc("decompile")
		gradle.buildGradle << '''
                dependencies {
                    minecraft "com.mojang:minecraft:1.18.1"
                    mappings "net.fabricmc:yarn:1.18.1+build.18:v2"
                }
            '''
		when:
		def result = gradle.run(task: "genSourcesWithCustom", args: ["--use-cache", "--info"])

		then:
		result.task(":genSourcesWithCustom").outcome == SUCCESS
		result.task(":preDecompile").outcome == SUCCESS
		result.output.contains("Writing test file")
		result.output.contains("Running custom decompiler")
		result.output.contains("Not using decompile cache.")

		where:
		version << STANDARD_TEST_VERSIONS
	}

	def "decompile cache"() {
		setup:
		def gradle = gradleProject(project: "minimalBase", version: PRE_RELEASE_GRADLE, gradleHomeDir: File.createTempDir())
		gradle.buildSrc("decompile")
		gradle.buildGradle << '''
                dependencies {
                    minecraft "com.mojang:minecraft:1.20.4"
                    mappings "net.fabricmc:yarn:1.20.4+build.3:v2"
                }
		'''

		when:
		def result = gradle.run(tasks: ["genSourcesWithVineflower"], args: ["--use-cache", "--info"])

		// Add fabric API to the project, this introduces some transitive access wideners
		gradle.buildGradle << '''
                dependencies {
                    modImplementation "net.fabricmc.fabric-api:fabric-api:0.96.4+1.20.4"
                }
		'''

		def result2 = gradle.run(tasks: ["genSourcesWithVineflower"], args: ["--use-cache", "--info"])

		// And run again, with no changes
		def result3 = gradle.run(tasks: ["genSourcesWithVineflower"], args: ["--use-cache", "--info"])

		then:
		result.task(":genSourcesWithVineflower").outcome == SUCCESS
		result2.task(":genSourcesWithVineflower").outcome == SUCCESS
		result3.task(":genSourcesWithVineflower").outcome == SUCCESS
	}

	// https://github.com/FabricMC/fabric-loom/issues/1362
	@Unroll
	def "CFR legacy"() {
		setup:
		def gradle = gradleProject(project: "minimalBaseNoRemap", version: PRE_RELEASE_GRADLE)
		gradle.buildGradle << '''
				loom {
					clientOnlyMinecraftJar()
				}

                dependencies {
                    minecraft "com.mojang:minecraft:c0.30_01c"
                }
		'''

		when:
		def result = gradle.run(task: "genSourcesWithCfr")

		then:
		result.task(":genSourcesWithCfr").outcome == SUCCESS
	}

	def "Remap JSR annotations to JetBrains #remapJsrAnnotations"() {
		setup:
		def gradle = gradleProject(project: "unpick", version: PRE_RELEASE_GRADLE)
		gradle.buildGradle << """
            loom {
                remapJsrAnnotationsToJetBrains = ${remapJsrAnnotations}
            }
            """.stripIndent()
		when:
		def result = gradle.run(tasks: [
			"genSourcesWithVineflower",
			"--info"
		])
		def source = getClassSource(gradle, "net/minecraft/util/annotation/MethodsReturnNonnullByDefault.java", remapJsrAnnotations != REMAP_JSR_DEFAULT)

		then:
		result.task(":genSourcesWithVineflower").outcome == SUCCESS
		source.contains(remapJsrAnnotations ? "@NotNull" : "@Nonnull")
		source.contains(remapJsrAnnotations ? "import org.jetbrains.annotations.NotNull;" : "import javax.annotation.Nonnull;")
		!source.contains(remapJsrAnnotations ? "@Nonnull" : "@NotNull")
		!source.contains(remapJsrAnnotations ? "import javax.annotation.Nonnull;" : "import org.jetbrains.annotations.NotNull;")

		where:
		remapJsrAnnotations << [true, false]
	}

	private static String getClassSource(GradleProject gradle, String classname, boolean local, String mappings = MAPPINGS) {
		File sourcesJar = local ? gradle.getGeneratedLocalSources(mappings) : gradle.getGeneratedSources(mappings)
		return new String(ZipUtils.unpack(sourcesJar.toPath(), classname), StandardCharsets.UTF_8)
	}
}
