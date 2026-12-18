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

/**
 * Coordinated HASH append plan; rebalancing is an explicit subsequent native
 * operation.
 * 
 * @param sql               ordered ADD RDAREA statements
 * @param addedRdAreas      new table RD areas in statement order
 * @param requiresRebalance whether HASHA..HASHF requires subsequent pdrbal
 */
public record HiRDBHashPartitionChangePlan(List<String> sql, List<String> addedRdAreas, boolean requiresRebalance) {
	/** Copies the immutable operation lists. */
	public HiRDBHashPartitionChangePlan {
		sql = List.copyOf(sql);
		addedRdAreas = List.copyOf(addedRdAreas);
	}
}
