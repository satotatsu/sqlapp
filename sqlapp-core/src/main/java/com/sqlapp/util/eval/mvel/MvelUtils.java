/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.util.eval.mvel;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UnsupportedEncodingException;
import java.net.URISyntaxException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.time.temporal.Temporal;
import java.util.Calendar;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.apache.commons.text.RandomStringGenerator;

import com.sqlapp.data.converter.Converters;
import com.sqlapp.util.CommonUtils;
import com.sqlapp.util.DateUtils;
import com.sqlapp.util.FileUtils;
import com.sqlapp.util.Java8DateUtils;

/**
 * MVEL式に自動登録するメソッド群
 * 
 * @author satoh
 *
 */
public final class MvelUtils {

	private MvelUtils() {
	}

	/**
	 * NULLもしくは空文字の判定
	 * 
	 * @param obj 判定対象のオブジェクト
	 * @return NULLもしくは空文字の場合、true
	 */
	public static boolean isEmpty(final Object obj) {
		return CommonUtils.isEmpty(obj);
	}

	/**
	 * NULLでも空文字でもない場合、<code>true</code>を返します。
	 * 
	 * @param obj 判定対象のオブジェクト
	 * @return NULLでも空文字でもない場合、<code>true</code>
	 */
	public static boolean isNotEmpty(final Object obj) {
		return CommonUtils.isNotEmpty(obj);
	}

	/**
	 * NULLもしくは空文字もしくはスペースかタブのみで構成されていない場合、<code>true</code>を返します
	 * 
	 * @param obj 判定対象のオブジェクト
	 * @return NULLもしくは空文字のみで構成されていない場合、<code>true</code>
	 */
	public static boolean isNotBlank(final Object obj) {
		return CommonUtils.isNotBlank(obj);
	}

	/**
	 * NULLもしくは空文字もしくはスペースかタブのみで構成されているかを判定します
	 * 
	 * @param obj 判定対象のオブジェクト
	 * @return NULLもしくは空文字の場合、true
	 */
	public static boolean isBlank(final Object obj) {
		return CommonUtils.isBlank(obj);
	}

	/**
	 * NULLでない最初の要素を返します
	 * 
	 * @param <T>
	 * @param args
	 */
	public static <T> T coalesce(final Object... args) {
		return CommonUtils.coalesce(args);
	}

	/**
	 * 文字列を反対に並べ替えた結果を取得します。
	 * 
	 * @param value
	 */
	public static String reverse(final String value) {
		return CommonUtils.reverse(value);
	}

	/**
	 * Iterableかを判定します。
	 * 
	 * @param obj 判定対象のオブジェクト
	 * @return Iterableの場合true
	 */
	public static boolean isIterable(final Object obj) {
		if (obj == null) {
			return false;
		}
		if (obj.getClass().isArray()) {
			return obj.getClass().isArray();
		} else if (obj instanceof Iterable) {
			return true;
		} else if (obj instanceof Map) {
			return true;
		} else if (obj instanceof Enumeration) {
			return true;
		}
		return false;
	}

	/**
	 * 秒の加算を実行します
	 * 
	 * @param date    日時
	 * @param seconds 加算する秒
	 * @return 秒を加算した結果
	 */
	public static Object addSeconds(final Object date, final int seconds) {
		if (date == null) {
			return null;
		}
		if (date instanceof Time) {
			return DateUtils.addSeconds((Time) date, seconds);
		} else if (date instanceof Timestamp) {
			return DateUtils.addSeconds((Timestamp) date, seconds);
		} else if (date instanceof Date) {
			return DateUtils.addSeconds((Date) date, seconds);
		} else if (date instanceof Calendar) {
			return DateUtils.addSeconds((Calendar) date, seconds);
		} else if (date instanceof Temporal) {
			return Java8DateUtils.addSeconds((Temporal) date, seconds);
		}
		throw new IllegalArgumentException("invalid type. date=" + date.getClass());
	}

