package com.sqlapp.data.db.partition;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.sqlapp.data.schemas.Table;

/**
 * Reads the default partition of a partitioned table for the move of rows into
 * new partitions. See {@code docs/development/partition-default-rows.md}.
 */
public final class DefaultPartitionRows {

	private DefaultPartitionRows() {
	}

	/**
	 * What decides whether rows can be moved out of a default partition.
	 *
	 * @param id                     identifier of the default partition
	 *                               (PostgreSQL OID)
	 * @param ordinary               {@code true} for an ordinary table, not a
	 *                               foreign or partitioned table
	 * @param referencingForeignKeys foreign keys that reference the partitioned
	 *                               table or the default partition, as
	 *                               {@code table.constraint}
	 * @param triggers               user row triggers of the partitioned table or
	 *                               the default partition, as
	 *                               {@code table.trigger}
	 * @param rules                  rules of the partitioned table or the default
	 *                               partition, as {@code table.rule}
	 * @param publications           publications that publish the partitioned
	 *                               table or the default partition
	 * @param columns                columns of the partitioned table to move, in
	 *                               order, without generated columns
	 * @param noReplicaIdentity      {@code true} when a publication publishes
	 *                               deletes of the default partition and it has no
	 *                               replica identity, so the database rejects the
	 *                               delete of the move
	 */
	public record Facts(long id, boolean ordinary, List<String> referencingForeignKeys, List<String> triggers,
			List<String> rules, List<String> publications, List<String> columns, boolean noReplicaIdentity) {

		public Facts {
			referencingForeignKeys = referencingForeignKeys == null ? List.of() : List.copyOf(referencingForeignKeys);
			triggers = triggers == null ? List.of() : List.copyOf(triggers);
			rules = rules == null ? List.of() : List.copyOf(rules);
			publications = publications == null ? List.of() : List.copyOf(publications);
			columns = columns == null ? List.of() : List.copyOf(columns);
		}

		/**
		 * @return why rows cannot be moved, empty when they can
		 */
		public List<String> problems() {
			List<String> problems = new ArrayList<>();
			if (!ordinary) {
				problems.add("The default partition is not an ordinary table");
			}
			if (!referencingForeignKeys.isEmpty()) {
				problems.add("Foreign keys reference the table or the default partition, so deleting rows from the "
						+ "default partition would fire their actions: " + referencingForeignKeys);
			}
			if (!triggers.isEmpty()) {
				problems.add("The table or the default partition has row triggers, which the move would not keep "
						+ "consistent: " + triggers);
			}
			if (!rules.isEmpty()) {
				problems.add("The table or the default partition has rules: " + rules);
			}
			if (noReplicaIdentity) {
				problems.add("A publication publishes deletes of the default partition, which has no replica identity, "
						+ "so the database rejects the delete of the move");
			}
			if (columns.isEmpty()) {
				problems.add("The columns of the table cannot be read");
			}
			return problems;
		}
	}

	/**
	 * Reads a default partition. Each method reads in one query.
	 */
	public interface Reader {

		/**
		 * @param parent           partitioned table
		 * @param defaultPartition its default partition
		 * @return what decides whether rows can be moved
		 */
		Facts facts(Table parent, ExistingPartition defaultPartition);

		/**
		 * Counts the rows of each range in the default partition, at most
		 * {@code limit} for each.
		 *
		 * @param parent           partitioned table
		 * @param defaultPartition its default partition
		 * @param key              resolved partition key
		 * @param bounds           RANGE bounds, with typed values
		 * @param limit            most rows counted for one range, 1 or more
		 * @return the count of each bound, in order
		 */
		List<Long> count(Table parent, ExistingPartition defaultPartition, PartitionKey key,
				List<PartitionBound> bounds, long limit);
	}

	/** A read of the default partition failed. Its cause is the {@link SQLException}. */
	public static final class ReadException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		ReadException(String message, SQLException cause) {
			super(message + ": " + cause.getMessage(), cause);
		}
	}

	/**
	 * @param connection connection, used as it is
	 * @param support    database operations of the dialect
	 * @param ddlFactory SQL factory of the dialect
	 * @return a reader on the connection, or {@code null} when the dialect cannot
	 *         move rows out of a default partition
	 */
	public static Reader reader(Connection connection, PartitionApplySupport support, PartitionDdlFactory ddlFactory) {
		Objects.requireNonNull(connection, "connection");
		if (support == null || ddlFactory == null
				|| !ddlFactory.supportedOperations().contains(PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS)) {
			return null;
		}
		return new Reader() {
			@Override
			public Facts facts(Table parent, ExistingPartition defaultPartition) {
				try {
					return support.readDefaultPartition(connection, parent.getSchemaName(), parent.getName(),
							defaultPartition.schemaName(), defaultPartition.name());
				} catch (SQLException e) {
					throw new ReadException("The default partition " + defaultPartition.name() + " cannot be read", e);
				}
			}

			@Override
			public List<Long> count(Table parent, ExistingPartition defaultPartition, PartitionKey key,
					List<PartitionBound> bounds, long limit) {
				if (bounds.isEmpty()) {
					return List.of();
				}
				boolean singleUnbounded = ddlFactory.upperBoundsOnly() && !ddlFactory.countsSplitRowsByBound();
				String sql;
				if (singleUnbounded) {
					// a split of the partition up to MAXVALUE copies all of its rows
					sql = ddlFactory.countUnboundedRows(parent, defaultPartition.name(), limit);
				} else {
					Table table = ddlFactory.upperBoundsOnly() ? parent
							: new Table(defaultPartition.name()).setSchemaName(defaultPartition.schemaName());
					sql = ddlFactory.countRows(table, key, bounds, limit);
				}
				try (Statement statement = connection.createStatement(); ResultSet rs = statement.executeQuery(sql)) {
					List<Long> counts = new ArrayList<>();
					if (!rs.next()) {
						throw new SQLException("The count of rows returned no row");
					}
					for (int i = 1; i <= bounds.size(); i++) {
						counts.add(rs.getLong(singleUnbounded ? 1 : i));
					}
					return counts;
				} catch (SQLException e) {
					throw new ReadException("The rows of the default partition " + defaultPartition.name()
							+ " cannot be counted", e);
				}
			}
		};
	}
}
