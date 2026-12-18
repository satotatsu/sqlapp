package com.sqlapp.data.db.dialect.postgres.partition;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.sqlapp.data.db.dialect.postgres.partition.PostgresNodeTree.Atom;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresNodeTree.Node;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresNodeTree.NodeList;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionKey;

/**
 * Recognizes a partition key of one expression that partition maintenance
 * supports, from the catalog rows of the table. See
 * {@code docs/development/partition-expression-keys.md}. Supported shapes:
 * <ul>
 * <li>{@code date_trunc('hour' | 'day' | 'month' | 'year', column)} on a
 * {@code timestamp} column</li>
 * <li>{@code date_trunc(unit, column AT TIME ZONE 'Area/Location')} on a
 * {@code timestamptz} column</li>
 * <li>{@code date_trunc(unit, column, 'Area/Location')} on a
 * {@code timestamptz} column, PostgreSQL 16 or later, where the function is
 * {@code IMMUTABLE}</li>
 * </ul>
 * Functions are recognized by the OIDs that the catalog query resolves from
 * their {@code pg_catalog} signatures, and every argument, type, constant and
 * column is checked. Anything else, including an unknown node type or a missing
 * field, is unsupported. PostgreSQL itself rejects many other shapes, such as
 * {@code date_trunc(text, timestamptz)} (not {@code IMMUTABLE}) and the
 * 3-argument form before 16; they are unsupported here too.
 */
public final class PostgresPartitionKeyRecognizer {

	private PostgresPartitionKeyRecognizer() {
	}

	/** First server version where the 3-argument form is supported. */
	public static final int ZONED_TRUNC_VERSION = 160000;

	/**
	 * A column of the table.
	 *
	 * @param name     column name
	 * @param typeId   type OID
	 * @param typeName type as {@code format_type} writes it
	 */
	public record Attribute(String name, long typeId, String typeName) {
	}

	/**
	 * What the catalog query reads for one partitioned table.
	 *
	 * @param strategy            {@code partstrat}
	 * @param keyAttributes       {@code partattrs} as text, such as {@code 0}
	 * @param expressions         {@code partexprs} as text, or {@code null}
	 * @param operatorClass       name of the operator class of the key
	 * @param defaultClass        {@code opcdefault} of the operator class
	 * @param classInputType      {@code opcintype} of the operator class
	 * @param truncLocal          OID of {@code date_trunc(text,timestamp)}
	 * @param timezone            OID of {@code timezone(text,timestamptz)}
	 * @param truncZone           OID of {@code date_trunc(text,timestamptz,text)},
	 *                            or {@code null} when the server has none
	 * @param truncZoneVolatility {@code provolatile} of that function, or
	 *                            {@code null}
	 * @param textType            OID of {@code text}
	 * @param timestampType       OID of {@code timestamp}
	 * @param timestamptzType     OID of {@code timestamptz}
	 * @param serverVersion       {@code server_version_num}
	 * @param attributes          columns of the table by number
	 */
	public record Catalog(String strategy, String keyAttributes, String expressions, String operatorClass,
			boolean defaultClass, long classInputType, long truncLocal, long timezone, Long truncZone,
			String truncZoneVolatility, long textType, long timestampType, long timestamptzType, int serverVersion,
			Map<Integer, Attribute> attributes) {
	}

	private static final Set<String> AREAS = Set.of("Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic",
			"Australia", "Europe", "Indian", "Pacific");

	private static final Pattern REGION = Pattern
			.compile("[A-Za-z][A-Za-z0-9_+\\-]*(?:/[A-Za-z][A-Za-z0-9_+\\-]*){1,2}");

	/**
	 * @param catalog catalog rows of the table
	 * @return the resolved key
	 * @throws PartitionKey.UnsupportedKeyException when the key is not supported,
	 *                                              with the reason
	 */
	public static PartitionKey recognize(Catalog catalog) {
		if (!"r".equals(catalog.strategy())) {
			throw unsupported("the table is not partitioned by RANGE");
		}
		if (!"0".equals(catalog.keyAttributes() == null ? null : catalog.keyAttributes().trim())) {
			throw unsupported("the key is not one expression");
		}
		Object tree;
		try {
			tree = PostgresNodeTree.parse(catalog.expressions());
		} catch (PostgresNodeTree.FormatException e) {
			throw unsupported("the key expression cannot be read: " + e.getMessage());
		}
		try {
			return recognize(catalog, tree);
		} catch (PostgresNodeTree.FormatException e) {
			throw unsupported(e.getMessage());
		}
	}

	private static PartitionKey recognize(Catalog catalog, Object tree) {
		if (!(tree instanceof NodeList list) || list.items().size() != 1) {
			throw unsupported("the key is not one expression");
		}
		Node top = node(list.items().get(0), "FUNCEXPR", "the key");
		long function = top.number("funcid");
		List<Object> args = function(top);
		if (function == catalog.truncLocal()) {
			return truncLocal(catalog, top, args);
		}
		if (catalog.truncZone() != null && function == catalog.truncZone()) {
			return truncZone(catalog, top, args);
		}
		throw unsupported("the function of the key is not pg_catalog.date_trunc(text,timestamp without time zone)"
				+ " or, on PostgreSQL 16 or later, pg_catalog.date_trunc(text,timestamp with time zone,text)"
				+ " (function OID " + function + ")");
	}