	/**
	 * ミリ秒の加算を実行します
	 * 
	 * @param date   日時
	 * @param millis 加算するミリ秒
	 * @return ミリ秒を加算した結果
	 */
	public static Object addMilliSeconds(final Object date, final int millis) {
		if (date == null) {
			return null;
		}
		if (date instanceof Time) {
			return DateUtils.addMilliSeconds((Time) date, millis);
		} else if (date instanceof Timestamp) {
			return DateUtils.addMilliSeconds((Timestamp) date, millis);
		} else if (date instanceof Date) {
			return DateUtils.addMilliSeconds((Date) date, millis);
		} else if (date instanceof Calendar) {
			return DateUtils.addMilliSeconds((Calendar) date, millis);
		} else if (date instanceof Temporal) {
			return Java8DateUtils.addMilliSeconds((Temporal) date, millis);
		}
		throw new IllegalArgumentException("invalid type. date=" + date.getClass());
	}

	/**
	 * 分の加算を実行します
	 * 
	 * @param date    時刻
	 * @param minutes 加算する分
	 * @return 分を加算した結果
	 */
	public static Object addMinutes(final Object date, final int minutes) {
		if (date == null) {
			return null;
		}
		if (date instanceof Time) {
			return DateUtils.addMinutes((Time) date, minutes);
		} else if (date instanceof Timestamp) {
			return DateUtils.addMinutes((Timestamp) date, minutes);
		} else if (date instanceof Date) {
			return DateUtils.addMinutes((Date) date, minutes);
		} else if (date instanceof Calendar) {
			return DateUtils.addMinutes((Calendar) date, minutes);
		} else if (date instanceof Temporal) {
			return Java8DateUtils.addMinutes((Temporal) date, minutes);
		}
		throw new IllegalArgumentException("invalid type. date=" + date.getClass());
	}

	/**
	 * 時の加算を実行します
	 * 
	 * @param date  日時
	 * @param hours 加算する時
	 * @return 時を加算した結果
	 */
	public static Object addHours(final Object date, final int hours) {
		if (date == null) {
			return null;
		}
		if (date instanceof Time) {
			return DateUtils.addHours((Time) date, hours);
		} else if (date instanceof Timestamp) {
			return DateUtils.addHours((Timestamp) date, hours);
		} else if (date instanceof Date) {
			return DateUtils.addHours((Date) date, hours);
		} else if (date instanceof Calendar) {
			return DateUtils.addHours((Calendar) date, hours);
		} else if (date instanceof Temporal) {
			return Java8DateUtils.addHours((Temporal) date, hours);
		}
		throw new IllegalArgumentException("invalid type. date=" + date.getClass());
	}

	/**
	 * 日付の加算を実行します
	 * 
	 * @param date 日付型
	 * @param days 加算する日付
	 * @return 日付を加算した結果
	 */
	public static Object addDays(final Object date, final int days) {
		if (date == null) {
			return null;
		}
		if (date instanceof java.sql.Date) {
			return DateUtils.addDays((java.sql.Date) date, days);
		} else if (date instanceof Timestamp) {
			return DateUtils.addDays((Timestamp) date, days);
		} else if (date instanceof Date) {
			return DateUtils.addDays((Date) date, days);
		} else if (date instanceof Calendar) {
			return DateUtils.addDays((Calendar) date, days);
		} else if (date instanceof Temporal) {
			return Java8DateUtils.addDays((Temporal) date, days);
		} else if (date instanceof MonthDay) {
			return Java8DateUtils.addDays((MonthDay) date, days);
		}
		throw new IllegalArgumentException("invalid type. date=" + date.getClass());
	}

