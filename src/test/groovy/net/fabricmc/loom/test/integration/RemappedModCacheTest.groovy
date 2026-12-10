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

import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import spock.lang.Specification
import spock.lang.Unroll

import net.fabricmc.loom.test.LoomTestVersions
import net.fabricmc.loom.test.util.GradleProjectTestTrait
import net.fabricmc.loom.util.ZipUtils

import static net.fabricmc.loom.test.LoomTestConstants.STANDARD_TEST_VERSIONS
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS

class RemappedModCacheTest extends Specification implements GradleProjectTestTrait {
	@Unroll
	def "minecraft jar configurations do not share remapped mods (gradle #version)"() {
		setup:
		// A mod with a statically remapped mixin, targeting a client only class.
		def mod = gradleProject(project: "minimalBase", version: version)

		mod.buildGradle << """
                dependencies {
                    minecraft "com.mojang:minecraft:1.21.11"
                    mappings loom.officialMojangMappings()
                    modImplementation "${LoomTestVersions.FABRIC_LOADER.mavenNotation()}"
                }
            """

		def mixin = new File(mod.projectDir, "src/main/java/example/MinecraftMixin.java")
		mixin.parentFile.mkdirs()
		mixin.text = """
                package example;

                import net.minecraft.client.Minecraft;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.At;
                import org.spongepowered.asm.mixin.injection.Inject;
                import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                @Mixin(Minecraft.class)
                public class MinecraftMixin {
                    @Inject(method = "tick", at = @At("HEAD"))
                    private void tick(CallbackInfo ci) {
                    }
                }
            """

		def fmj = new File(mod.projectDir, "src/main/resources/fabric.mod.json")
		fmj.parentFile.mkdirs()
		fmj.text = '{"schemaVersion": 1, "id": "testmod", "version": "1.0.0"}'

		def modResult = mod.run(task: "build")
		def modJar = mod.getOutputFile("fabric-example-mod-1.0.0.jar")

		// Sibling projects are configured alphabetically, so "dedicated" is the first to remap the mod.
		def gradle = gradleProject(project: "minimalBase", version: version)
		def projects = [
			"dedicated",
			"merged",
			"merged-again"
		]

		new File(gradle.projectDir, "testmod.jar").bytes = modJar.bytes
		new File(gradle.projectDir, "settings.gradle").text = projects.collect {
			"include '$it'"
		}.join("\n")
		gradle.buildGradle.text = """
                plugins {
                    id 'net.fabricmc.fabric-loom-remap' apply false
                }

                subprojects {
                    apply plugin: 'net.fabricmc.fabric-loom-remap'

                    dependencies {
                        minecraft "com.mojang:minecraft:1.21.11"
                        mappings loom.officialMojangMappings()
                        modImplementation "${LoomTestVersions.FABRIC_LOADER.mavenNotation()}"
                        modImplementation files(rootProject.file("testmod.jar"))
                    }

                    tasks.register("copyRemappedMod", Sync) {
                        from(configurations.runtimeClasspath) {
                            include "*testmod*"
                        }
                        into layout.buildDirectory.dir("remappedMod")
                    }
                }
            """

		projects.each {
			new File(gradle.projectDir, it).mkdirs()
		}

		new File(gradle.projectDir, "dedicated/build.gradle").text = "loom { serverOnlyMinecraftJar() }"

		when:
		def result = gradle.run(task: "copyRemappedMod")
		def remapped = projects.collectEntries {
			def jars = new File(gradle.projectDir, "$it/build/remappedMod").listFiles()
			assert jars.size() == 1
			[(it): jars[0]]
		}

		then:
		modResult.task(":build").outcome == SUCCESS
		result.task(":merged:copyRemappedMod").outcome == SUCCESS

		// The client class is only on the merged remap classpath, so only it can remap the mixin target.
		injectTarget(modJar) == ["method_1574"]
		injectTarget(remapped["merged"]) == ["tick"]
		injectTarget(remapped["merged-again"]) == ["tick"]

		// Projects with the same jar configuration still share the cache.
		remapped["merged"].name == remapped["merged-again"].name
		remapped["merged"].name != remapped["dedicated"].name

		where:
		version << STANDARD_TEST_VERSIONS
	}

	// The "method" value of the @Inject annotation in the test mod's mixin.
	private static Object injectTarget(File jar) {
		def mixin = new ClassNode()
		new ClassReader(ZipUtils.unpack(jar.toPath(), "example/MinecraftMixin.class")).accept(mixin, 0)

		def inject = mixin.methods.find {
			it.name == "tick"
		}.visibleAnnotations.find {
			it.desc.endsWith("/Inject;")
		}
		return inject.values[inject.values.indexOf("method") + 1]
	}
}
