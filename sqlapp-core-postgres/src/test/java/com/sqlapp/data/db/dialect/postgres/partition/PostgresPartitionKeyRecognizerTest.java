package com.sqlapp.data.db.dialect.postgres.partition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionKeyRecognizer.Attribute;
import com.sqlapp.data.db.dialect.postgres.partition.PostgresPartitionKeyRecognizer.Catalog;
import com.sqlapp.data.db.partition.PartitionInterval;
import com.sqlapp.data.db.partition.PartitionKey;

/**
 * Recognition of expression keys from node trees that PostgreSQL 10.23, 16.16
 * and 18.4 wrote for the same tables.
 */
class PostgresPartitionKeyRecognizerTest {

	/**
	 * {@code date_trunc('month', created)} on a timestamp column, PostgreSQL 10.
	 */
	static final String MONTH_10 = "({FUNCEXPR :funcid 2020 :funcresulttype 1114 :funcretset false :funcvariadic false :funcformat 0 :funccollid 0 :inputcollid 100 :args ({CONST :consttype 25 :consttypmod -1 :constcollid 100 :constlen -1 :constbyval false :constisnull false :location 75 :constvalue 9 [ 36 0 0 0 109 111 110 116 104 ]} {VAR :varno 1 :varattno 2 :vartype 1114 :vartypmod -1 :varcollid 0 :varlevelsup 0 :varnoold 1 :varoattno 2 :location 84}) :location 64})";
	/**
	 * {@code date_trunc('day', created AT TIME ZONE 'Asia/Tokyo')}, PostgreSQL 10.
	 */
	static final String DAY_TOKYO_10 = "({FUNCEXPR :funcid 2020 :funcresulttype 1114 :funcretset false :funcvariadic false :funcformat 0 :funccollid 0 :inputcollid 100 :args ({CONST :consttype 25 :consttypmod -1 :constcollid 100 :constlen -1 :constbyval false :constisnull false :location 77 :constvalue 7 [ 28 0 0 0 100 97 121 ]} {FUNCEXPR :funcid 1159 :funcresulttype 1114 :funcretset false :funcvariadic false :funcformat 0 :funccollid 0 :inputcollid 100 :args ({CONST :consttype 25 :consttypmod -1 :constcollid 100 :constlen -1 :constbyval false :constisnull false :location 105 :constvalue 14 [ 56 0 0 0 65 115 105 97 47 84 111 107 121 111 ]} {VAR :varno 1 :varattno 2 :vartype 1184 :vartypmod -1 :varcollid 0 :varlevelsup 0 :varnoold 1 :varoattno 2 :location 84}) :location 92}) :location 66})";
	/** {@code date_trunc('month', created)}, PostgreSQL 18. */
	static final String MONTH_18 = "({FUNCEXPR :funcid 2020 :funcresulttype 1114 :funcretset false :funcvariadic false :funcformat 0 :funccollid 0 :inputcollid 100 :args ({CONST :consttype 25 :consttypmod -1 :constcollid 100 :constlen -1 :constbyval false :constisnull false :location -1 :constvalue 9 [ 36 0 0 0 109 111 110 116 104 ]} {VAR :varno 1 :varattno 2 :vartype 1114 :vartypmod -1 :varcollid 0 :varnullingrels (b) :varlevelsup 0 :varreturningtype 0 :varnosyn 1 :varattnosyn 2 :location -1}) :location -1})";
	/**
	 * {@code date_trunc('day', created AT TIME ZONE 'Asia/Tokyo')}, PostgreSQL 18.
	 */
	static final String DAY_TOKYO_18 = "({FUNCEXPR :funcid 2020 :funcresulttype 1114 :funcretset false :funcvariadic false :funcformat 0 :funccollid 0 :inputcollid 100 :args ({CONST :consttype 25 :consttypmod -1 :constcollid 100 :constlen -1 :constbyval false :constisnull false :location -1 :constvalue 7 [ 28 0 0 0 100 97 121 ]} {FUNCEXPR :funcid 1159 :funcresulttype 1114 :funcretset false :funcvariadic false :funcformat 3 :funccollid 0 :inputcollid 100 :args ({CONST :consttype 25 :consttypmod -1 :constcollid 100 :constlen -1 :constbyval false :constisnull false :location -1 :constvalue 14 [ 56 0 0 0 65 115 105 97 47 84 111 107 121 111 ]} {VAR :varno 1 :varattno 2 :vartype 1184 :vartypmod -1 :varcollid 0 :varnullingrels (b) :varlevelsup 0 :varreturningtype 0 :varnosyn 1 :varattnosyn 2 :location -1}) :location -1}) :location -1})";
	/** {@code date_trunc('month', created, 'Asia/Tokyo')}, PostgreSQL 16. */
	static final String MONTH_ZONED_16 = "({FUNCEXPR :funcid 1284 :funcresulttype 1184 :funcretset false :funcvariadic false :funcformat 0 :funccollid 0 :inputcollid 100 :args ({CONST :consttype 25 :consttypmod -1 :constcollid 100 :constlen -1 :constbyval false :constisnull false :location 77 :constvalue 9 [ 36 0 0 0 109 111 110 116 104 ]} {VAR :varno 1 :varattno 2 :vartype 1184 :vartypmod -1 :varcollid 0 :varnullingrels (b) :varlevelsup 0 :varnosyn 1 :varattnosyn 2 :location 86} {CONST :consttype 25 :consttypmod -1 :constcollid 100 :constlen -1 :constbyval false :constisnull false :location 95 :constvalue 14 [ 56 0 0 0 65 115 105 97 47 84 111 107 121 111 ]}) :location 66})";
	/** {@code date_trunc('month', created, 'Asia/Tokyo')}, PostgreSQL 18. */
	static final String MONTH_ZONED_18 = "({FUNCEXPR :funcid 1284 :funcresulttype 1184 :funcretset false :funcvariadic false :funcformat 0 :funccollid 0 :inputcollid 100 :args ({CONST :consttype 25 :consttypmod -1 :constcollid 100 :constlen -1 :constbyval false :constisnull false :location -1 :constvalue 9 [ 36 0 0 0 109 111 110 116 104 ]} {VAR :varno 1 :varattno 2 :vartype 1184 :vartypmod -1 :varcollid 0 :varnullingrels (b) :varlevelsup 0 :varreturningtype 0 :varnosyn 1 :varattnosyn 2 :location -1} {CONST :consttype 25 :consttypmod -1 :constcollid 100 :constlen -1 :constbyval false :constisnull false :location -1 :constvalue 14 [ 56 0 0 0 65 115 105 97 47 84 111 107 121 111 ]}) :location -1})";
	/** {@code (created::date)}, PostgreSQL 18. */
	static final String CAST_18 = "({FUNCEXPR :funcid 2029 :funcresulttype 1082 :funcretset false :funcvariadic false :funcformat 1 :funccollid 0 :inputcollid 0 :args ({VAR :varno 1 :varattno 2 :vartype 1114 :vartypmod -1 :varcollid 0 :varnullingrels (b) :varlevelsup 0 :varreturningtype 0 :varnosyn 1 :varattnosyn 2 :location -1}) :location -1})";

