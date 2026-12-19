/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-oracle.
 *
 * sqlapp-core-oracle is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-oracle is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-oracle.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.postgres.sql;

import com.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import com.sqlapp.data.db.sql.AbstractSequenceNextValuesGenerateSeriesFactory;
import com.sqlapp.data.schemas.Sequence;

public class PostgresSequenceNextValuesFactory
		extends AbstractSequenceNextValuesGenerateSeriesFactory<PostgresSqlBuilder> {

	@Override
	protected void addNextValueFor(final Sequence obj, final PostgresSqlBuilder builder) {
		// The literal holds SQL identifiers: quote them so that their case is kept.
		final String name = createSqlBuilder().name(obj, getOptions().isDecorateSchemaName()).toString().trim();
		builder.nextval().brackets(() -> builder.space().sqlChar(name));
	}
}
