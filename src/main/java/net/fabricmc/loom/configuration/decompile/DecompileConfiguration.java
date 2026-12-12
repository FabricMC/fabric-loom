/*
 * This file is part of fabric-loom, licensed under the MIT License (MIT).
 *
 * Copyright (c) 2022 FabricMC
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

package net.fabricmc.loom.configuration.decompile;

import org.gradle.api.Project;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;

import net.fabricmc.loom.LoomGradleExtension;
import net.fabricmc.loom.configuration.providers.minecraft.MinecraftJar;
import net.fabricmc.loom.configuration.providers.minecraft.mapped.AbstractMappedMinecraftProvider;
import net.fabricmc.loom.configuration.providers.minecraft.mapped.MappedMinecraftProvider;
import net.fabricmc.loom.task.AbstractRemapJarTask;
import net.fabricmc.loom.task.GenerateSourcesTask;

public abstract class DecompileConfiguration<T extends MappedMinecraftProvider> {
	static final String DEFAULT_DECOMPILER = "Vineflower";

	protected final Project project;
	protected final T minecraftProvider;
	protected final LoomGradleExtension extension;

	public DecompileConfiguration(Project project, T minecraftProvider) {
		this.project = project;
		this.minecraftProvider = minecraftProvider;
		this.extension = LoomGradleExtension.get(project);
	}

	public abstract String getTaskName(MinecraftJar.Type type);

	public abstract void afterEvaluation();

	public Provider<RegularFile> getDefaultClassesJar(MinecraftJar.Type type) {
		final String taskName = getTaskName(type) + "With" + DEFAULT_DECOMPILER;
		return project.getTasks().named(taskName, GenerateSourcesTask.class).flatMap(GenerateSourcesTask::getClassesOutputJar);
	}

	protected void configureJar(GenerateSourcesTask task, MinecraftJar jar) {
		task.getInputJarName().set(jar.getName());
		task.getClassesInputJar().set(getDecompileInput(jar));

		if (extension.getMinecraftJarProcessorTasks().isEnabled()) {
			final String path = "loom/" + task.getName() + "/minecraft-" + jar.getName();
			final var buildDirectory = project.getLayout().getBuildDirectory();
			task.getClassesOutputJar().set(buildDirectory.file(path + ".jar"));
			task.getSourcesOutputJar().set(buildDirectory.file(path + "-sources.jar"));
		} else {
			task.mustRunAfter(project.getTasks().withType(AbstractRemapJarTask.class));
			task.getClassesOutputJar().fileValue(jar.toFile());
			task.getSourcesOutputJar().fileValue(GenerateSourcesTask.getJarFileWithSuffix("-sources.jar", jar.getPath()));
		}

		for (MinecraftJar other : minecraftProvider.getMinecraftJars()) {
			if (other.getType() != jar.getType()) {
				task.getMinecraftCompileLibraries().from(getDecompileInput(other));
			}
		}
	}

	private Provider<RegularFile> getDecompileInput(MinecraftJar jar) {
		final var processors = extension.getMinecraftJarProcessorTasks();

		if (processors.isEnabled()) {
			return processors.getOutput(jar.getType());
		}

		return project.getObjects().fileProperty().fileValue(AbstractMappedMinecraftProvider.getBackupJarPath(jar).toFile());
	}
}
