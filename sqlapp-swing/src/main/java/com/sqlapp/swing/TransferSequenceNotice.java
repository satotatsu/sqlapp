/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.swing;

import java.util.List;
import com.sqlapp.data.db.command.migration.transfer.TransferSequence;

/** Summary guidance for sequences that planned column DEFAULTs use. */
final class TransferSequenceNotice {
	private TransferSequenceNotice() {
	}

	static void append(StringBuilder text, List<TransferSequence> sequences) {
		if (sequences.isEmpty())
			return;
		final long created = sequences.stream().filter(s -> s.action() == TransferSequence.Action.CREATE).count();
		text.append("\nSequences used by column DEFAULTs: ").append(created).append(" to create, ")
				.append(sequences.size() - created).append(" existing. ")
				.append("Created sequences start at the source's next value; after the copy every listed sequence is raised past the copied keys. See Sequences.\n");
	}
}
