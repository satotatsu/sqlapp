/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

module com.sqlapp.core.postgres {
	requires java.xml;
	requires java.sql;
	requires com.sqlapp.core;
	exports com.sqlapp.data.db.dialect.postgres.model;
	provides com.sqlapp.jdbc.bulk.MigrationModelExecutorProvider with
		com.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutorProvider;
	exports com.sqlapp.data.db.dialect.postgres;
	exports com.sqlapp.data.db.dialect.postgres.metadata;
	exports com.sqlapp.data.db.dialect.postgres.resolver;
	provides com.sqlapp.jdbc.bulk.BulkInsertProvider with
			com.sqlapp.data.db.dialect.postgres.bulk.PostgresBulkInsertProvider;
	provides com.sqlapp.jdbc.bulk.BulkUpsertProvider with
		com.sqlapp.data.db.dialect.postgres.bulk.PostgresBulkUpsertProvider;
	provides com.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider with
		com.sqlapp.data.db.dialect.postgres.bulk.PostgresGeneratedKeyCounterProvider;
	provides com.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider with
		com.sqlapp.data.db.dialect.postgres.bulk.PostgresSetBasedMigrationSnapshotProvider;
}
