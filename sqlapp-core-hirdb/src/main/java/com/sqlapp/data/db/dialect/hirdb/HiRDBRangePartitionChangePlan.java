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

import java.util.List;
import java.util.Map;

/**
 * Explicit destructive RANGE maintenance plan. Execution requires Advanced High
 * Availability and an external unload/reload procedure; ordinary ALTER never
 * executes this plan automatically.
 *
 * @param sql                         native CHANGE RDAREA statement
 * @param purgedRdAreas               areas whose table rows are deleted by this
 *                                    statement
 * @param purgedDependentRdAreas      old index/key/LOB areas, keyed by native
 *                                    clause identity
 * @param destinationDependentRdAreas replacement dependent areas
 * @param destinationRdAreas          areas receiving the replacement partition
 *                                    layout
 */
public record HiRDBRangePartitionChangePlan(String sql, List<String> purgedRdAreas, List<String> destinationRdAreas,
		Map<String, List<String>> purgedDependentRdAreas, Map<String, List<String>> destinationDependentRdAreas) {
	/** Creates an immutable plan. */
	public HiRDBRangePartitionChangePlan {
		java.util.Objects.requireNonNull(sql);
		purgedRdAreas = List.copyOf(purgedRdAreas);
		destinationRdAreas = List.copyOf(destinationRdAreas);
		purgedDependentRdAreas = immutable(purgedDependentRdAreas);
		destinationDependentRdAreas = immutable(destinationDependentRdAreas);
	}

	private static Map<String, List<String>> immutable(Map<String, List<String>> value) {
		var result = new java.util.LinkedHashMap<String, List<String>>();
		value.forEach((k, v) -> result.put(k, List.copyOf(v)));
		return java.util.Collections.unmodifiableMap(result);
	}

	/**
	 * Describes the native data deletion requirement.
	 *
	 * @return true: rows in the affected areas require external unload/reload
	 */
	public boolean requiresDataReload() {
		return true;
	}

	/**
	 * Describes the required native product option.
	 *
	 * @return true: the native operation requires Advanced High Availability
	 */
	public boolean requiresAdvancedHighAvailability() {
		return true;
	}
}