	private static final Map<Integer, Attribute> LOCAL = Map.of(1, new Attribute("id", 23, "integer"), 2,
			new Attribute("created", 1114, "timestamp without time zone"));
	private static final Map<Integer, Attribute> ZONED = Map.of(1, new Attribute("id", 23, "integer"), 2,
			new Attribute("created", 1184, "timestamp with time zone"));

	private static Catalog catalog(String tree, int version, Map<Integer, Attribute> attributes, String opclass,
			long opcintype) {
		return new Catalog("r", "0", tree, opclass, true, opcintype, 2020, 1159, version >= 120000 ? 1284L : null,
				version >= 160000 ? "i" : version >= 120000 ? "s" : null, 25, 1114, 1184, version, attributes);
	}

	private static Catalog local(String tree, int version, Map<Integer, Attribute> attributes) {
		return catalog(tree, version, attributes, "timestamp_ops", 1114);
	}

	private static String reason(Catalog catalog) {
		return assertThrows(PartitionKey.UnsupportedKeyException.class,
				() -> PostgresPartitionKeyRecognizer.recognize(catalog)).getMessage();
	}

	@Test
	void recognizesTheMonthOfATimestampOn10And18() {
		for (String tree : List.of(MONTH_10, MONTH_18)) {
			PartitionKey key = PostgresPartitionKeyRecognizer.recognize(local(tree, 180004, LOCAL));
			assertEquals(PartitionKey.Kind.EXPRESSION, key.kind());
			assertEquals("created", key.columnName());
			assertEquals("timestamp without time zone", key.columnType());
			assertEquals(LocalDateTime.class, key.valueClass());
			assertEquals(PartitionInterval.MONTH, key.unit());
			assertNull(key.timeZone());
			assertEquals("timestamp_ops", key.operatorClass());
			assertEquals("date_trunc(month, created)", key.describe());
		}
	}