	/**
	 * 月の加算を実行します
	 * 
	 * @param date   日付型
	 * @param months 加算する月
	 * @return 月を加算した結果のカレンダー
	 */
	public static Object addMonths(final Object date, final int months) {
		if (date == null) {
			return null;
		}
		if (date instanceof java.sql.Date) {
			return DateUtils.addMonths((java.sql.Date) date, months);
		} else if (date instanceof Timestamp) {
			return DateUtils.addMonths((Timestamp) date, months);
		} else if (date instanceof Date) {
			return DateUtils.addMonths((Date) date, months);
		} else if (date instanceof Calendar) {
			return DateUtils.addMonths((Calendar) date, months);
		} else if (date instanceof Temporal) {
			return Java8DateUtils.addMonths((Temporal) date, months);
		} else if (date instanceof MonthDay) {
			return Java8DateUtils.addMonths((MonthDay) date, months);
		} else if (date instanceof Month) {
			return Java8DateUtils.addMonths((Month) date, months);
		}
		throw new IllegalArgumentException("invalid type. date=" + date.getClass());
	}

	/**
	 * 日付のフォーマットを実行します
	 * 
	 * @param date   日付型
	 * @param months フォーマット
	 * @return フォーマットした日付
	 */
	public static Object formatDate(final Object date, final String format) {
		if (date == null) {
			return null;
		}
		if (date instanceof java.sql.Date) {
			return DateUtils.format((java.sql.Date) date, format);
		} else if (date instanceof Timestamp) {
			return DateUtils.format((Timestamp) date, format);
		} else if (date instanceof Date) {
			return DateUtils.format((Date) date, format);
		} else if (date instanceof Calendar) {
			return DateUtils.format((Calendar) date, format);
		} else if (date instanceof Temporal) {
			return Java8DateUtils.format((Temporal) date, format);
		}
		throw new IllegalArgumentException("invalid type. date=" + date.getClass());
	}

	/**
	 * 年の加算を実行します
	 * 
	 * @param date  日付型
	 * @param years 加算する年
	 * @return 年を加算した結果のカレンダー
	 */
	public static Object addYears(final Object date, final int years) {
		if (date == null) {
			return null;
		}
		if (date instanceof java.sql.Date) {
			return DateUtils.addYears((java.sql.Date) date, years);
		} else if (date instanceof Timestamp) {
			return DateUtils.addYears((Timestamp) date, years);
		} else if (date instanceof Date) {
			return DateUtils.addYears((Date) date, years);
		} else if (date instanceof Calendar) {
			return DateUtils.addYears((Calendar) date, years);
		} else if (date instanceof Year) {
			return Java8DateUtils.addYears((Year) date, years);
		} else if (date instanceof Temporal) {
			return Java8DateUtils.addYears((Temporal) date, years);
		}
		throw new IllegalArgumentException("invalid type. date=" + date.getClass());
	}

	/**
	 * 時刻情報の切り捨て
	 * 
	 * @param date カレンダー
	 * @return 時刻情報を切り捨てた日付
	 */
	public static Object truncateTime(Object date) {
		if (date == null) {
			return null;
		}
		if (date instanceof java.sql.Date) {
			return (java.sql.Date) date;
		} else if (date instanceof Timestamp) {
			return DateUtils.truncateTime((Timestamp) date);
		} else if (date instanceof Date) {
			return DateUtils.truncateTime((Date) date);
		} else if (date instanceof Calendar) {
			return DateUtils.truncateTime((Calendar) date);
		} else if (date instanceof LocalDateTime) {
			return Java8DateUtils.truncateTime((LocalDateTime) date);
		} else if (date instanceof OffsetDateTime) {
			return Java8DateUtils.truncateTime((OffsetDateTime) date);
		} else if (date instanceof ZonedDateTime) {
			return Java8DateUtils.truncateTime((ZonedDateTime) date);
		}
		throw new IllegalArgumentException("invalid type. date=" + date.getClass());
	}