	private static PartitionKey truncLocal(Catalog catalog, Node top, List<Object> args) {
		if (args.size() != 2) {
			throw unsupported("date_trunc has " + args.size() + " arguments");
		}
		resultType(top, catalog.timestampType(), "timestamp without time zone");
		PartitionInterval unit = unit(catalog, args.get(0));
		Object value = args.get(1);
		if (value instanceof Node node && "VAR".equals(node.type())) {
			Attribute column = column(catalog, node, catalog.timestampType(), "timestamp without time zone");
			operatorClass(catalog, catalog.timestampType(), "timestamp_ops");
			return new PartitionKey(PartitionKey.Kind.EXPRESSION, column.name(), column.typeName(), LocalDateTime.class,
					"pg_catalog.date_trunc(text,timestamp without time zone)", unit, null, catalog.operatorClass());
		}
		Node shift = node(value, "FUNCEXPR", "the value of date_trunc");
		if (shift.number("funcid") != catalog.timezone()) {
			throw unsupported("the value of date_trunc is not a column or column AT TIME ZONE 'zone'"
					+ " (function OID " + shift.number("funcid") + ")");
		}
		resultType(shift, catalog.timestampType(), "timestamp without time zone");
		List<Object> shiftArgs = function(shift);
		if (shiftArgs.size() != 2) {
			throw unsupported("timezone has " + shiftArgs.size() + " arguments");
		}
		ZoneId zone = zone(catalog, shiftArgs.get(0));
		Attribute column = column(catalog, node(shiftArgs.get(1), "VAR", "the value of AT TIME ZONE"),
				catalog.timestamptzType(), "timestamp with time zone");
		operatorClass(catalog, catalog.timestampType(), "timestamp_ops");
		return new PartitionKey(PartitionKey.Kind.EXPRESSION, column.name(), column.typeName(), LocalDateTime.class,
				"pg_catalog.date_trunc(text,pg_catalog.timezone(text,timestamp with time zone))", unit, zone,
				catalog.operatorClass());
	}

	private static PartitionKey truncZone(Catalog catalog, Node top, List<Object> args) {
		if (catalog.serverVersion() < ZONED_TRUNC_VERSION) {
			throw unsupported("date_trunc with a time zone needs PostgreSQL 16 or later");
		}
		if (!"i".equals(catalog.truncZoneVolatility())) {
			throw unsupported("date_trunc(text,timestamp with time zone,text) is not IMMUTABLE on the server");
		}
		if (args.size() != 3) {
			throw unsupported("date_trunc has " + args.size() + " arguments");
		}
		resultType(top, catalog.timestamptzType(), "timestamp with time zone");
		PartitionInterval unit = unit(catalog, args.get(0));
		Attribute column = column(catalog, node(args.get(1), "VAR", "the value of date_trunc"),
				catalog.timestamptzType(), "timestamp with time zone");
		ZoneId zone = zone(catalog, args.get(2));
		operatorClass(catalog, catalog.timestamptzType(), "timestamptz_ops");
		return new PartitionKey(PartitionKey.Kind.EXPRESSION, column.name(), column.typeName(), OffsetDateTime.class,
				"pg_catalog.date_trunc(text,timestamp with time zone,text)", unit, zone, catalog.operatorClass());
	}

	private static List<Object> function(Node node) {
		if (node.bool("funcretset")) {
			throw unsupported("the function returns a set");
		}
		if (node.bool("funcvariadic")) {
			throw unsupported("the function is called with VARIADIC");
		}
		return node.list("args").items();
	}

	private static void resultType(Node node, long type, String typeName) {
		if (node.number("funcresulttype") != type) {
			throw unsupported("the function does not return " + typeName);
		}
	}

	private static Node node(Object value, String type, String what) {
		if (value instanceof Node node) {
			if (type.equals(node.type())) {
				return node;
			}
			throw unsupported(what + " is a " + node.type() + ", not a " + type);
		}
		throw unsupported(what + " is not a node");
	}

	private static PartitionInterval unit(Catalog catalog, Object value) {
		String unit = text(catalog, value, "the unit");
		return switch (unit) {
		case "hour" -> PartitionInterval.HOUR;
		case "day" -> PartitionInterval.DAY;
		case "month" -> PartitionInterval.MONTH;
		case "year" -> PartitionInterval.YEAR;
		default -> throw unsupported("the unit is '" + unit + "', not 'hour', 'day', 'month' or 'year'");
		};
	}

