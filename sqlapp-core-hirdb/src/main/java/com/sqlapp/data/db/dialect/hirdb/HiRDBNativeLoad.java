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
import java.math.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import com.sqlapp.data.converter.Converters;
import com.sqlapp.data.db.datatype.DataType;
import com.sqlapp.data.schemas.*;

/**
 * Explicit local pdload preparation; never selected as an automatic JDBC
 * transport.
 */
public final class HiRDBNativeLoad {
	private HiRDBNativeLoad() {
	}

	/**
	 * Writes an append-only extended-DAT package for a native local server utility.
	 *
	 * @param table         complete destination model with input rows in column
	 *                      order
	 * @param directory     new package directory (must not exist)
	 * @param serverCharset actual local server's input character encoding
	 * @return one-shot native execution plan with reviewable files
	 * @throws IOException on file, encoding or data validation failures
	 */
	public static Plan prepare(Table table, Path directory, Charset serverCharset) throws IOException {
		Objects.requireNonNull(table);
		Objects.requireNonNull(serverCharset);
		if (!Arrays.equals("abc".getBytes(serverCharset), new byte[] { 97, 98, 99 }))
			throw new IllegalArgumentException("pdload requires an ASCII-compatible server charset");
		identifier(table.getSchemaName());
		identifier(table.getName());
		if (table.getColumns().isEmpty()
				|| table.getTableType() != null && table.getTableType() != Table.TableType.File)
			throw new IllegalArgumentException("pdload requires a permanent table with columns");
		for (var col : table.getColumns()) {
			if (!Set.of(DataType.INT, DataType.SMALLINT, DataType.DECIMAL, DataType.NUMERIC, DataType.CHAR,
					DataType.VARCHAR, DataType.BLOB).contains(col.getDataType())
					|| col.getSpecifics().containsKey("hirdb.UDT_NAME")
					|| col.getSpecifics().containsKey("hirdb.SYSTEM_GENERATED"))
				throw new UnsupportedOperationException("Native DAT column is not supported: " + col.getName());
			if (col.getArrayDimension() != 0 && (col.getArrayDimension() != 1 || col.getArrayDimensionLowerBound() != 1
					|| col.getArrayDimensionUpperBound() < 2 || col.getArrayDimensionUpperBound() > 30000
					|| col.getDataType() == DataType.BLOB))
				throw new UnsupportedOperationException(
						"Native DAT arrays require supported scalar elements and inclusive bounds 1..N");
			if (col.getDataType() == DataType.BLOB && (col.getLength() == null || col.getLength() < 1))
				throw new IllegalArgumentException("Native BLOB requires an explicit positive length");
		}
		for (var c : table.getConstraints())
			if (!(c instanceof UniqueConstraint k) || !k.isPrimaryKey())
				throw new UnsupportedOperationException(
						"Native load requires separate verification of non-primary constraints");
		for (var index : table.getIndexes())
			if (index.getIndexType() != null && index.getIndexType() != IndexType.BTree)
				throw new UnsupportedOperationException(
						"Native DAT loading of cluster/plugin indexes is not implemented");
		directory = directory.toAbsolutePath().normalize();
		String sourcePath = directory.resolve("input.dat").toString();
		if (sourcePath.chars().anyMatch(ch -> ch == '"' || ch == '\r' || ch == '\n' || ch == 0))
			throw new IllegalArgumentException("Invalid native load path");
		Files.createDirectory(directory);
		var input = directory.resolve("input.dat");
		long rows = 0;
		int maximum = 1;
		var artifacts = new LinkedHashMap<Path, byte[]>();
		boolean hasBlob = table.getColumns().stream().anyMatch(c -> c.getDataType() == DataType.BLOB);
		boolean hasArray = table.getColumns().stream().anyMatch(c -> c.getArrayDimension() > 0);
		try (var out = Files.newBufferedWriter(input, serverCharset, StandardOpenOption.CREATE_NEW)) {
			for (var row : table.getRows()) {
				var line = new StringJoiner(",");
				for (var col : table.getColumns()) {
					if (row.isUnset(col))
						throw new IOException("Explicit native value required: " + col.getName());
					if (row.getOption(col) != null)
						throw new IOException("Native DAT does not accept row value options: " + col.getName());
					Object value = row.get(col);
					if (col.getDataType() == DataType.BLOB && value != null) {
						if (!(value instanceof byte[] bytes))
							throw new IOException("Native BLOB requires byte[]: " + col.getName());
						if (bytes.length > col.getLength())
							throw new IOException("Native BLOB length exceeded: " + col.getName());
						Path file = directory.resolve("lob-" + rows + "-" + col.getOrdinal() + ".bin");
						Files.write(file, bytes, StandardOpenOption.CREATE_NEW);
						artifacts.put(file, digest(file));
						line.add("\"" + file + "\"");
					} else if (col.getArrayDimension() > 0)
						line.add(array(value, col, serverCharset));
					else
						line.add(value(value, col, serverCharset));
				}
				String text = line + "\n";
				int length = encode(text, serverCharset).length;
				if (length > 1_000_000)
					throw new IOException("Native DAT record exceeds 1000000 bytes");
				maximum = Math.max(maximum, length);
				out.write(text);
				rows++;
			}
		}
		var control = directory.resolve("load.ctl");
		String text = "source \"" + sourcePath + "\" error=\"" + directory.resolve("error.log") + "\" maxreclen="
				+ Math.max(32, (maximum + 1023) / 1024) + "\n" + "extdat\n" + (hasArray ? "array elmtype=vv\n" : "")
				+ (hasBlob ? "lobdata\nlobmid localhost:\"" + directory.resolve("lob.mid") + "\"\n" : "")
				+ "option null_string=null dataerr=rollback lengover=err\n";
		Files.write(control, encode(text, serverCharset), StandardOpenOption.CREATE_NEW);
		artifacts.put(input, digest(input));
		artifacts.put(control, digest(control));
		return new Plan(table.getSchemaName() + "." + table.getName(), input, control, rows, artifacts, hasBlob);
	}

