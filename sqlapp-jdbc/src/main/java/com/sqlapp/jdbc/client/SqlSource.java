/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.jdbc.client;

import java.util.Objects;

/**
 * Inline SQL text or a named SQL resource.
 *
 * @param resourcePath null for inline text
 * @param text         inline SQL text, null for a resource
 */
record SqlSource(String resourcePath, String text) {

	static SqlSource text(final String text) {
		Objects.requireNonNull(text, "sql");
		if (text.isBlank()) {
			throw new IllegalArgumentException("sql must not be blank");
		}
		return new SqlSource(null, text);
	}

	static SqlSource resource(final String path) {
		Objects.requireNonNull(path, "resourcePath");
		if (path.isBlank()) {
			throw new IllegalArgumentException("resourcePath must not be blank");
		}
		return new SqlSource(path, null);
	}

	boolean isResource() {
		return resourcePath != null;
	}

	String identity() {
		return isResource() ? "resource:" + resourcePath : "text";
	}
}
