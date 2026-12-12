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
package com.sqlapp.data.db.dialect.hirdb.metadata;

import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.sql.SQLException;
import com.sqlapp.data.db.dialect.hirdb.HiRDB;

final class HiRDBSourceSupport {
	private HiRDBSourceSupport() {
	}

	static String decode(HiRDB dialect, byte[] bytes, int size, String identity) throws SQLException {
		if (bytes == null || bytes.length == 0)
			throw new SQLException("HiRDB complete source is unavailable for " + identity
					+ "; external/system routine reconstruction is not implemented");
		if (size > 0 && size != bytes.length)
			throw new SQLException("HiRDB source size mismatch: " + identity);
		var charset = dialect.getMetadataCharset();
		if (charset == null)
			throw new SQLException(
					"Set " + HiRDB.METADATA_CHARSET_OPTION + " for binary definition source: " + identity);
		try {
			String text = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
			if (text.isBlank() || text.indexOf('\0') >= 0)
				throw new SQLException("Invalid HiRDB definition text: " + identity);
			return text;
		} catch (java.nio.charset.CharacterCodingException ex) {
			throw new SQLException("Cannot decode HiRDB source: " + identity, ex);
		}
	}

	static void requireCreate(String text, String kind, String identity) throws SQLException {
		if (!text.matches("(?is)\\s*CREATE\\s+(?:PUBLIC\\s+)?" + kind + "\\b.*"))
			throw new SQLException("HiRDB source is not complete CREATE " + kind + ": " + identity);
	}
}
