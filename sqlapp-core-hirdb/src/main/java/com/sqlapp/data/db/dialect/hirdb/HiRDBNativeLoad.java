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
	 * XML String values use the server charset with a matching declaration; encoded
	 * XML byte arrays are preserved.
	 *
	 * @param table         complete destination model with input rows in column
	 *                      order
	 * @param directory     new package directory (must not exist)
	 * @param serverCharset actual local server's input character encoding
	 * @return one-shot native execution plan with reviewable files
	 * @throws IOException on file, encoding or data validation failures
	 */
	public static Plan prepare(Table table, Path directory, Charset serverCharset) throws IOException {
		return prepareRows(table, () -> table.getRows().stream().<Values>map(row -> column -> {
			if (row.isUnset(column))
				throw new IOException("Explicit native value required: " + column.getName());
			if (row.getOption(column) != null)
				throw new IOException("Native DAT does not accept row value options: " + column.getName());
			return row.get(column);
		}).iterator(), directory, serverCharset);
	}

	/**
	 * Prepares rows lazily without Schema Row's eager value conversion. Keys must
	 * exactly name every canonical column. Each consumed stream is closed; values
	 * in unconsumed rows remain owned by the caller.
	 *
	 * @param table         canonical destination columns and constraints
	 * @param rows          lazy raw values, including BLOB streams and XML readers
	 * @param directory     new package directory
	 * @param serverCharset actual server input encoding
	 * @return reviewable one-shot plan
	 * @throws IOException on input, encoding or file failures
	 */
	public static Plan prepare(Table table, Iterable<? extends Map<String, ?>> rows, Path directory,
			Charset serverCharset) throws IOException {
		Objects.requireNonNull(rows);
		return prepareRows(table, () -> new Iterator<Values>() {
			private final Iterator<? extends Map<String, ?>> source = rows.iterator();

			public boolean hasNext() {
				return source.hasNext();
			}

			public Values next() {
				var row = Objects.requireNonNull(source.next(), "Native input row");
				for (String name : row.keySet())
					if (name == null || !table.getColumns().contains(name))
						throw new IllegalArgumentException("Unknown native input column: " + name);
				return column -> {
					if (!row.containsKey(column.getName()))
						throw new IOException("Explicit native value required: " + column.getName());
					return row.get(column.getName());
				};
			}
		}, directory, serverCharset);
	}

	@FunctionalInterface
	private interface Values {
		Object get(Column column) throws IOException;
	}

	private static Plan prepareRows(Table table, Iterable<Values> inputRows, Path directory, Charset serverCharset)
			throws IOException {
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
			String targetCharset = col.getCharacterSet();
			if (targetCharset != null) {
				if (!Set.of(DataType.CHAR, DataType.VARCHAR).contains(col.getDataType())
						|| col.getDataTypeName() != null && col.getDataTypeName().matches("M(?:VAR)?CHAR")
						|| !Set.of("EBCDIK", "UTF16").contains(targetCharset)
						|| !"MASTER".equals(col.getSpecifics().getOrDefault("hirdb.CHARSET_SCHEMA", "MASTER")))
					throw new UnsupportedOperationException(
							"Native DAT character sets require CHAR/VARCHAR and MASTER.EBCDIK or MASTER.UTF16");
				if ("UTF16".equals(targetCharset) && !serverCharset.equals(StandardCharsets.UTF_8))
					throw new IllegalArgumentException(
							"Native UTF16 columns require an actual UTF-8 server/input environment");
				if ("EBCDIK".equals(targetCharset) && !Set
						.of(Charset.forName("Shift_JIS"), Charset.forName("windows-31j")).contains(serverCharset))
					throw new IllegalArgumentException(
							"Native EBCDIK columns require an actual SJIS server/input environment");
			}
			if (!Set.of(DataType.INT, DataType.SMALLINT, DataType.DECIMAL, DataType.NUMERIC, DataType.CHAR,
					DataType.VARCHAR, DataType.NCHAR, DataType.NVARCHAR, DataType.REAL, DataType.DOUBLE, DataType.FLOAT,
					DataType.DATE, DataType.TIME, DataType.TIMESTAMP, DataType.BINARY, DataType.VARBINARY,
					DataType.INTERVAL_YEAR_TO_DAY, DataType.INTERVAL_HOUR_TO_SECOND, DataType.BLOB, DataType.SQLXML)
					.contains(col.getDataType()) || col.getSpecifics().containsKey("hirdb.UDT_NAME")
					|| col.getSpecifics().containsKey("hirdb.SYSTEM_GENERATED"))
				throw new UnsupportedOperationException("Native DAT column is not supported: " + col.getName());
			if (col.getArrayDimension() != 0 && (col.getArrayDimension() != 1 || col.getArrayDimensionLowerBound() != 1
					|| col.getArrayDimensionUpperBound() < 2 || col.getArrayDimensionUpperBound() > 30000
					|| Set.of(DataType.BLOB, DataType.SQLXML, DataType.BINARY, DataType.VARBINARY)
							.contains(col.getDataType())))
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
			if (index.getIndexType() != null && index.getIndexType() != IndexType.BTree
					&& index.getIndexType() != IndexType.Xml
					&& !(index.getIndexType() == IndexType.Other
							&& "MASTER".equals(index.getSpecifics().get("hirdb.INDEX_TYPE_OWNER"))
							&& "IXXML".equals(index.getSpecifics().get("hirdb.INDEX_TYPE_NAME"))))
				throw new UnsupportedOperationException("Native DAT loading supports B-tree and IXXML indexes only");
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
		boolean hasXml = table.getColumns().stream().anyMatch(c -> c.getDataType() == DataType.SQLXML);
		boolean hasArray = table.getColumns().stream().anyMatch(c -> c.getArrayDimension() > 0);
		try (var out = Files.newOutputStream(input, StandardOpenOption.CREATE_NEW)) {
			for (var row : inputRows) {
				var line = new ByteArrayOutputStream();
				int ordinal = 0;
				for (var col : table.getColumns()) {
					if (ordinal++ > 0)
						line.write(',');
					Object value = row.get(col);
					if ((col.getDataType() == DataType.SQLXML || col.getDataType() == DataType.BLOB) && value != null) {
						Path file = directory.resolve((col.getDataType() == DataType.SQLXML ? "xml-" : "lob-") + rows
								+ "-" + col.getOrdinal() + (col.getDataType() == DataType.SQLXML ? ".xml" : ".bin"));
						artifacts.put(file, HiRDBNativeLobWriter.write(value, col.getDataType(), col.getLength(), file,
								serverCharset));
						line.write(encode("\"" + file + "\"", serverCharset));
					} else if (value != null
							&& (col.getDataType() == DataType.BINARY || col.getDataType() == DataType.VARBINARY)) {
						if (!(value instanceof byte[] bytes) || col.getLength() == null
								|| bytes.length > col.getLength() || bytes.length > 1_000_000 || bytes.length == 0)
							throw new IOException(
									"Native BINARY requires nonempty byte[] within declared length; empty DAT binary maps to NULL");
						line.write('"');
						for (byte item : bytes) {
							line.write(item);
							if (item == '"')
								line.write(item);
						}
						line.write('"');
					} else
						line.write(encode(col.getArrayDimension() > 0 ? array(value, col, serverCharset)
								: value(value, col, serverCharset), serverCharset));
					if (line.size() > 1_000_000)
						throw new IOException("Native DAT record exceeds 1000000 bytes");
				}
				line.write('\n');
				if (line.size() > 1_000_000)
					throw new IOException("Native DAT record exceeds 1000000 bytes");
				maximum = Math.max(maximum, line.size());
				line.writeTo(out);
				rows++;
			}
		}
		var control = directory.resolve("load.ctl");
		String text = "source \"" + sourcePath + "\" error=\"" + directory.resolve("error.log") + "\" maxreclen="
				+ Math.max(32, (maximum + 1023) / 1024) + "\n" + "extdat\n" + (hasArray ? "array elmtype=vv\n" : "")
				+ (hasBlob ? "lobdata\nlobmid localhost:\"" + directory.resolve("lob.mid") + "\"\n" : "")
				+ "option null_string=null dataerr=rollback lengover=err" + (hasXml ? " whitespace=preserve" : "")
				+ "\n";
		Files.write(control, encode(text, serverCharset), StandardOpenOption.CREATE_NEW);
		artifacts.put(input, digest(input));
		artifacts.put(control, digest(control));
		return new Plan(table.getSchemaName() + "." + table.getName(), input, control, rows, artifacts, hasBlob,
				hasXml);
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
		var result = new StringBuilder(Integer.toString(size));
		long bytes = result.length();
		Iterator<?> elements = value instanceof Collection<?> collection ? collection.iterator()
				: new Iterator<Object>() {
					int position;

					public boolean hasNext() {
						return position < size;
					}

					public Object next() {
						return java.lang.reflect.Array.get(value, position++);
					}
				};
		while (elements.hasNext()) {
			String item = element(elements.next(), scalar, charset);
			bytes += 1 + encode(item, charset).length;
			if (bytes > 1_000_000)
				throw new IOException("Native DAT array exceeds maximum record length");
			result.append(',').append(item);
		}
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
			if (Set.of(DataType.CHAR, DataType.VARCHAR, DataType.NCHAR, DataType.NVARCHAR)
					.contains(col.getDataType())) {
				String text = Converters.getDefault().convertObject(value, String.class);
				if (text == null || text.isEmpty() || text.equals("*")
						|| text.chars().anyMatch(c -> c == 0 || c == '\r' || c == '\n'))
					throw new IOException(
							"Native DAT cannot preserve empty, null-marker or multiline text in this mode: "
									+ col.getName());
				if (col.getLength() == null
						|| (col.getDataType() == DataType.NCHAR || col.getDataType() == DataType.NVARCHAR
								? text.codePointCount(0, text.length())
								: encode(text, "UTF16".equals(col.getCharacterSet()) ? StandardCharsets.UTF_16BE
										: charset).length) > col.getLength())
					throw new IOException("Native character byte length exceeded: " + col.getName());
				return "\"" + text.replace("\"", "\"\"") + "\"";
			}
			if (col.getDataType() == DataType.DATE) {
				java.time.LocalDate date = value instanceof java.time.LocalDate d ? d
						: value instanceof java.sql.Date d ? d.toLocalDate()
								: value instanceof String text ? java.time.LocalDate.parse(text)
										: Converters.getDefault().convertObject(value, java.sql.Date.class)
												.toLocalDate();
				if (date.getYear() < 1 || date.getYear() > 9999)
					throw new IOException("Native DATE year must be 1..9999");
				return "\"" + date + "\"";
			}
			if (col.getDataType() == DataType.TIME) {
				java.time.LocalTime time = value instanceof java.time.LocalTime t ? t
						: value instanceof java.sql.Time t ? t.toLocalTime()
								: value instanceof String text ? java.time.LocalTime.parse(text)
										: Converters.getDefault().convertObject(value, java.sql.Time.class)
												.toLocalTime();
				if (time.getNano() != 0)
					throw new IOException("Native TIME cannot preserve fractional seconds");
				return "\"" + time.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)) + "\"";
			}
			if (col.getDataType() == DataType.TIMESTAMP) {
				java.time.LocalDateTime time = value instanceof java.time.LocalDateTime t ? t
						: value instanceof java.sql.Timestamp t ? t.toLocalDateTime()
								: value instanceof String text ? java.time.LocalDateTime.parse(text.replace(' ', 'T'))
										: Converters.getDefault().convertObject(value, java.sql.Timestamp.class)
												.toLocalDateTime();
				int precision = col.getLength() == null ? 0 : col.getLength().intValue();
				if (!Set.of(0, 2, 4, 6).contains(precision) || time.getYear() < 1 || time.getYear() > 9999)
					throw new IOException("Native TIMESTAMP requires year 1..9999 and precision 0,2,4,6");
				int unit = (int) Math.pow(10, 9 - precision);
				if (time.getNano() % unit != 0)
					throw new IOException("Native TIMESTAMP fractional precision would be lost");
				String text = time
						.format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT));
				if (precision > 0)
					text += "." + String.format(Locale.ROOT, "%09d", time.getNano()).substring(0, precision);
				return "\"" + text + "\"";
			}
			if (Set.of(DataType.REAL, DataType.DOUBLE, DataType.FLOAT).contains(col.getDataType())) {
				if (col.getDataType() == DataType.REAL) {
					float number = Converters.getDefault().convertObject(value, Float.class);
					rejectUnderflow(value, number);
					if (!Float.isFinite(number) || number != 0 && Math.abs(number) < Float.MIN_NORMAL)
						throw new IOException("Native SMALLFLT requires finite normal values or zero");
					// pdload compares the decimal against SMALLFLT's maximum before
					// rounding. Float.toString(MAX_VALUE) is slightly above that
					// limit; widening preserves the exact float at parse time.
					return Double.toString((double) number);
				}
				double number = Converters.getDefault().convertObject(value, Double.class);
				rejectUnderflow(value, number);
				if (!Double.isFinite(number) || number != 0 && Math.abs(number) < Double.MIN_NORMAL)
					throw new IOException("Native FLOAT requires finite normal values or zero");
				return Double.toString(number);
			}
			if (col.getDataType() == DataType.INTERVAL_YEAR_TO_DAY
					|| col.getDataType() == DataType.INTERVAL_HOUR_TO_SECOND)
				return new HiRDBIntervalJdbcTypeHandler(col.getDataType()).literal(value);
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
		} catch (RuntimeException ex) {
			throw new IOException("Invalid native value for " + col.getName(), ex);
		}
	}

	private static void rejectUnderflow(Object value, double converted) throws IOException {
		if (converted == 0) {
			BigDecimal original = Converters.getDefault().convertObject(value, BigDecimal.class);
			if (original != null && original.signum() != 0)
				throw new IOException("Native floating input underflows to zero");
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
		private final boolean hasBlob, hasXml;

		private Plan(String table, Path input, Path control, long rows, Map<Path, byte[]> artifacts, boolean hasBlob,
				boolean hasXml) {
			this.table = table;
			this.input = input;
			this.control = control;
			this.rows = rows;
			this.artifacts = Map.copyOf(artifacts);
			this.hasBlob = hasBlob;
			this.hasXml = hasXml;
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
			if (hasXml)
				result.addAll(List.of("-K", "f", "-G", "xml"));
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
