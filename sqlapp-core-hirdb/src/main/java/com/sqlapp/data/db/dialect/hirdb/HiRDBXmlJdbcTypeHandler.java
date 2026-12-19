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

import java.sql.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.regex.*;
import com.sqlapp.data.db.datatype.JdbcTypeHandler;
import com.sqlapp.data.schemas.Column;

/** Bounded VARCHAR or BINARY transport through native XMLPARSE/XMLSERIALIZE. */
public final class HiRDBXmlJdbcTypeHandler implements JdbcTypeHandler {
	private final String charsetName;
	private final int limit;
	private static final Pattern DECL = Pattern.compile("^<\\?xml\\s+[^?]*\\?>");
	private static final Pattern ENCODING = Pattern.compile("encoding\\s*=\\s*(['\"])([^'\"]+)\\1");

	/**
	 * Creates bounded XML text transport.
	 *
	 * @param charsetName actual server XML charset; null only permits VARCHAR reads
	 * @param limit       transport byte limit, at most 5,000,000
	 */
	public HiRDBXmlJdbcTypeHandler(String charsetName, int limit) {
		if (limit < 1 || limit > 5_000_000)
			throw new IllegalArgumentException("HiRDB XML JDBC limit must be 1..5000000 bytes");
		this.charsetName = charsetName;
		this.limit = limit;
	}

	@Override
	public String readExpression(String column, Column model) {
		if (binary())
			charset();
		return "XMLSERIALIZE(" + column + " AS " + (binary() ? "BINARY(" : "VARCHAR(") + limit
				+ ") INCLUDING XMLDECLARATION)";
	}

	@Override
	public String writeExpression(String expression, Column model) {
		charset();
		if (binary())
			return "XMLPARSE(DOCUMENT " + expression + " AS BINARY(" + limit + ") PRESERVE WHITESPACE)";
		return "XMLPARSE(DOCUMENT CAST(" + expression + " AS VARCHAR(" + limit + ")) PRESERVE WHITESPACE)";
	}

	@Override
	public Object getObject(ResultSet rs, int index) throws SQLException {
		return binary() ? readBinary(rs.getBinaryStream(index)) : rs.getString(index);
	}

	@Override
	public Object getObject(ResultSet rs, String name) throws SQLException {
		return binary() ? readBinary(rs.getBinaryStream(name)) : rs.getString(name);
	}

	private boolean binary() {
		return limit > 32000;
	}

	private String readBinary(java.io.InputStream input) throws SQLException {
		if (input == null)
			return null;
		try (input) {
			byte[] bytes = input.readNBytes(limit + 1);
			if (bytes.length > limit)
				throw new SQLException("HiRDB XML exceeds configured JDBC byte limit: " + limit);
			return charset().newDecoder().onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
		} catch (java.io.IOException ex) {
			throw new SQLException("Cannot read HiRDB XML in the configured server charset", ex);
		}
	}

	static String withEncoding(String text, Charset charset) {
		if (text.startsWith("\uFEFF"))
			text = text.substring(1);
		var match = DECL.matcher(text);
		if (match.find()) {
			String declaration = match.group();
			var encoding = ENCODING.matcher(declaration);
			declaration = encoding.find() ? encoding.replaceFirst("encoding=\"" + charset.name() + "\"")
					: declaration.substring(0, declaration.length() - 2) + " encoding=\"" + charset.name() + "\"?>";
			text = declaration + text.substring(match.end());
		} else
			text = "<?xml version=\"1.0\" encoding=\"" + charset.name() + "\"?>" + text;
		return text;
	}

	@Override
	public void setObject(PreparedStatement s, int index, Object value) throws SQLException {
		Charset charset = charset();
		if (value == null) {
			s.setNull(index, binary() ? Types.VARBINARY : Types.VARCHAR);
			return;
		}
		if (!(value instanceof String text))
			throw new SQLException("HiRDB XML transport requires Java XML text");
		text = withEncoding(text, charset);
		try {
			ByteBuffer bytes = charset.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text));
			if (bytes.remaining() > limit)
				throw new SQLException("HiRDB XML exceeds configured JDBC byte limit: " + limit);
			if (binary()) {
				byte[] encoded = new byte[bytes.remaining()];
				bytes.get(encoded);
				s.setBytes(index, encoded);
				return;
			}
		} catch (CharacterCodingException ex) {
			throw new SQLException("XML cannot be encoded in the configured HiRDB charset", ex);
		}
		s.setString(index, text);
	}

	private Charset charset() {
		if (charsetName == null)
			throw new IllegalStateException(
					"Set hirdb.xmlJdbcCharset to the actual server charset before XML JDBC writes");
		return Charset.forName(charsetName);
	}
}
