/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-command.
 */
package com.sqlapp.data.db.command.migration.model;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Modifier;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipFile;

import com.sqlapp.data.schemas.migration.MigrationTreeStep;

/**
 * Loads the Java work classes of tree steps. Classes on {@code stepClasspath}
 * are loaded by a child class loader of sqlapp's own, so the work and sqlapp
 * share the sqlapp types; an entry that contains sqlapp classes is rejected.
 * Classes are loaded without initialization; an instance is created only when a
 * run builds the step. The digest covers the step class path only: logic on
 * sqlapp's own class path is described by the step's version.
 */
public final class MigrationStepClasses implements AutoCloseable {

	private final List<File> classpath;
	private final ClassLoader loader;
	private final URLClassLoader owned;
	private final String digest;

	/**
	 * @param classpath step class path entries (directories or jar files), in
	 *                  order; empty to use sqlapp's own class path only
	 */
	public MigrationStepClasses(final List<File> classpath) {
		this.classpath = classpath == null ? List.of() : List.copyOf(classpath);
		final ClassLoader parent = MigrationStepClasses.class.getClassLoader();
		if (this.classpath.isEmpty()) {
			this.loader = parent;
			this.owned = null;
			this.digest = null;
			return;
		}
		final List<URL> urls = new ArrayList<>();
		final MessageDigest sha256 = sha256();
		for (final File entry : this.classpath) {
			if (entry == null || !entry.exists()) {
				throw new IllegalArgumentException(
						"stepClasspath entry does not exist: " + (entry == null ? null : entry.getAbsolutePath()));
			}
			try {
				urls.add(entry.toURI().toURL());
			} catch (MalformedURLException e) {
				throw new IllegalArgumentException("Invalid stepClasspath entry: " + entry.getAbsolutePath(), e);
			}
			sha256.update(("entry\n").getBytes(StandardCharsets.UTF_8));
			try {
				if (entry.isDirectory()) {
					digestDirectory(entry.toPath(), sha256);
				} else {
					digestJar(entry, sha256);
				}
			} catch (IOException e) {
				throw new UncheckedIOException("Failed to read stepClasspath entry: " + entry.getAbsolutePath(), e);
			}
		}
		this.digest = "sha256:" + HexFormat.of().formatHex(sha256.digest());
		this.owned = new URLClassLoader("sqlapp-steps", urls.toArray(URL[]::new), parent);
		this.loader = owned;
	}

	/**
	 * Digest of the step class path, or null without one. Any change of the class
	 * path changes it.
	 */
	public String digest() {
		return digest;
	}

	/**
	 * Loads and checks a work class without initializing it: it must implement
	 * {@link MigrationTreeStep.Work}, be a public concrete class and have a public
	 * no-argument constructor.
	 *
	 * @param step      step name, for messages
	 * @param className binary class name
	 */
	public Class<? extends MigrationTreeStep.Work> load(final String step, final String className) {
		if (className == null || className.isBlank()) {
			throw new IllegalArgumentException("Step " + step + " needs class: the Java class of its work.");
		}
		final Class<?> type;
		try {
			type = Class.forName(className.trim(), false, loader);
		} catch (ClassNotFoundException | LinkageError e) {
			throw new IllegalArgumentException("Step " + step + ": class " + className + " is not found on "
					+ (owned == null ? "sqlapp's class path; set stepClasspath" : "stepClasspath") + ".", e);
		}
		if (!MigrationTreeStep.Work.class.isAssignableFrom(type)) {
			throw new IllegalArgumentException(
					"Step " + step + ": class " + className + " does not implement MigrationTreeStep.Work.");
		}
		if (type.isInterface() || Modifier.isAbstract(type.getModifiers()) || !Modifier.isPublic(type.getModifiers())
				|| type.getEnclosingClass() != null && !Modifier.isStatic(type.getModifiers())) {
			throw new IllegalArgumentException("Step " + step + ": class " + className
					+ " must be a public, concrete, top-level or static nested class.");
		}
		try {
			type.getConstructor();
		} catch (NoSuchMethodException e) {
			throw new IllegalArgumentException(
					"Step " + step + ": class " + className + " needs a public no-argument constructor.", e);
		}
		return type.asSubclass(MigrationTreeStep.Work.class);
	}

	/**
	 * Work that creates the instance when the run builds the step, so loading and
	 * review never run the class's initializers or constructor.
	 */
	public MigrationTreeStep.Work work(final String step, final Class<? extends MigrationTreeStep.Work> type) {
		return (session, context) -> {
			final MigrationTreeStep.Work work;
			try {
				work = type.getConstructor().newInstance();
			} catch (ReflectiveOperationException e) {
				final Throwable cause = e instanceof java.lang.reflect.InvocationTargetException target
						&& target.getCause() != null ? target.getCause() : e;
				throw new IllegalStateException(
						"Step " + step + ": class " + type.getName() + " cannot be created: " + cause, cause);
			}
			work.run(session, context);
		};
	}

	@Override
	public void close() {
		if (owned != null) {
			try {
				owned.close();
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
	}

	private static void digestDirectory(final Path root, final MessageDigest sha256) throws IOException {
		if (Files.isDirectory(root.resolve("com/sqlapp"))) {
			throw new IllegalArgumentException("stepClasspath entry contains sqlapp classes (com/sqlapp/): " + root
					+ ". Put only the step classes and their libraries on stepClasspath.");
		}
		final List<Path> files;
		try (var walk = Files.walk(root)) {
			files = walk.filter(Files::isRegularFile).sorted((a, b) -> relative(root, a).compareTo(relative(root, b)))
					.toList();
		}
		for (final Path file : files) {
			sha256.update((relative(root, file) + "\n").getBytes(StandardCharsets.UTF_8));
			sha256.update(Files.readAllBytes(file));
		}
	}

	private static void digestJar(final File jar, final MessageDigest sha256) throws IOException {
		try (ZipFile zip = new ZipFile(jar)) {
			if (zip.stream().anyMatch(entry -> entry.getName().startsWith("com/sqlapp/"))) {
				throw new IllegalArgumentException("stepClasspath entry contains sqlapp classes (com/sqlapp/): "
						+ jar.getAbsolutePath() + ". Put only the step classes and their libraries on stepClasspath.");
			}
		}
		sha256.update((jar.getName() + "\n").getBytes(StandardCharsets.UTF_8));
		try (InputStream in = Files.newInputStream(jar.toPath())) {
			final byte[] buffer = new byte[8192];
			int read;
			while ((read = in.read(buffer)) >= 0) {
				sha256.update(buffer, 0, read);
			}
		}
	}

	private static String relative(final Path root, final Path file) {
		return root.relativize(file).toString().replace('\\', '/');
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