	@Test
	void recognizesTheDayAtATimeZoneOn10And18() {
		for (String tree : List.of(DAY_TOKYO_10, DAY_TOKYO_18)) {
			PartitionKey key = PostgresPartitionKeyRecognizer.recognize(local(tree, 100023, ZONED));
			assertEquals(LocalDateTime.class, key.valueClass());
			assertEquals(PartitionInterval.DAY, key.unit());
			assertEquals(ZoneId.of("Asia/Tokyo"), key.timeZone());
			assertEquals("timestamp with time zone", key.columnType());
			assertEquals("date_trunc(day, created AT TIME ZONE Asia/Tokyo)", key.describe());
		}
	}

	@Test
	void recognizesTheZonedFormFrom16() {
		for (String tree : List.of(MONTH_ZONED_16, MONTH_ZONED_18)) {
			PartitionKey key = PostgresPartitionKeyRecognizer
					.recognize(catalog(tree, 160016, ZONED, "timestamptz_ops", 1184));
			assertEquals(OffsetDateTime.class, key.valueClass());
			assertTrue(key.databaseBounds());
			assertEquals(ZoneId.of("Asia/Tokyo"), key.timeZone());
			assertEquals("date_trunc(month, created, Asia/Tokyo)", key.describe());
		}
	}

	@Test
	void rejectsTheZonedFormBefore16OrWhenNotImmutable() {
		assertTrue(reason(catalog(MONTH_ZONED_16, 150020, ZONED, "timestamptz_ops", 1184)).contains("16 or later"));
		Catalog stable = new Catalog("r", "0", MONTH_ZONED_18, "timestamptz_ops", true, 1184, 2020, 1159, 1284L, "s",
				25, 1114, 1184, 180004, ZONED);
		assertTrue(reason(stable).contains("not IMMUTABLE"));
	}

	@Test
	void rejectsOtherFunctionsSuchAsAUserDateTrunc() {
		String user = MONTH_18.replace(":funcid 2020", ":funcid 16390");
		assertTrue(reason(local(user, 180004, LOCAL)).contains("function OID 16390"));
		assertTrue(reason(local(CAST_18, 180004, LOCAL)).contains("function OID 2029"));
	}

	@Test
	void rejectsOtherUnits() {
		String week = MONTH_18.replace(":constvalue 9 [ 36 0 0 0 109 111 110 116 104 ]",
				":constvalue 8 [ 32 0 0 0 119 101 101 107 ]");
		assertTrue(reason(local(week, 180004, LOCAL)).contains("'week'"));
		String upper = MONTH_18.replace(":constvalue 9 [ 36 0 0 0 109 111 110 116 104 ]",
				":constvalue 9 [ 36 0 0 0 77 79 78 84 72 ]");
		assertTrue(reason(local(upper, 180004, LOCAL)).contains("'MONTH'"));
	}

	@Test
	void recognizesHoursAndYears() {
		String hour = MONTH_18.replace(":constvalue 9 [ 36 0 0 0 109 111 110 116 104 ]",
				":constvalue 8 [ 32 0 0 0 104 111 117 114 ]");
		assertEquals(PartitionInterval.HOUR,
				PostgresPartitionKeyRecognizer.recognize(local(hour, 180004, LOCAL)).unit());
		String year = MONTH_18.replace(":constvalue 9 [ 36 0 0 0 109 111 110 116 104 ]",
				":constvalue 8 [ 32 0 0 0 121 101 97 114 ]");
		assertEquals(PartitionInterval.YEAR,
				PostgresPartitionKeyRecognizer.recognize(local(year, 180004, LOCAL)).unit());
	}

