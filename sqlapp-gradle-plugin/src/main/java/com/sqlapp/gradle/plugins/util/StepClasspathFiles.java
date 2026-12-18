/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.gradle.plugins.util;

import java.io.File;
import java.util.List;

import org.gradle.api.file.FileCollection;

/**
 * The entries of a task's {@code stepClasspath} that the command reads. A
 * source set output such as {@code sourceSets.transform.output} also lists
 * directories that its build has not created, for example
 * {@code build/resources/transform} without resources or the classes directory
 * of another JVM language. Like Gradle's own class paths, such an entry holds no
 * classes, so it is left out instead of failing the run. Entries that exist keep
 * their order.
 */
public final class StepClasspathFiles {

	private StepClasspathFiles() {
	}

	/**
	 * @param classpath the task's step class path
	 * @return the existing entries, in order
	 */
	public static List<File> existing(final FileCollection classpath) {
		return classpath.getFiles().stream().filter(File::exists).toList();
	}
}
