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

import java.util.ArrayList;
import java.util.List;

public class Arguments {
	public static List<String> split(String input) {
		List<String> arguments = new ArrayList<>();
		StringBuilder argument = new StringBuilder();
		boolean started = false;

		for (int i = 0; i < input.length(); i++) {
			char c = input.charAt(i);

			if (c == ' ') {
				if (started) {
					arguments.add(argument.toString());
					argument.setLength(0);
					started = false;
				}

				continue;
			}

			started = true;

			if (c == '\'' || c == '"') {
				int end = input.indexOf(c, i + 1);

				if (end == -1) {
					throw new IllegalArgumentException("Unclosed " + c + " at index " + i);
				}

				argument.append(input, i + 1, end);
				i = end;
			} else {
				argument.append(c);
			}
		}

		if (started) {
			arguments.add(argument.toString());
		}

		return arguments;
	}

	public static String join(List<String> args) {
		final var sb = new StringBuilder();
		boolean first = true;

		for (String arg : args) {
			if (!first) {
				sb.append(" ");
			}

			first = false;

			if (arg.contains(" ")) {
				sb.append("\"").append(arg).append("\"");
			} else {
				sb.append(arg);
			}
		}

		return sb.toString();
	}
}
