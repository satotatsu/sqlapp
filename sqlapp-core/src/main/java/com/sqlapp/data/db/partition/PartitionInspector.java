package com.sqlapp.data.db.partition;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;

import com.sqlapp.data.schemas.Table;

/**
 * Reads what partition maintenance needs from a database. Each dialect that
 * supports partition maintenance returns an implementation from
 * {@link com.sqlapp.data.db.dialect.Dialect#createPartitionInspector()}.
 */
public interface PartitionInspector {

	/**
	 * Checks dialect-specific preconditions on {@code parent} before planning (for
	 * example, SQL Server {@code RANGE LEFT} or a shared partition function). Any
	 * error stops the table as {@code UNSUPPORTED}.
	 *
	 * @param parent partitioned table
	 * @param tables tables read from the database
	 * @return issues found, empty when the table can be maintained
	 */
	default List<PartitionPlanIssue> validateTable(Table parent, Collection<Table> tables) {
		return List.of();
	}

	/**
	 * Checks dialect-specific preconditions for expiry on {@code parent} (for
	 * example, SQL Server non-aligned indexes preventing {@code SWITCH PARTITION}).
	 * Any error stops expiry only; creation still runs.
	 *
	 * @param parent partitioned table
	 * @param tables tables read from the database
	 * @return issues found, empty when expiry can run
	 */
	default List<PartitionPlanIssue> validateExpiry(Table parent, Collection<Table> tables) {
		return List.of();
	}

	/**
	 * @param parent partitioned table
	 * @param tables tables read from the database. A dialect that keeps partitions
	 *               inside {@code parent} may not use them.
	 * @return the partitions of {@code parent}
	 */
	List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables);

	/**
	 * Observes the facts a plan depends on. The default reads the product name and
	 * version and leaves the identifier limit unknown.
	 *
	 * @param connection connection
	 * @return the environment
	 * @throws SQLException when the database cannot be read
	 */
	default PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(), null);
	}
}