	private static String array(Object value, Column column, Charset charset) throws IOException {
		if (value == null) {
			if (column.isNotNull())
				throw new IOException("NULL native array: " + column.getName());
			return "0";
		}
		int size = value instanceof Collection<?> c ? c.size()
				: value.getClass().isArray() ? java.lang.reflect.Array.getLength(value) : -1;
		if (size < 0 || size > column.getArrayDimensionUpperBound())
			throw new IOException("Native array value/bound mismatch: " + column.getName());
		if (size == 0 && column.isNotNull())
			throw new IOException("Empty native array maps to NULL: " + column.getName());
		var scalar = column.clone().setArrayDimension(0).setArrayDimensionLowerBound(0).setArrayDimensionUpperBound(0)
				.setNotNull(false);
		var result = new StringJoiner(",");
		result.add(Integer.toString(size));
		if (value instanceof Collection<?> values)
			for (Object element : values)
				result.add(element(element, scalar, charset));
		else
			for (int n = 0; n < size; n++)
				result.add(element(java.lang.reflect.Array.get(value, n), scalar, charset));
		return result.toString();
	}

	private static String element(Object value, Column scalar, Charset charset) throws IOException {
		if (value != null && (value instanceof Collection<?> || value.getClass().isArray()))
			throw new IOException("Nested native arrays are not supported");
		return value(value, scalar, charset);
	}

	private static void identifier(String s) {
		if (s == null || !s.matches("[A-Z][A-Z0-9_]{0,29}"))
			throw new IllegalArgumentException(
					"Native pdload currently requires explicit uppercase ASCII schema/table identifiers");
	}

