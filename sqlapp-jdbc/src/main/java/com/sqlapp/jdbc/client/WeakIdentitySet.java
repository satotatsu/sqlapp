/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.jdbc.client;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Set;

/** Remembers object instances for as long as something else references them. */
final class WeakIdentitySet {

	private final Set<Entry> entries = new HashSet<>();
	private final ReferenceQueue<Object> collected = new ReferenceQueue<>();

	void add(final Object instance) {
		for (Reference<?> entry = collected.poll(); entry != null; entry = collected.poll()) {
			entries.remove(entry);
		}
		entries.add(new Entry(instance, collected));
	}

	boolean contains(final Object instance) {
		return entries.contains(new Entry(instance, null));
	}

	private static final class Entry extends WeakReference<Object> {
		private final int hash;

		Entry(final Object instance, final ReferenceQueue<Object> queue) {
			super(instance, queue);
			this.hash = System.identityHashCode(instance);
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(final Object other) {
			return this == other || other instanceof final Entry entry && get() != null && get() == entry.get();
		}
	}
}