	@Test
	void rejectsAbbreviationsOffsetsAndEtcZones() {
		for (String zone : List.of("JST", "+09", "Etc/GMT-9", "asia/tokyo", "Asia/Nowhere", "posix/Asia/Tokyo")) {
			String tree = DAY_TOKYO_18.replace(":constvalue 14 [ 56 0 0 0 65 115 105 97 47 84 111 107 121 111 ]",
					":constvalue " + (zone.length() + 4) + " [ " + varlena(zone) + "]");
			assertTrue(reason(local(tree, 180004, ZONED)).contains(zone), zone);
		}
		String utc = DAY_TOKYO_18.replace(":constvalue 14 [ 56 0 0 0 65 115 105 97 47 84 111 107 121 111 ]",
				":constvalue 7 [ 28 0 0 0 85 84 67 ]");
		assertEquals(ZoneId.of("UTC"), PostgresPartitionKeyRecognizer.recognize(local(utc, 180004, ZONED)).timeZone());
	}

	private static String varlena(String text) {
		StringBuilder builder = new StringBuilder();
		int length = (text.length() + 4) << 2;
		builder.append(length & 0xFF).append(" 0 0 0 ");
		for (char c : text.toCharArray()) {
			builder.append((int) c).append(' ');
		}
		return builder.toString();
	}

	@Test
	void readsATextWithAOneByteHeader() {
		String shortHeader = MONTH_18.replace(":constvalue 9 [ 36 0 0 0 109 111 110 116 104 ]",
				":constvalue 6 [ 13 109 111 110 116 104 ]");
		assertEquals(PartitionInterval.MONTH,
				PostgresPartitionKeyRecognizer.recognize(local(shortHeader, 180004, LOCAL)).unit());
		String wrongLength = MONTH_18.replace(":constvalue 9 [ 36 0 0 0 109 111 110 116 104 ]",
				":constvalue 9 [ 40 0 0 0 109 111 110 116 104 ]");
		assertTrue(reason(local(wrongLength, 180004, LOCAL)).contains("cannot be read"));
	}

	@Test
	void checksTheColumnAndItsType() {
		assertTrue(reason(local(MONTH_18, 180004, ZONED)).contains("not timestamp without time zone"));
		assertTrue(reason(local(MONTH_18.replace(":varattno 2", ":varattno 3"), 180004, LOCAL))
				.contains("column number 3"));
		assertTrue(
				reason(local(MONTH_18.replace(":varno 1", ":varno 2"), 180004, LOCAL)).contains("other than a column"));
		assertTrue(reason(local(MONTH_18.replace(":vartype 1114", ":vartype 1184"), 180004, LOCAL))
				.contains("not timestamp without time zone"));
	}

	@Test
	void checksTheResultTypeAndTheOperatorClass() {
		assertTrue(reason(local(MONTH_18.replace(":funcresulttype 1114", ":funcresulttype 1184"), 180004, LOCAL))
				.contains("does not return"));
		assertTrue(reason(catalog(MONTH_18, 180004, LOCAL, "my_timestamp_ops", 1114)).contains("operator class"));
		Catalog notDefault = new Catalog("r", "0", MONTH_18, "timestamp_ops", false, 1114, 2020, 1159, 1284L, "i", 25,
				1114, 1184, 180004, LOCAL);
		assertTrue(reason(notDefault).contains("operator class"));
	}

	@Test
	void rejectsUnknownNodesMissingFieldsAndOtherKeys() {
		String relabel = MONTH_18.replace("{VAR :varno", "{RELABELTYPE :varno");
		assertTrue(reason(local(relabel, 180004, LOCAL)).contains("RELABELTYPE"));
		assertTrue(reason(local(MONTH_18.replace(" :funcresulttype 1114", ""), 180004, LOCAL))
				.contains("no field funcresulttype"));
		assertTrue(reason(local(MONTH_18.substring(0, 40), 180004, LOCAL)).contains("cannot be read"));
		Catalog twoElements = new Catalog("r", "0 0", MONTH_18, "timestamp_ops", true, 1114, 2020, 1159, 1284L, "i", 25,
				1114, 1184, 180004, LOCAL);
		assertTrue(reason(twoElements).contains("not one expression"));
		Catalog list = new Catalog("l", "0", MONTH_18, "timestamp_ops", true, 1114, 2020, 1159, 1284L, "i", 25, 1114,
				1184, 180004, LOCAL);
		assertTrue(reason(list).contains("RANGE"));
	}
}
