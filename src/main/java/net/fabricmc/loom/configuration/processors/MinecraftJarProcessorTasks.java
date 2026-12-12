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

package net.fabricmc.loom.configuration.processors;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.gradle.api.Action;
import org.gradle.api.Project;
import org.gradle.api.file.RegularFile;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.TaskProvider;

import net.fabricmc.loom.api.processor.MinecraftJarProcessorTask;
import net.fabricmc.loom.configuration.providers.minecraft.MinecraftJar;
import net.fabricmc.loom.util.Strings;

public final class MinecraftJarProcessorTasks {
	private boolean forceEnabled;
	private final List<Registration<?>> processors = new ArrayList<>();
	private final Map<MinecraftJar.Type, Provider<RegularFile>> outputs = new EnumMap<>(MinecraftJar.Type.class);

	public <T extends MinecraftJarProcessorTask> void add(String name, Class<T> type, Action<? super T> configure) {
		processors.add(new Registration<>(name, type, configure));
	}

	public void enable() {
		forceEnabled = true;
	}

	public boolean isEnabled() {
		return forceEnabled || !processors.isEmpty();
	}

	public Provider<RegularFile> getOutput(MinecraftJar.Type type) {
		return outputs.get(type);
	}

	public void register(Project project, List<MinecraftJar> jars) {
		if (!isEnabled()) {
			return;
		}

		for (MinecraftJar jar : jars) {
			final String suffix = jars.size() == 1 ? "" : Strings.capitalize(jar.getName());
			Provider<RegularFile> input = project.getObjects().fileProperty().fileValue(jar.toFile());

			for (Registration<?> processor : processors) {
				input = processor.register(project, suffix, input);
			}

			outputs.put(jar.getType(), input);
		}
	}

	private record Registration<T extends MinecraftJarProcessorTask>(String name, Class<T> type, Action<? super T> configure) {
		Provider<RegularFile> register(Project project, String suffix, Provider<RegularFile> input) {
			final String taskName = name + suffix;
			final TaskProvider<T> processor = project.getTasks().register(taskName, type, task -> {
				task.getInputJar().set(input);
				task.getOutputJar().set(project.getLayout().getBuildDirectory().file("loom/" + taskName + "/minecraft.jar"));
				configure.execute(task);
			});
			return processor.flatMap(MinecraftJarProcessorTask::getOutputJar);
		}
	}
}
