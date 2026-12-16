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

package net.fabricmc.loom.configuration.ide.idea;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import groovy.xml.XmlUtil;
import org.gradle.api.Project;
import org.jspecify.annotations.Nullable;

import net.fabricmc.loom.api.RunConfiguration;
import net.fabricmc.loom.configuration.ide.RunConfigUtils;
import net.fabricmc.loom.task.LoomTasks;

public final class GradleTaskIntellijRunConfigWriter extends AbstractIntellijRunConfigWriter {
	/**
	 * Files that identify a directory as an IntelliJ project root.
	 *
	 * <p>Loom creates {@code .idea/runConfigurations} itself when syncing run configurations, so the
	 * presence of a {@code .idea} directory alone is not enough to identify the IntelliJ project
	 * root.
	 */
	private static final List<String> INTELLIJ_PROJECT_MARKERS = List.of(
			"workspace.xml",
			"modules.xml",
			"misc.xml",
			"compiler.xml",
			"vcs.xml",
			".name"
	);

	/**
	 * The {@code externalProjectPath} value written by older Loom versions for all Gradle run
	 * configurations.
	 */
	static final String LEGACY_EXTERNAL_PROJECT_PATH = "$PROJECT_DIR$";

	public GradleTaskIntellijRunConfigWriter(RunConfiguration run, Project project) {
		super(run, project);
	}

	@Override
	public String render() throws IOException {
		final String xml;

		try (InputStream input = IdeaSyncTask.class.getClassLoader().getResourceAsStream("idea_gradle_run_config_template.xml")) {
			xml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
		}

		String folderName = run.getIdeConfigFolder().getOrNull();
		String taskPath = project.getPath().equals(":")
				? ":" + LoomTasks.getRunConfigTaskName(run)
				: project.getPath() + ":" + LoomTasks.getRunConfigTaskName(run);

		return xml.replace("%NAME%", RunConfigUtils.getDisplayName(run, project))
				.replace("%TASK_NAME%", taskPath)
				.replace("%EXTERNAL_PROJECT_PATH%", XmlUtil.escapeXml(getExternalProjectPath()))
				.replace("%IDEA_FOLDER_NAME%", folderName == null ? "" : "folderName=\"" + XmlUtil.escapeXml(folderName) + "\"");
	}

	/**
	 * Returns the value used for {@code externalProjectPath} in the generated Gradle run
	 * configuration.
	 *
	 * <p>IntelliJ expands {@code $PROJECT_DIR$} to its project root, which is not necessarily the
	 * Gradle build root. If the Gradle root is an IntelliJ project itself, or no enclosing
	 * IntelliJ project can be identified, the existing {@code $PROJECT_DIR$} value is kept. If an
	 * enclosing directory is the IntelliJ project root, the Gradle root is expressed relative to it
	 * (for example {@code $PROJECT_DIR$/mod}).
	 */
	private String getExternalProjectPath() {
		File gradleRoot = project.getRootProject().getProjectDir().getAbsoluteFile();
		File intellijRoot = findIntellijProjectDirectory(gradleRoot);

		if (intellijRoot == null) {
			return LEGACY_EXTERNAL_PROJECT_PATH;
		}

		Path intellijRootPath = intellijRoot.toPath().toAbsolutePath().normalize();
		Path gradleRootPath = gradleRoot.toPath().toAbsolutePath().normalize();

		if (gradleRootPath.equals(intellijRootPath)) {
			return LEGACY_EXTERNAL_PROJECT_PATH;
		}

		String relativePath = intellijRootPath.relativize(gradleRootPath).toString().replace(File.separatorChar, '/');
		return LEGACY_EXTERNAL_PROJECT_PATH + "/" + relativePath;
	}

	/**
	 * Finds the IntelliJ project root enclosing the Gradle root, or the Gradle root itself when it
	 * is an IntelliJ project.
	 */
	private static @Nullable File findIntellijProjectDirectory(File gradleRoot) {
		if (isIntellijProjectDirectory(gradleRoot.toPath())) {
			// The Gradle root is the IntelliJ project; preserve the existing $PROJECT_DIR$ behavior.
			return gradleRoot;
		}

		Path gradleRunConfigurations = resolveRunConfigurationsDirectory(gradleRoot.toPath());

		// Prefer an enclosing IntelliJ project whose run configuration directory is linked to the
		// one Loom writes to. This is the layout used when an IntelliJ project contains a nested
		// Gradle build and .idea/runConfigurations is a symlink into the Gradle project.
		for (File directory = gradleRoot.getParentFile(); directory != null; directory = directory.getParentFile()) {
			if (resolveRunConfigurationsDirectory(directory.toPath()).equals(gradleRunConfigurations)) {
				return directory;
			}
		}

		// Fall back to the nearest enclosing IntelliJ project.
		for (File directory = gradleRoot.getParentFile(); directory != null; directory = directory.getParentFile()) {
			if (isIntellijProjectDirectory(directory.toPath())) {
				return directory;
			}
		}

		return null;
	}

	private static boolean isIntellijProjectDirectory(Path directory) {
		Path dotIdea = directory.resolve(".idea");

		if (!Files.isDirectory(dotIdea)) {
			return false;
		}

		for (String marker : INTELLIJ_PROJECT_MARKERS) {
			if (Files.isRegularFile(dotIdea.resolve(marker))) {
				return true;
			}
		}

		return false;
	}

	private static Path resolveRunConfigurationsDirectory(Path projectDirectory) {
		Path dotIdea = resolveSymbolicLink(projectDirectory.resolve(".idea"));
		return resolveSymbolicLink(dotIdea.resolve("runConfigurations"));
	}

	private static Path resolveSymbolicLink(Path path) {
		try {
			return path.toRealPath();
		} catch (IOException e) {
			// The run configurations directory may not exist yet. If the path itself is a symlink,
			// resolve its target manually so that a not-yet-created target still identifies the
			// IntelliJ project.
			try {
				if (Files.isSymbolicLink(path)) {
					Path target = Files.readSymbolicLink(path);
					return path.getParent().resolve(target).toFile().getCanonicalFile().toPath();
				}
			} catch (IOException ignored) {
				// Fall through to the canonical path below.
			}

			try {
				return path.toFile().getCanonicalFile().toPath();
			} catch (IOException ignored) {
				return path.toAbsolutePath().normalize();
			}
		}
	}

	@Override
	public String getType() {
		return GRADLE_TASK_TYPE;
	}
}
