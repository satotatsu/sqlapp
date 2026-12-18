package com.sqlapp.data.db.partition;

/**
 * What a policy does with rows of a new partition that are in the default
 * partition. See {@code docs/development/partition-default-rows.md}. The apply
 * must allow it too ({@link PartitionApplyOptions#allowDefaultRowMove()}).
 *
 * @param moveRows {@code true} to move the rows of the range of a new partition
 *                 from the default partition into it, in the transaction that
 *                 creates it
 * @param maxRows  most rows moved for one new partition, 1 or more; required
 *                 with {@code moveRows}, because there is no safe default for
 *                 how many rows a run rewrites under a lock
 */
public record DefaultRowMovePolicy(boolean moveRows, Long maxRows) {

	public DefaultRowMovePolicy {
		if (moveRows && maxRows == null) {
			throw new IllegalArgumentException("defaultPartition.maxRows is required with moveRows");
		}
		if (maxRows != null && !moveRows) {
			throw new IllegalArgumentException("defaultPartition.maxRows needs moveRows: true");
		}
		if (maxRows != null && maxRows < 1) {
			throw new IllegalArgumentException("defaultPartition.maxRows must be 1 or more: " + maxRows);
		}
	}

	/**
	 * @param maxRows most rows moved for one new partition
	 * @return a policy that moves rows
	 */
	public static DefaultRowMovePolicy move(long maxRows) {
		return new DefaultRowMovePolicy(true, maxRows);
	}
}
