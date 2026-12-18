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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import com.sqlapp.data.schemas.*;

/**
 * Explicit full-log, exclusive pdrbal execution for modeled rebalancing HASH
 * tables.
 */
public final class HiRDBNativeRebalance {
	private HiRDBNativeRebalance() {
	}

	/**
	 * Prepares a one-shot pdrbal plan; never adds RD areas itself.
	 * 
	 * @param table     complete current table after the coordinated append
	 * @param directory new plan directory
	 * @return reviewable local native plan
	 * @throws IOException when preparation fails
	 */
	public static Plan prepare(Table table, Path directory) throws IOException {
		if (table.getSchemaName() == null || !table.getSchemaName().matches("[A-Z][A-Z0-9_]{0,29}")
				|| table.getName() == null || !table.getName().matches("[A-Z][A-Z0-9_]{0,29}"))
			throw new IllegalArgumentException("Native rebalance requires explicit uppercase ASCII identifiers");
		var p = table.getPartitioning();
		if (p == null || p.getPartitioningType() != PartitioningType.Hash || p.getSubPartitioningType() != null
				|| p.getPartitions().size() < 2 || p.getPartitions().size() > 1024
				|| !table.getSpecifics().getOrDefault("hirdb.HASH_NAME", "").matches("HASH[A-F]"))
			throw new UnsupportedOperationException(
					"Native pdrbal requires HASHA..HASHF one-dimensional rebalancing tables");
		if ("C".equals(table.getSpecifics().get("hirdb.CHECK_PEND"))
				|| "C".equals(table.getSpecifics().get("hirdb.CHECK_PEND2")))
			throw new IllegalArgumentException("Check-pending tables cannot be rebalanced");
		directory = directory.toAbsolutePath().normalize();
		if (directory.toString().chars().anyMatch(c -> c == '"' || c == '\r' || c == '\n' || c == 0 || c > 127))
			throw new IllegalArgumentException(
					"Native pdrbal artifacts require an ASCII path without quotes or newlines; no server charset is inferred");
		Files.createDirectory(directory);
		String name = table.getSchemaName() + "." + table.getName();
		var manifest = directory.resolve("rebalance.plan");
		Files.writeString(manifest, "pdrbal -k exclusive -t " + name
				+ " -i s -l a -c 100000\nCaller JDBC transaction does not contain this operation; failure/timeout requires reconciliation.\n",
				StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
		var control = directory.resolve("rebalance.ctl");
		Files.writeString(control, "report \"" + directory.resolve("result.txt") + "\"\n", StandardCharsets.UTF_8,
				StandardOpenOption.CREATE_NEW);
		return new Plan(name, manifest,
				Map.of(manifest, HiRDBNativeProcess.digest(manifest), control, HiRDBNativeProcess.digest(control)));
	}

	/**
	 * Native utility completion; a nonzero return may leave partially moved data.
	 * 
	 * @param exitCode observed native exit, or -1 on timeout
	 * @param timedOut whether local waiting timed out (server outcome uncertain)
	 * @param log      captured utility output
	 */
	public record Result(int exitCode, boolean timedOut, Path log) {
		/**
		 * Reports observed completion.
		 * 
		 * @return true only on native exit 0 without timeout
		 */
		public boolean completed() {
			return exitCode == 0 && !timedOut;
		}
	}

	/** Reviewable, one-shot native rebalancing plan. */
	public static final class Plan {
		private final String table;
		private final Path manifest;
		private final Map<Path, byte[]> fingerprints;

		private Plan(String table, Path manifest, Map<Path, byte[]> fingerprints) {
			this.table = table;
			this.manifest = manifest;
			this.fingerprints = Map.copyOf(fingerprints);
		}

		/**
		 * Returns the reviewable operation manifest.
		 * 
		 * @return UTF-8 manifest file
		 */
		public Path manifest() {
			return manifest;
		}

		/**
		 * Returns the detailed native output location.
		 * 
		 * @return package-local report written by pdrbal
		 */
		public Path report() {
			return manifest.resolveSibling("result.txt");
		}

		/**
		 * Describes the transaction boundary.
		 * 
		 * @return false, native initialization/movement/completion have their own
		 *         transactions
		 */
		public boolean supportsCallerTransactionAtomicity() {
			return false;
		}

		/**
		 * Builds a native argument vector without credentials or shell interpolation.
		 * 
		 * @param executable explicit installed pdrbal executable
		 * @return exclusive/full-log/per-row-index command
		 */
		public List<String> command(Path executable) {
			return List.of(executable.toAbsolutePath().toString(), "-k", "exclusive", "-t", table, "-i", "s", "-l", "a",
					"-c", "100000", manifest.resolveSibling("rebalance.ctl").toString());
		}

		/**
		 * Executes only once. No automatic retry is safe after an uncertain outcome.
		 * 
		 * @param executable  explicit installed pdrbal executable
		 * @param environment native PDDIR/PDUSER and installation environment
		 * @param timeout     positive local wait bound
		 * @return observed exit and log, not a proof of data equivalence
		 * @throws IOException          on file/launch/configuration failure
		 * @throws InterruptedException on interruption; server outcome is uncertain
		 */
		public Result execute(Path executable, Map<String, String> environment, Duration timeout)
				throws IOException, InterruptedException {
			for (var entry : fingerprints.entrySet())
				if (!MessageDigest.isEqual(entry.getValue(), HiRDBNativeProcess.digest(entry.getKey())))
					throw new IOException("Native rebalance artifact changed");
			if (Files.exists(report()))
				throw new IOException("Native rebalance report already exists");
			var r = HiRDBNativeProcess.execute(command(executable), manifest.getParent(),
					manifest.resolveSibling("pdrbal.log"), environment, timeout);
			return new Result(r.exitCode(), r.timedOut(), r.log());
		}
	}
}