	/**
	 * ミリ秒を切り捨てます
	 * 
	 * @param date 日付
	 * @return ミリ秒情報を切り捨てた日付
	 */
	public static Object truncateMilisecond(Object date) {
		if (date == null) {
			return null;
		}
		if (date instanceof java.sql.Date) {
			return (java.sql.Date) date;
		} else if (date instanceof Timestamp) {
			return DateUtils.truncateMilisecond((Timestamp) date);
		} else if (date instanceof Date) {
			return DateUtils.truncateMilisecond((Date) date);
		} else if (date instanceof Calendar) {
			return DateUtils.truncateMilisecond((Calendar) date);
		} else if (date instanceof LocalDateTime) {
			return Java8DateUtils.truncateMilisecond((LocalDateTime) date);
		} else if (date instanceof OffsetDateTime) {
			return Java8DateUtils.truncateMilisecond((OffsetDateTime) date);
		} else if (date instanceof ZonedDateTime) {
			return Java8DateUtils.truncateMilisecond((ZonedDateTime) date);
		}
		throw new IllegalArgumentException("invalid type. date=" + date.getClass());
	}

	/**
	 * 指定された日付を含む年初を取得します
	 * 
	 * @param date 対象の日付
	 * @return 年初
	 */
	public static Object beginningOfYear(Object date) {
		if (date == null) {
			return null;
		}
		if (date instanceof java.sql.Date) {
			return DateUtils.beginningOfYear((java.sql.Date) date);
		} else if (date instanceof java.sql.Timestamp) {
			return DateUtils.beginningOfYear((java.sql.Timestamp) date);
		} else if (date instanceof java.util.Date) {
			return DateUtils.beginningOfYear((java.util.Date) date);
		} else if (date instanceof Calendar) {
			return DateUtils.beginningOfYear((Calendar) date);
		} else if (date instanceof Temporal) {
			return Java8DateUtils.beginningOfYear((Temporal) date);
		}
		throw new IllegalArgumentException("date is not valid. " + date.getClass());
	}

	/**
	 * 指定された日付を含む期初を取得します
	 * 
	 * @param date             対象の日付
	 * @param accountingPeriod 決算月
	 * @return 期初
	 */
	public static Object beginningOfQuarter(Object date, int accountingPeriod) {
		if (date == null) {
			return null;
		}
		if (date instanceof java.sql.Date) {
			return DateUtils.beginningOfQuarter((java.sql.Date) date, accountingPeriod);
		} else if (date instanceof java.sql.Timestamp) {
			return DateUtils.beginningOfQuarter((java.sql.Timestamp) date, accountingPeriod);
		} else if (date instanceof java.util.Date) {
			return DateUtils.beginningOfQuarter((java.util.Date) date, accountingPeriod);
		} else if (date instanceof Calendar) {
			return DateUtils.beginningOfQuarter((Calendar) date, accountingPeriod);
		} else if (date instanceof Temporal) {
			ZonedDateTime zonedDateTime = Converters.getDefault().convertObject(date, ZonedDateTime.class);
			return Java8DateUtils.beginningOfQuarter(zonedDateTime, accountingPeriod);
		}
		throw new IllegalArgumentException("date is not valid. " + date.getClass());
	}

	/**
	 * 指定された日付を含む週の日曜日を取得します
	 * 
	 * @param date 対象の日付
	 * @return 日曜日
	 */
	public static Object sunday(Object date) {
		if (date == null) {
			return null;
		} else if (date instanceof java.sql.Date) {
			return DateUtils.sunday((java.sql.Date) date);
		} else if (date instanceof java.sql.Timestamp) {
			return DateUtils.sunday((java.sql.Timestamp) date);
		} else if (date instanceof java.util.Date) {
			return DateUtils.sunday((java.util.Date) date);
		} else if (date instanceof Calendar) {
			return DateUtils.sunday((Calendar) date);
		} else if (date instanceof Temporal) {
			return Java8DateUtils.sunday((Temporal) date);
		}
		throw new IllegalArgumentException("date is not valid. " + date.getClass());
	}

	/**
	 * 指定された日付を含む週の月曜日を取得します
	 * 
	 * @param date 対象の日付
	 * @return 月曜日
	 */
	public static Object monday(Object date) {
		if (date == null) {
			return null;
		}
		if (date instanceof java.sql.Date) {
			return DateUtils.monday((java.sql.Date) date);
		}
		if (date instanceof java.sql.Timestamp) {
			return DateUtils.monday((java.sql.Timestamp) date);
		}
		if (date instanceof java.util.Date) {
			return DateUtils.monday((java.util.Date) date);
		}
		if (date instanceof Calendar) {
			return DateUtils.monday((Calendar) date);
		}
		if (date instanceof Temporal) {
			return Java8DateUtils.monday((Temporal) date);
		}
		throw new IllegalArgumentException("date is not valid. " + date.getClass());
	}

