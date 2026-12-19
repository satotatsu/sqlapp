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
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.sql.*;
import com.sqlapp.data.db.datatype.DataType;

/** Bounded-memory sidecar writer; consumes and closes each supplied stream. */
final class HiRDBNativeLobWriter {
	private HiRDBNativeLobWriter() {
	}
	static byte[] write(Object value, DataType type, Long length, Path file, Charset charset) throws IOException {
		MessageDigest digest;
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
		long maximum = type == DataType.BLOB ? length : Integer.MAX_VALUE;
		try (var out = new BoundedOutput(
				new DigestOutputStream(Files.newOutputStream(file, StandardOpenOption.CREATE_NEW), digest), maximum)) {
			if (type == DataType.SQLXML
					&& (value instanceof Reader || value instanceof String || value instanceof Clob)) {
				Reader source;
				try {
					source = value instanceof Reader r
							? r
							: value instanceof Clob c ? c.getCharacterStream() : new StringReader((String) value);
				} catch (SQLException e) {
					throw new IOException("Cannot open XML character stream", e);
				}
				try (var reader = new PushbackReader(source, 1);
						var writer = new OutputStreamWriter(out,
								charset.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
										.onUnmappableCharacter(CodingErrorAction.REPORT))) {
					StringBuilder prefix = new StringBuilder();
					int first = reader.read();
					if (first == 0xfeff)
						first = reader.read();
					if (first < 0)
						throw new IOException("Empty native XML is not NULL");
					prefix.append((char) first);
					for (int n = 1; n < 5; n++) {
						int c = reader.read();
						if (c < 0)
							break;
						prefix.append((char) c);
					}
					if (prefix.toString().equals("<?xml")) {
						while (!prefix.toString().endsWith("?>")) {
							if (prefix.length() >= 4096)
								throw new IOException("Native XML declaration exceeds 4096 characters");
							int c = reader.read();
							if (c < 0)
								throw new IOException("Incomplete XML declaration");
							prefix.append((char) c);
						}
					}
					writer.write(HiRDBXmlJdbcTypeHandler.withEncoding(prefix.toString(), charset));
					char[] buffer = new char[8192];
					int count;
					while ((count = reader.read(buffer)) != -1)
						writer.write(buffer, 0, count);
				}
			} else {
				InputStream source;
				try {
					source = value instanceof InputStream in
							? in
							: value instanceof Path p
									? Files.newInputStream(p)
									: value instanceof Blob b
											? b.getBinaryStream()
											: value instanceof byte[] bytes ? new ByteArrayInputStream(bytes) : null;
				} catch (SQLException e) {
					throw new IOException("Cannot open BLOB stream", e);
				}
				if (source == null)
					throw new IOException(
							"Native BLOB/XML requires bytes, Path or a stream; XML also accepts String/Reader/Clob");
				try (source) {
					byte[] buffer = new byte[8192];
					int count;
					while ((count = source.read(buffer)) != -1)
						out.write(buffer, 0, count);
				}
				if (type == DataType.SQLXML && out.count == 0)
					throw new IOException("Empty native XML is not NULL");
			}
		}
		return digest.digest();
	}
	private static final class BoundedOutput extends FilterOutputStream {
		private final long maximum;
		long count;
		BoundedOutput(OutputStream out, long maximum) {
			super(out);
			this.maximum = maximum;
		}
		private void add(int size) throws IOException {
			if (size > maximum - count)
				throw new IOException("Native LOB input exceeds declared/native byte limit: " + maximum);
			count += size;
		}
		@Override
		public void write(int b) throws IOException {
			add(1);
			out.write(b);
		}
		@Override
		public void write(byte[] b, int offset, int size) throws IOException {
			add(size);
			out.write(b, offset, size);
		}
	}
}
