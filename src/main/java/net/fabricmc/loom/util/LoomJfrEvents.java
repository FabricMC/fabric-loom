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

package net.fabricmc.loom.util;

import java.util.function.Consumer;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import org.jspecify.annotations.Nullable;

public final class LoomJfrEvents {
	private LoomJfrEvents() {
	}

	public static <E extends Event> Scope start(E event, Consumer<E> populate) {
		event.begin();

		return () -> {
			event.end();

			if (event.shouldCommit()) {
				populate.accept(event);
				event.commit();
			}
		};
	}

	@FunctionalInterface
	public interface Scope extends AutoCloseable {
		@Override
		void close();
	}

	@Name("net.fabricmc.loom.ProvideMinecraft")
	@Label("Provide Minecraft")
	@Category("Loom")
	@StackTrace(false)
	public static final class ProvideMinecraft extends Event {
		@Label("Project Path")
		public @Nullable String project;
	}

	@Name("net.fabricmc.loom.ProcessMinecraftJar")
	@Label("Process Minecraft Jar")
	@Category("Loom")
	@StackTrace(false)
	public static final class ProcessMinecraftJar extends Event {
		@Label("Project Path")
		public @Nullable String project;

		@Label("Processor")
		public @Nullable String processor;

		@Label("Jar")
		public @Nullable String jar;
	}

	@Name("net.fabricmc.loom.ScanModDependencies")
	@Label("Scan Mod Dependencies")
	@Category("Loom")
	@StackTrace(false)
	public static final class ScanModDependencies extends Event {
		@Label("Project Path")
		public @Nullable String project;
	}

	@Name("net.fabricmc.loom.ModifyManifest")
	@Label("Modify Manifest")
	@Category("Loom")
	@StackTrace(false)
	public static final class ModifyManifest extends Event {
		@Label("Task Path")
		public @Nullable String task;

		@Label("Jar")
		public @Nullable String jar;
	}

	@Name("net.fabricmc.loom.NestJars")
	@Label("Nest Jars")
	@Category("Loom")
	@StackTrace(false)
	public static final class NestJars extends Event {
		@Label("Task Path")
		public @Nullable String task;

		@Label("Jar")
		public @Nullable String jar;
	}
}
