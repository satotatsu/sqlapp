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
	 * @param parent partitioned table
	 * @param tables tables read from the database. A dialect that keeps
	 *               partitions inside {@code parent} may not use them.
	 * @return the partitions of {@code parent}
	 */
	List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables);

	/**
	 * Observes the facts a plan depends on. The default reads the product name
	 * and version and leaves the identifier limit unknown.
	 *
	 * @param connection connection
	 * @return the environment
	 * @throws SQLException when the database cannot be read
	 */
	default PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(),
				null);
	}
}