	private static ZoneId zone(Catalog catalog, Object value) {
		String zone = text(catalog, value, "the time zone");
		if (!"UTC".equals(zone)) {
			int slash = zone.indexOf('/');
			if (!REGION.matcher(zone).matches() || slash < 0 || !AREAS.contains(zone.substring(0, slash))) {
				throw unsupported("the time zone '" + zone
						+ "' is not an IANA region name such as Asia/Tokyo, or UTC; abbreviations, offsets and Etc/ names are not supported");
			}
		}
		try {
			ZoneId id = ZoneId.of(zone);
			if (!id.getId().equals(zone)) {
				throw unsupported("the time zone '" + zone + "' is not known as written");
			}
			return id;
		} catch (DateTimeException e) {
			throw unsupported("the time zone '" + zone + "' is not known: " + e.getMessage());
		}
	}

	/**
	 * @return the value of a {@code CONST} of type {@code text}
	 */
	private static String text(Catalog catalog, Object value, String what) {
		Node node = node(value, "CONST", what);
		if (node.number("consttype") != catalog.textType()) {
			throw unsupported(what + " is not a constant of type text");
		}
		if (node.bool("constisnull")) {
			throw unsupported(what + " is NULL");
		}
		if (node.bool("constbyval") || node.number("constlen") != -1) {
			throw unsupported(what + " is not stored as text");
		}
		return varlena(node.values("constvalue"), what);
	}

	/**
	 * Decodes {@code :constvalue N [ b0 b1 ... ]} of a text value: a 4-byte
	 * little-endian header or a 1-byte header followed by UTF-8 bytes. Anything
	 * else is unsupported.
	 */
	static String varlena(List<Object> values, String what) {
		if (values.size() < 3 || !(values.get(0) instanceof Atom length) || !isAtom(values.get(1), "[")
				|| !isAtom(values.get(values.size() - 1), "]")) {
			throw unsupported(what + " cannot be read");
		}
		int count;
		try {
			count = Integer.parseInt(length.text());
		} catch (NumberFormatException e) {
			throw unsupported(what + " cannot be read");
		}
		List<Object> items = values.subList(2, values.size() - 1);
		if (items.size() != count) {
			throw unsupported(what + " cannot be read");
		}
		byte[] bytes = new byte[count];
		for (int i = 0; i < count; i++) {
			if (!(items.get(i) instanceof Atom atom)) {
				throw unsupported(what + " cannot be read");
			}
			int b;
			try {
				b = Integer.parseInt(atom.text());
			} catch (NumberFormatException e) {
				throw unsupported(what + " cannot be read");
			}
			if (b < -128 || b > 255) {
				throw unsupported(what + " cannot be read");
			}
			bytes[i] = (byte) b;
		}
		int header;
		if (count >= 1 && (bytes[0] & 0x01) == 0x01 && (bytes[0] & 0xFF) != 0x01) {
			header = 1;
			if ((bytes[0] & 0xFF) >>> 1 != count) {
				throw unsupported(what + " cannot be read");
			}
		} else if (count >= 4 && (bytes[0] & 0x03) == 0) {
			header = 4;
			long word = (bytes[0] & 0xFFL) | (bytes[1] & 0xFFL) << 8 | (bytes[2] & 0xFFL) << 16
					| (bytes[3] & 0xFFL) << 24;
			if (word >>> 2 != count) {
				throw unsupported(what + " cannot be read");
			}
		} else {
			throw unsupported(what + " cannot be read");
		}
		java.nio.charset.CharsetDecoder decoder = java.nio.charset.StandardCharsets.UTF_8.newDecoder();
		try {
			return decoder.decode(java.nio.ByteBuffer.wrap(bytes, header, count - header)).toString();
		} catch (java.nio.charset.CharacterCodingException e) {
			throw unsupported(what + " is not UTF-8 text");
		}
	}

	private static boolean isAtom(Object value, String text) {
		return value instanceof Atom atom && atom.text().equals(text);
	}

	private static Attribute column(Catalog catalog, Node var, long type, String typeName) {
		if (var.number("varno") != 1 || var.number("varlevelsup") != 0) {
			throw unsupported("the expression refers to something other than a column of the table");
		}
		long number = var.number("varattno");
		Attribute column = number > 0 && number <= Integer.MAX_VALUE ? catalog.attributes().get((int) number) : null;
		if (column == null) {
			throw unsupported("the column number " + number + " of the key is not a column of the table");
		}
		if (var.number("vartype") != type || column.typeId() != type) {
			throw unsupported("the column " + column.name() + " is " + column.typeName() + ", not " + typeName);
		}
		return column;
	}

	private static void operatorClass(Catalog catalog, long type, String name) {
		if (!name.equals(catalog.operatorClass()) || !catalog.defaultClass() || catalog.classInputType() != type) {
			throw unsupported("the operator class " + catalog.operatorClass() + " is not the default " + name);
		}
	}

	private static PartitionKey.UnsupportedKeyException unsupported(String reason) {
		return new PartitionKey.UnsupportedKeyException(reason);
	}
}
