package com.sqlapp.data.db.partition;

import java.util.List;
import java.util.Objects;

import com.sqlapp.data.db.sql.SqlOperation;

/**
 * The move of the rows of the range of a new partition out of the default
 * partition, planned with the creation of the partition. See
 * {@code docs/development/partition-default-rows.md}.
 *
 * @param schemaName schema of the default partition
 * @param name       name of the default partition
 * @param id         identifier of the default partition (PostgreSQL OID)
 * @param rows       rows of the range counted when planned; the apply counts
 *                   again under the lock
 * @param maxRows    most rows the policy moves
 * @param columns    columns moved, in order: the columns of the table without
 *                   generated columns
 * @param sql        the SQL of each step, or {@code null} when the creation
 *                   itself moves the rows: the split of a partition up to
 *                   {@code MAXVALUE} on a database with upper bounds only
 *                   ({@link PartitionDdlFactory#upperBoundsOnly()}), where
 *                   {@code rows} counts every row of that partition
 */
public record DefaultRowMove(String schemaName, String name, long id, long rows, long maxRows,
		List<String> columns, Sql sql) {

	public DefaultRowMove {
		Objects.requireNonNull(name, "name");
		columns = columns == null ? List.of() : List.copyOf(columns);
	}

	/**
	 * @return {@code schema.name} of the default partition
	 */
	public String qualifiedName() {
		return PartitionMaintenance.qualified(schemaName, name);
	}

	/**
	 * The SQL of the move, run in this order in one transaction.
	 *
	 * @param lock      locks the default partition against writes
	 *                  ({@code SHARE ROW EXCLUSIVE})
	 * @param create    creates the new partition as a table of its own, like the
	 *                  partitioned table
	 * @param addCheck  adds a CHECK constraint equal to the bound, so that the
	 *                  attach does not scan the new table
	 * @param move      deletes the rows of the range from the default partition
	 *                  and inserts them into the new table, in one statement whose
	 *                  update count is the number of rows moved
	 * @param attach    attaches the new table as the partition
	 * @param dropCheck drops the CHECK constraint of {@code addCheck}
	 */
	public record Sql(SqlOperation lock, SqlOperation create, SqlOperation addCheck, SqlOperation move,
			SqlOperation attach, SqlOperation dropCheck) {

		public Sql {
			Objects.requireNonNull(lock, "lock");
			Objects.requireNonNull(create, "create");
			Objects.requireNonNull(addCheck, "addCheck");
			Objects.requireNonNull(move, "move");
			Objects.requireNonNull(attach, "attach");
			Objects.requireNonNull(dropCheck, "dropCheck");
		}

		/**
		 * @return the statements in order
		 */
		public List<SqlOperation> list() {
			return List.of(lock, create, addCheck, move, attach, dropCheck);
		}
	}
}
