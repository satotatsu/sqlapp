/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.command.generator.config;

import java.util.AbstractMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * A map for expression evaluation that reads through to a row map without
 * copying it. Values written by an expression (variable assignments) and
 * removals stay in this map, so the row map is never changed, as with a copy.
 */
final class ExpressionContextMap extends AbstractMap<Object, Object> {

	private final Map<?, ?> base;
	private final Map<Object, Object> local = new HashMap<>(4);
	private final Set<Object> removed = new HashSet<>(2);

	/**
	 * @param base     row values, which take precedence over defaults
	 * @param defaults values used when the row has no such key
	 */
	ExpressionContextMap(Map<?, ?> base, Map<?, ?> defaults) {
		this.base = base;
		if (defaults != null) {
			defaults.forEach((k, v) -> {
				if (!base.containsKey(k)) {
					local.put(k, v);
				}
			});
		}
	}

	@Override
	public Object get(Object key) {
		if (local.containsKey(key)) {
			return local.get(key);
		}
		if (removed.contains(key)) {
			return null;
		}
		return base.get(key);
	}

	@Override
	public boolean containsKey(Object key) {
		return local.containsKey(key) || (!removed.contains(key) && base.containsKey(key));
	}

	@Override
	public Object put(Object key, Object value) {
		final Object previous = get(key);
		removed.remove(key);
		local.put(key, value);
		return previous;
	}

	@Override
	public Object remove(Object key) {
		final Object previous = get(key);
		local.remove(key);
		if (base.containsKey(key)) {
			removed.add(key);
		}
		return previous;
	}

	@Override
	public Set<Entry<Object, Object>> entrySet() {
		// Rarely used by expressions; build a snapshot only when iterated.
		final Map<Object, Object> merged = new LinkedHashMap<>();
		base.forEach((k, v) -> {
			if (!removed.contains(k)) {
				merged.put(k, v);
			}
		});
		merged.putAll(local);
		return merged.entrySet();
	}
}
