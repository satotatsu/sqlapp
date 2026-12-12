package com.sqlapp.data.db.dialect.postgres.partition;

import java.nio.charset.Charset;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.sqlapp.data.db.dialect.postgres.metadata.Postgres100TableReader;
import com.sqlapp.data.db.dialect.postgres.metadata.PostgresTableReader;
import com.sqlapp.data.db.partition.ExistingPartition;
import com.sqlapp.data.db.partition.IdentifierLimit;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionEnvironment;
import com.sqlapp.data.db.partition.PartitionInspector;
import com.sqlapp.data.schemas.PartitionParent;
import com.sqlapp.data.schemas.Table;

/**
 * Finds PostgreSQL partitions: tables whose partition parent is the given
 * table. The bound is read from the bound expression kept by the table reader,
 * or from the low and high values.
 */
public class PostgresPartitionInspector implements PartitionInspector {

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		List<ExistingPartition> result = new ArrayList<>();
		for (Table table : tables) {
			PartitionParent partitionParent = table.getPartitionParent();
			if (partitionParent == null || !Objects.equals(partitionParent.getTableName(), parent.getName())) {
				continue;
			}
			String parentSchema = partitionParent.getSchemaName() != null ? partitionParent.getSchemaName()
					: table.getSchemaName();
			if (!Objects.equals(parentSchema, parent.getSchemaName())) {
				continue;
			}
			result.add(new ExistingPartition(table.getSchemaName(), table.getName(),
					PostgresPartitionBoundParser.parse(expression(table, partitionParent)), kind(table),
					"true".equals(table.getSpecifics().get(PostgresTableReader.DETACH_PENDING_SPECIFIC))));
		}
		return result;
	}

	private static ExistingPartition.Kind kind(Table table) {
		if ("true".equals(table.getSpecifics().get(PostgresTableReader.FOREIGN_TABLE_SPECIFIC))) {
			return ExistingPartition.Kind.FOREIGN_TABLE;
		}
		if (table.getPartitioning() != null) {
			return ExistingPartition.Kind.PARTITIONED_TABLE;
		}
		return ExistingPartition.Kind.TABLE;
	}

	/**
	 * Server encodings and their Java names. An encoding not listed, such as
	 * {@code SQL_ASCII}, which stores bytes as given, leaves the encoding unknown,
	 * so name lengths in bytes are not checked.
	 */
	private static final Map<String, String> ENCODINGS = Map.ofEntries(Map.entry("UTF8", "UTF-8"),
			Map.entry("EUC_JP", "EUC-JP"), Map.entry("EUC_KR", "EUC-KR"), Map.entry("EUC_CN", "GB2312"),
			Map.entry("LATIN1", "ISO-8859-1"), Map.entry("LATIN2", "ISO-8859-2"), Map.entry("LATIN3", "ISO-8859-3"),
			Map.entry("LATIN4", "ISO-8859-4"), Map.entry("LATIN5", "ISO-8859-9"), Map.entry("LATIN7", "ISO-8859-13"),
			Map.entry("LATIN9", "ISO-8859-15"), Map.entry("ISO_8859_5", "ISO-8859-5"),
			Map.entry("ISO_8859_6", "ISO-8859-6"), Map.entry("ISO_8859_7", "ISO-8859-7"),
			Map.entry("ISO_8859_8", "ISO-8859-8"), Map.entry("KOI8R", "KOI8-R"), Map.entry("KOI8U", "KOI8-U"),
			Map.entry("WIN1250", "windows-1250"), Map.entry("WIN1251", "windows-1251"),
			Map.entry("WIN1252", "windows-1252"), Map.entry("WIN1253", "windows-1253"),
			Map.entry("WIN1254", "windows-1254"), Map.entry("WIN1255", "windows-1255"),
			Map.entry("WIN1256", "windows-1256"), Map.entry("WIN1257", "windows-1257"),
			Map.entry("WIN1258", "windows-1258"), Map.entry("WIN866", "IBM866"), Map.entry("WIN874", "x-windows-874"));

	/**
	 * Reads the product, the version, and the identifier limit:
	 * {@code max_identifier_length} bytes (NAMEDATALEN - 1) in the server encoding.
	 */
	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		String productName = metaData.getDatabaseProductName();
		String productVersion = metaData.getDatabaseProductVersion();
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(
						"SELECT current_setting('max_identifier_length'), current_setting('server_encoding')")) {
			if (!rs.next()) {
				return new PartitionEnvironment(productName, productVersion, null);
			}
			int maxBytes = Integer.parseInt(rs.getString(1).trim());
			return new PartitionEnvironment(productName, productVersion,
					new IdentifierLimit(null, maxBytes, charset(rs.getString(2))));
		}
	}

	/**
	 * @param serverEncoding PostgreSQL server encoding
	 * @return the Java charset, or {@code null} when it is not known
	 */
	static Charset charset(String serverEncoding) {
		String name = serverEncoding == null ? null : ENCODINGS.get(serverEncoding.toUpperCase(java.util.Locale.ROOT));
		if (name == null || !Charset.isSupported(name)) {
			return null;
		}
		return Charset.forName(name);
	}

	private static String expression(Table table, PartitionParent partitionParent) {
		String expression = table.getSpecifics().get(Postgres100TableReader.PARTITION_BOUND_SPECIFIC);
		if (expression != null) {
			return expression;
		}
		if (partitionParent.getLowValue() != null) {
			return "FOR VALUES FROM (" + partitionParent.getLowValue() + ") TO (" + partitionParent.getHighValue()
					+ ")";
		}
		if (partitionParent.getHighValue() != null) {
			return "FOR VALUES IN (" + partitionParent.getHighValue() + ")";
		}
		return PartitionBound.Type.UNKNOWN.name();
	}
}