	private static byte[] encode(String text, Charset charset) throws IOException {
		var b = charset.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text));
		byte[] bytes = new byte[b.remaining()];
		b.get(bytes);
		return bytes;
	}

	private static String value(Object value, Column col, Charset charset) throws IOException {
		if (value == null) {
			if (col.isNotNull())
				throw new IOException("NULL for NOT NULL column: " + col.getName());
			return "";
		}
		try {
			if (col.getDataType() == DataType.CHAR || col.getDataType() == DataType.VARCHAR) {
				String text = Converters.getDefault().convertObject(value, String.class);
				if (text == null || text.isEmpty() || text.equals("*")
						|| text.chars().anyMatch(c -> c == 0 || c == '\r' || c == '\n'))
					throw new IOException(
							"Native DAT cannot preserve empty, null-marker or multiline text in this mode: "
									+ col.getName());
				if (col.getLength() == null || encode(text, charset).length > col.getLength())
					throw new IOException("Native character byte length exceeded: " + col.getName());
				return "\"" + text.replace("\"", "\"\"") + "\"";
			}
			BigDecimal decimal = Converters.getDefault().convertObject(value, BigDecimal.class);
			if (decimal == null)
				throw new IOException("Cannot convert native numeric value: " + col.getName());
			if (col.getDataType() == DataType.INT)
				return Integer.toString(decimal.intValueExact());
			if (col.getDataType() == DataType.SMALLINT) {
				int n = decimal.intValueExact();
				if (n < Short.MIN_VALUE || n > Short.MAX_VALUE)
					throw new ArithmeticException("SMALLINT range");
				return Integer.toString(n);
			}
			decimal = decimal.setScale(col.getScale() == null ? 0 : col.getScale(), RoundingMode.UNNECESSARY);
			if (col.getLength() == null || decimal.precision() > col.getLength())
				throw new IOException("Native DECIMAL precision exceeded: " + col.getName());
			return decimal.toPlainString();
		} catch (IllegalArgumentException | ArithmeticException ex) {
			throw new IOException("Invalid native value for " + col.getName(), ex);
		}
	}

	private static byte[] digest(Path path) throws IOException {
		return HiRDBNativeProcess.digest(path);
	}

	/**
	 * Native completion information; nonzero exits may require server recovery.
	 * 
	 * @param exitCode     observed exit code, or -1 for timeout
	 * @param timedOut     whether the wait bound expired (server outcome uncertain)
	 * @param log          captured native output
	 * @param suppliedRows input row count, not a verified database count
	 */
	public record Result(int exitCode, boolean timedOut, Path log, long suppliedRows) {
		/**
		 * Returns the native completion status.
		 * 
		 * @return true only for an observed normal native exit
		 */
		public boolean completed() {
			return !timedOut && exitCode == 0;
		}
	}

	/**
	 * Reviewable one-shot package; never participates in a caller's JDBC
	 * transaction.
	 */
	public static final class Plan {
		private final String table;
		private final Path input, control;
		private final long rows;
		private final Map<Path, byte[]> artifacts;
		private final boolean hasBlob;

		private Plan(String table, Path input, Path control, long rows, Map<Path, byte[]> artifacts, boolean hasBlob) {
			this.table = table;
			this.input = input;
			this.control = control;
			this.rows = rows;
			this.artifacts = Map.copyOf(artifacts);
			this.hasBlob = hasBlob;
		}

		/**
		 * Returns the input artifact.
		 * 
		 * @return materialized native input
		 */
		public Path input() {
			return input;
		}

		/**
		 * Returns the control artifact.
		 * 
		 * @return native control file
		 */
		public Path control() {
			return control;
		}

		/**
		 * Returns the planned input count.
		 * 
		 * @return supplied row count, not a post-load verification
		 */
		public long suppliedRows() {
			return rows;
		}

		/**
		 * Describes the transaction boundary.
		 * 
		 * @return false; pdload commits independently of JDBC
		 */
		public boolean supportsCallerTransactionAtomicity() {
			return false;
		}

		/**
		 * Builds an argument vector, without shell interpolation or credentials.
		 *
		 * @param executable explicit local pdload executable
		 * @return append mode, per-row index update and full logging arguments
		 */
		public List<String> command(Path executable) {
			var result = new ArrayList<>(List.of(executable.toAbsolutePath().toString(), "-e", "-i", "s", "-l", "a"));
			if (hasBlob) {
				result.add("-k");
				result.add("f");
			}
			result.add(table);
			result.add(control.toString());
			return List.copyOf(result);
		}

		/**
		 * Executes once on the explicitly configured local server. Any abnormal result
		 * requires reconciliation; never retry automatically.
		 *
		 * @param executable  explicit local pdload executable
		 * @param environment native PDDIR/PDUSER and other installation variables;
		 *                    credentials are passed only in the child environment
		 * @param timeout     positive process wait bound
		 * @return exit/log information; callers must verify loaded values/counts
		 * @throws IOException          for changed artifacts, invalid environment or
		 *                              launch failures
		 * @throws InterruptedException when interrupted (completion then uncertain)
		 */
		public Result execute(Path executable, Map<String, String> environment, Duration timeout)
				throws IOException, InterruptedException {
			for (var artifact : artifacts.entrySet())
				if (!MessageDigest.isEqual(artifact.getValue(), digest(artifact.getKey())))
					throw new IOException(
							"Native load package was changed after preparation: " + artifact.getKey().getFileName());
			var result = HiRDBNativeProcess.execute(command(executable), control.getParent(),
					control.resolveSibling("pdload.log"), environment, timeout);
			return new Result(result.exitCode(), result.timedOut(), result.log(), rows);
		}
	}
}
