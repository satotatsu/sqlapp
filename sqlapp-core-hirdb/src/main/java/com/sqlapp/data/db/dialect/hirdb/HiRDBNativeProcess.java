/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.sqlapp.data.db.dialect.hirdb;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Shared explicit, one-shot local utility runner; no elevation or retry. */
final class HiRDBNativeProcess {
	private HiRDBNativeProcess() {
	}

	record Result(int exitCode, boolean timedOut, Path log) {
	}

	static byte[] digest(Path path) throws IOException {
		try (var in = Files.newInputStream(path)) {
			var d = MessageDigest.getInstance("SHA-256");
			byte[] bytes = new byte[8192];
			int n;
			while ((n = in.read(bytes)) != -1)
				d.update(bytes, 0, n);
			return d.digest();
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
	}

	static Result execute(List<String> command, Path directory, Path log, Map<String, String> environment,
			Duration timeout) throws IOException, InterruptedException {
		Objects.requireNonNull(timeout);
		if (timeout.isZero() || timeout.isNegative())
			throw new IllegalArgumentException("Positive native timeout required");
		if (environment.get("PDDIR") == null || environment.get("PDUSER") == null)
			throw new IllegalArgumentException("Explicit PDDIR and PDUSER required for native execution");
		Files.createFile(log);
		var builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true)
				.redirectOutput(log.toFile());
		builder.environment().putAll(environment);
		var process = builder.start();
		process.getOutputStream().close();
		try {
			boolean finished = process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
			if (!finished) {
				process.destroyForcibly();
				return new Result(-1, true, log);
			}
			return new Result(process.exitValue(), false, log);
		} catch (InterruptedException ex) {
			process.destroyForcibly();
			Thread.currentThread().interrupt();
			throw ex;
		}
	}
}
