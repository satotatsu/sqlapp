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

import java.util.*;

/** Resolves nested LOB paths from a batched type graph. */
final class HiRDBLobPaths {
	record Attribute(String name, String dataType, List<String> type) {
	}

	final Map<List<String>, List<Attribute>> attributes = new HashMap<>();
	final Map<List<String>, List<String>> parents = new HashMap<>();
	final Map<List<String>, Integer> counts = new HashMap<>();
	final Set<List<String>> largeBinary = new HashSet<>();
	private final Map<List<String>, List<String>> cache = new HashMap<>();

	List<String> paths(List<String> type) {
		return paths(type, new HashSet<>());
	}

	private List<String> paths(List<String> type, Set<List<String>> active) {
		if (cache.containsKey(type))
			return cache.get(type);
		if (!active.add(type))
			throw new IllegalStateException("Cyclic HiRDB type graph: " + type);
		var declared = attributes.get(type);
		if (declared == null || !counts.containsKey(type) || declared.size() != counts.get(type)
				|| largeBinary.contains(type))
			throw new IllegalStateException("Missing HiRDB type graph: " + type);
		List<String> result = new ArrayList<>();
		if (parents.containsKey(type))
			result.addAll(paths(parents.get(type), active));
		for (var a : declared) {
			if ("BLOB".equals(a.dataType()))
				result.add(a.name());
			else if (a.type() != null)
				for (String path : paths(a.type(), active))
					result.add(a.name() + ".." + path);
		}
		active.remove(type);
		cache.put(type, List.copyOf(result));
		return result;
	}
}
