package com.sqlapp.data.db.partition;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import com.sqlapp.data.schemas.Catalog;

/**
 * Reads the tables the policies need, with their partitions, through a
 * connection. It is called again after the run lock is taken, in the
 * transaction of the apply.
 */
@FunctionalInterface
public interface PartitionCatalogLoader {

	Catalog load(Connection connection, List<PartitionPolicy> policies) throws SQLException;
}