	private static final ThreadLocal<String> basePath = new ThreadLocal<>();

	private static String encoding = "UTF8";

	public static void setBasePath(String basePath) {
		if (basePath == null) {
			MvelUtils.basePath.remove();
		} else {
			MvelUtils.basePath.set(basePath);
		}
	}

	public static String getBasePath() {
		return basePath.get();
	}

	public static void setDefaultEncoding(String encoding) {
		MvelUtils.encoding = encoding;
	}

	/**
	 * ファイルをテキストとして読み込みます。
	 * 
	 * @param filePath
	 */
	public static String readFileAsText(String filePath) {
		return readFileAsText(filePath, encoding);
	}

	/**
	 * ファイルをバイト配列として読み込みます。
	 * 
	 * @param filePath
	 * @throws IOException
	 * @throws FileNotFoundException
	 */
	public static byte[] readFileAsBytes(String filePath) throws FileNotFoundException, IOException {
		File file;
		final String currentBasePath = getBasePath();
		if (currentBasePath == null) {
			file = new File(filePath);
		} else {
			file = new File(currentBasePath, filePath);
		}
		try (FileInputStream fs = new FileInputStream(file); BufferedInputStream bis = new BufferedInputStream(fs)) {
			byte[] buf = new byte[4096];
			ByteArrayOutputStream bos = new ByteArrayOutputStream();
			int len;
			while ((len = bis.read(buf)) != -1) {
				bos.write(buf, 0, len);
			}
			return bos.toByteArray();
		}
	}

	/**
	 * ファイルをテキストとして読み込みます。
	 * 
	 * @param filePath
	 * @param encoding
	 */
	public static String readFileAsText(String filePath, String encoding) {
		final String currentBasePath = getBasePath();
		if (currentBasePath == null) {
			return FileUtils.readText(filePath, encoding);
		}
		return FileUtils.readText(FileUtils.combinePath(currentBasePath, filePath), encoding);
	}

