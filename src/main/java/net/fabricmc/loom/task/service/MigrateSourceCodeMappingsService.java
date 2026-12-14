/*
 * This file is part of fabric-loom, licensed under the MIT License (MIT).
 *
 * Copyright (c) 2024-2025 FabricMC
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

package net.fabricmc.loom.task.service;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.cadixdev.lorenz.MappingSet;
import org.cadixdev.mercury.Mercury;
import org.cadixdev.mercury.mixin.MixinRemapper;
import org.cadixdev.mercury.remapper.MercuryRemapper;
import org.gradle.api.JavaVersion;
import org.gradle.api.Project;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputDirectory;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;

import net.fabricmc.loom.LoomGradleExtension;
import net.fabricmc.loom.api.mappings.layered.MappingsNamespace;
import net.fabricmc.loom.configuration.providers.mappings.TinyMappingsService;
import net.fabricmc.loom.util.DeletingFileVisitor;
import net.fabricmc.loom.util.ExceptionUtil;
import net.fabricmc.loom.util.service.Service;
import net.fabricmc.loom.util.service.ServiceFactory;
import net.fabricmc.loom.util.service.ServiceType;
import net.fabricmc.lorenztiny.TinyMappingsJoiner;
import net.fabricmc.mappingio.tree.MappingTree;
import net.fabricmc.mappingio.tree.MappingTreeView;

public final class MigrateSourceCodeMappingsService extends Service<MigrateSourceCodeMappingsService.Options> {
	private static final ServiceType<Options, MigrateSourceCodeMappingsService> TYPE = new ServiceType<>(Options.class, MigrateSourceCodeMappingsService.class);

	public MigrateSourceCodeMappingsService(Options options, ServiceFactory serviceFactory) {
		super(options, serviceFactory);
	}

	public interface Options extends Service.Options {
		@Nested
		Property<MigrateMappingsService.Options> getMappings();
		@Nested
		Property<TinyMappingsService.Options> getSourceBaseMappings();
		@InputDirectory
		@PathSensitive(PathSensitivity.ABSOLUTE)
		DirectoryProperty getInputDir();
		@Input
		Property<String> getSourceCompatibility();
		@OutputDirectory
		DirectoryProperty getOutputDir();
	}

	public static Provider<Options> createOptions(Project project, Provider<String> targetMappings, DirectoryProperty inputDir, DirectoryProperty outputDir) {
		final JavaVersion javaVersion = project.getExtensions().getByType(JavaPluginExtension.class).getSourceCompatibility();

		return TYPE.create(project, (o) -> {
			o.getMappings().set(MigrateMappingsService.createOptions(project, targetMappings));
			o.getSourceBaseMappings().set(TinyMappingsService.createOptions(project, LoomGradleExtension.get(project).getMappingConfiguration().getBaseTinyMappings()));
			o.getSourceCompatibility().set(javaVersion.toString());
			o.getInputDir().set(inputDir);
			o.getOutputDir().set(outputDir);
		});
	}

	public void migrateMappings() throws IOException {
		final Path inputDir = getOptions().getInputDir().get().getAsFile().toPath();
		final Path outputDir = getOptions().getOutputDir().get().getAsFile().toPath();

		if (!Files.exists(inputDir) || !Files.isDirectory(inputDir)) {
			throw new IllegalArgumentException("Could not find input directory: " + inputDir.toAbsolutePath());
		}

		final Path canonicalInputDir = inputDir.toFile().getCanonicalFile().toPath();
		final Path canonicalOutputDir = outputDir.toFile().getCanonicalFile().toPath();

		if (canonicalInputDir.startsWith(canonicalOutputDir) || canonicalOutputDir.startsWith(canonicalInputDir)) {
			throw new IllegalArgumentException("Input and output directories must not overlap: " + inputDir + " and " + outputDir);
		}

		final MigrateMappingsService migrateMappingsService = getServiceFactory().get(getOptions().getMappings());
		final MappingsService sourceMappingsService = migrateMappingsService.getSourceMappingsService();
		final TinyMappingsService targetMappingsService = migrateMappingsService.getTargetMappingsService();
		final MappingTree sourceTree = sourceMappingsService.getMemoryMappingTree();
		final MappingTree targetTree = targetMappingsService.getMappingTree();
		final TinyMappingsService sourceBaseMappingsService = getServiceFactory().get(getOptions().getSourceBaseMappings().get());

		if (sameNames(sourceBaseMappingsService.getMappingTree(), targetTree)) {
			throw new IllegalArgumentException("Source and target mappings have identical class, field and method names; nothing to migrate");
		}

		final MappingSet mappingSet = new TinyMappingsJoiner(
				sourceTree, MappingsNamespace.NAMED.toString(),
				targetTree, MappingsNamespace.NAMED.toString(),
				MappingsNamespace.INTERMEDIARY.toString()
		).read();

		if (Files.exists(outputDir)) {
			DeletingFileVisitor.deleteDirectory(outputDir);
		}

		Files.createDirectories(outputDir);

		Mercury mercury = new Mercury();
		mercury.setGracefulClasspathChecks(true);
		mercury.setSourceCompatibility(getOptions().getSourceCompatibility().get());

		mercury.getProcessors().add(MixinRemapper.create(mappingSet));
		mercury.getProcessors().add(MercuryRemapper.create(mappingSet));

		for (File file : migrateMappingsService.getClasspath().getFiles()) {
			mercury.getClassPath().add(file.toPath());
		}

		try {
			mercury.rewrite(
					inputDir,
					outputDir
			);
		} catch (Exception e) {
			try {
				DeletingFileVisitor.deleteDirectory(outputDir);
			} catch (IOException ignored) {
				// Nope
			}

			throw ExceptionUtil.createDescriptiveWrapper(RuntimeException::new, "Failed to migrate mappings", e);
		}

		// clean file descriptors
		System.gc();
	}

	private static boolean sameNames(MappingTreeView source, MappingTreeView target) {
		String intermediary = MappingsNamespace.INTERMEDIARY.toString();
		String named = MappingsNamespace.NAMED.toString();

		if (source.getNamespaceId(intermediary) == MappingTreeView.NULL_NAMESPACE_ID || target.getNamespaceId(intermediary) == MappingTreeView.NULL_NAMESPACE_ID
				|| source.getNamespaceId(named) == MappingTreeView.NULL_NAMESPACE_ID || target.getNamespaceId(named) == MappingTreeView.NULL_NAMESPACE_ID) {
			return false;
		}

		Map<NameKey, String> sourceNames = mappedNames(source, intermediary, named);
		return !sourceNames.isEmpty() && sourceNames.equals(mappedNames(target, intermediary, named));
	}

	private static Map<NameKey, String> mappedNames(MappingTreeView tree, String intermediary, String named) {
		Map<NameKey, String> names = new HashMap<>();

		for (var cls : tree.getClasses()) {
			String owner = cls.getName(intermediary);

			if (owner == null) {
				continue;
			}

			putName(names, new NameKey("class", owner, "", ""), owner, cls.getName(named));

			for (var field : cls.getFields()) {
				String name = field.getName(intermediary);
				putName(names, new NameKey("field", owner, name, field.getDesc(intermediary)), name, field.getName(named));
			}

			for (var method : cls.getMethods()) {
				String name = method.getName(intermediary);
				putName(names, new NameKey("method", owner, name, method.getDesc(intermediary)), name, method.getName(named));
			}
		}

		return names;
	}

	private static void putName(Map<NameKey, String> names, NameKey key, String intermediary, String named) {
		if (intermediary != null && named != null && !intermediary.equals(named)) {
			names.put(key, named);
		}
	}

	private record NameKey(String kind, String owner, String name, String descriptor) { }
}
