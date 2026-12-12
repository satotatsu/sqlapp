/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-h2.
 *
 * sqlapp-core-h2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-h2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-h2.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

module com.sqlapp.core.h2mod {
	requires java.xml;
	requires java.sql;
	requires com.sqlapp.core;

	exports com.sqlapp.data.db.dialect.h2;
	exports com.sqlapp.data.db.dialect.h2.bulk;
	exports com.sqlapp.data.db.dialect.h2.model;
	exports com.sqlapp.data.db.dialect.h2.metadata;
	exports com.sqlapp.data.db.dialect.h2.resolver;
	exports com.sqlapp.data.db.dialect.h2.sql to com.sqlapp.core;
	provides com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider with
		com.sqlapp.data.db.dialect.h2.model.H2MigrationModelExecutorProvider;
	provides com.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider with
		com.sqlapp.data.db.dialect.h2.bulk.H2GeneratedKeyCounterProvider;
	provides com.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider with
		com.sqlapp.data.db.dialect.h2.bulk.H2SetBasedMigrationSnapshotProvider;
}