	/**
	 * Writes a ZIP including empty directories. Replaces an existing output only
	 * after the archive has been completed. Replacement is atomic where supported.
	 * The output archive is excluded when it is located inside the source
	 * directory.
	 */
	public static String writeZip(String filePath, String zipFilePath, String encoding)
			throws URISyntaxException, IOException {
		final Path fromDir;
		final Path zipPath;
		final String currentBasePath = getBasePath();
		if (currentBasePath != null) {
			filePath = FileUtils.combinePath(currentBasePath, filePath);
			zipFilePath = FileUtils.combinePath(currentBasePath, zipFilePath);
			fromDir = Paths.get(filePath);
			zipPath = Paths.get(zipFilePath);
		} else {
			fromDir = Paths.get(filePath);
			zipPath = Paths.get(zipFilePath);
		}
		final String zipRootDirName = fromDir.getFileName().toString();
		final Path output = zipPath.toAbsolutePath().normalize();
		if (Files.exists(output) && Files.isSameFile(fromDir, output)) {
			throw new IOException("ZIP source and output must be different: " + output);
		}
		final Path temporary = Files.createTempFile(output.getParent(), ".sqlapp-zip-", ".zip");
		Map<String, Object> env = new HashMap<>();
		env.put("create", "true");
		if (encoding != null) {
			env.put("encoding", encoding);

		}
		try {
			Files.delete(temporary);
			try (FileSystem fs = FileSystems.newFileSystem(temporary, env)) {
				Files.walkFileTree(fromDir, new SimpleFileVisitor<Path>() {
					@Override
					public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attrs)
							throws IOException {
						Files.createDirectories(fs.getPath(zipRootDirName, fromDir.relativize(directory).toString()));
						return FileVisitResult.CONTINUE;
					}

					@Override
					public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
						final Path absolute = file.toAbsolutePath().normalize();
						if (absolute.equals(output) || absolute.equals(temporary)) {
							return FileVisitResult.CONTINUE;
						}
						Path relative = fromDir.relativize(file);
						Path zipFile = fs.getPath(zipRootDirName, relative.toString());
						Path parent = zipFile.getParent();
						if (parent != null) {
							Files.createDirectories(parent);
						}
						Files.copy(file, zipFile, StandardCopyOption.COPY_ATTRIBUTES);
						return FileVisitResult.CONTINUE;
					}
				});
			}
			try {
				Files.move(temporary, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
		return zipFilePath;
	}

	/**
	 * Random source of the current thread for the next* functions. null means
	 * {@link ThreadLocalRandom}.
	 */
	private static final ThreadLocal<java.util.Random> RANDOM = new ThreadLocal<>();

	/**
	 * Sets the random source that the next* functions of the current thread use,
	 * for example a seeded {@link java.util.Random} to make generated values
	 * reproducible. Restore the returned previous source when done.
	 *
	 * @param random random source, or null for {@link ThreadLocalRandom}
	 * @return the previous random source, or null
	 */
	public static java.util.Random setRandom(final java.util.Random random) {
		final java.util.Random previous = RANDOM.get();
		if (random == null) {
			RANDOM.remove();
		} else {
			RANDOM.set(random);
		}
		return previous;
	}

	private static java.util.Random random() {
		final java.util.Random random = RANDOM.get();
		return random != null ? random : ThreadLocalRandom.current();
	}

	/**
	 * Creates a random (version 4) UUID from the current random source, so that it
	 * is reproducible with {@link #setRandom(java.util.Random)}.
	 *
	 * @return UUID
	 */
	public static java.util.UUID nextUUID() {
		final java.util.Random random = random();
		long most = random.nextLong();
		long least = random.nextLong();
		most = (most & 0xffffffffffff0fffL) | 0x0000000000004000L; // version 4
		least = (least & 0x3fffffffffffffffL) | 0x8000000000000000L; // IETF variant
		return new java.util.UUID(most, least);
	}

	/**
	 * doubleをランダムで生成します
	 * 
	 * @param bound 上限(含まず)
	 * @return 生成した値
	 */
	public static double nextDouble(double bound) {
		return random().nextDouble(bound);
	}

	/**
	 * doubleをランダムで生成します
	 * 
	 * @param origin 開始値
	 * @param bound  上限(含まず)
	 * @return 生成した値
	 */
	public static double nextDouble(double origin, double bound) {
		return random().nextDouble(origin, bound);
	}

	/**
	 * floatをランダムで生成します
	 * 
	 * @param bound 上限(含まず)
	 * @return 生成した値
	 * @throws IllegalArgumentException if the bound is not finite and positive
	 */
	public static float nextFloat(double bound) {
		return nextFloat(0d, bound);
	}

	/**
	 * floatをランダムで生成します
	 * 
	 * @param origin 開始値
	 * @param bound  上限(含まず)
	 * @return 生成した値
	 * @throws IllegalArgumentException if the bounds are not finite and increasing,
	 *                                  or the interval contains no finite float
	 *                                  value
	 */
	public static float nextFloat(double origin, double bound) {
		if (!Double.isFinite(origin) || !Double.isFinite(bound) || origin >= bound) {
			throw new IllegalArgumentException("Float bounds must be finite and origin < bound");
		}
		float minimum = (float) origin;
		if (minimum < origin) {
			minimum = Math.nextUp(minimum);
		}
		float maximum = (float) bound;
		if (maximum >= bound) {
			maximum = Math.nextDown(maximum);
		}
		if (!Float.isFinite(minimum) || !Float.isFinite(maximum) || minimum > maximum) {
			throw new IllegalArgumentException(
					"Interval contains no finite float value: [" + origin + ", " + bound + ")");
		}
		final float value = (float) nextDouble(origin, bound);
		return Math.max(minimum, Math.min(maximum, value));
	}

	/**
	 * intをランダムで生成します
	 * 
	 * @param origin 開始値
	 * @param bound  上限(含まず)
	 * @return 生成した値
	 */
	public static int nextInt(int origin, int bound) {
		return random().nextInt(origin, bound);
	}

	/**
	 * intをランダムで生成します
	 * 
	 * @param bound 上限(含まず)
	 * @return 生成した値
	 */
	public static int nextInt(int bound) {
		return random().nextInt(bound);
	}

	/**
	 * longをランダムで生成します
	 * 
	 * @param origin 開始値
	 * @param bound  上限(含まず)
	 * @return 生成した値
	 */
	public static long nextLong(long origin, long bound) {
		return random().nextLong(origin, bound);
	}

	/**
	 * intをランダムで生成します
	 * 
	 * @param bound 上限(含まず)
	 * @return 生成した値
	 */
	public static long nextLong(int bound) {
		return random().nextLong(bound);
	}

	public static String writeZip(String filePath, String zipFilePath) throws URISyntaxException, IOException {
		return writeZip(filePath, zipFilePath, null);
	}

	/**
	 * ファイルパスからInputStreamを取得します。
	 * 
	 * @param filePath
	 * @throws FileNotFoundException
	 */
	public static InputStream getInputStream(String filePath) throws FileNotFoundException {
		final String currentBasePath = getBasePath();
		if (currentBasePath == null) {
			return new FileInputStream(filePath);
		}
		return new FileInputStream(FileUtils.combinePath(currentBasePath, filePath));
	}

	/**
	 * ファイルパスからReaderを取得します。
	 * 
	 * @param filePath
	 * @param encoding
	 * @throws FileNotFoundException
	 * @throws UnsupportedEncodingException
	 */
	public static Reader getReader(String filePath, String encoding)
			throws FileNotFoundException, UnsupportedEncodingException {
		return new InputStreamReader(getInputStream(filePath), encoding);
	}

	/**
	 * ファイルパスからReaderを取得します。
	 * 
	 * @param filePath
	 * @throws FileNotFoundException
	 * @throws UnsupportedEncodingException
	 */
	public static Reader getReader(String filePath) throws FileNotFoundException, UnsupportedEncodingException {
		return getReader(filePath, encoding);
	}

	private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

	private static final RandomStringGenerator ALPHA_NUMERIC_GENERATOR = new RandomStringGenerator.Builder()
			.withinRange('0', 'z').filteredBy(Character::isLetterOrDigit).usingRandom(bound -> random().nextInt(bound))
			.get();

	private static final RandomStringGenerator ALPHA_GENERATOR = new RandomStringGenerator.Builder()
			.withinRange('A', 'z').filteredBy(Character::isLetterOrDigit).usingRandom(bound -> random().nextInt(bound))
			.get();

	/**
	 * 指定した長さの16進数文字列を取得します
	 * 
	 * @param len 生成する文字列の長さ
	 * @return 生成した文字列
	 */
	public static String nextHex(int len) {
		if (len <= 0) {
			throw new IllegalArgumentException("length must be positive: " + len);
		}
		final java.util.Random random = random();
		final char[] chars = new char[len];
		for (int i = 0; i < len; i++) {
			chars[i] = HEX_DIGITS[random.nextInt(16)];
		}
		return new String(chars);
	}

	/**
	 * 指定した長さのアルファベット数字の文字列を取得します
	 * 
	 * @param len 生成する文字列の長さ
	 * @return 生成した文字列
	 */
	public static String nextAlphaNumeric(int len) {
		return ALPHA_NUMERIC_GENERATOR.generate(len);
	}

	/**
	 * 指定した長さのアルファベットの文字列を取得します
	 * 
	 * @param len 生成する文字列の長さ
	 * @return 生成した文字列
	 */
	public static String nextAlpha(int len) {
		return ALPHA_GENERATOR.generate(len);
	}

}
