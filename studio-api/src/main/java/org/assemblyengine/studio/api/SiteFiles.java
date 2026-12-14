package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Optional;

/// Read-only site content. Paths are slash-separated, site-relative and confined by the host,
/// including symlinks. No writable handle or server settings are exposed. Read operations may block
/// and must run through the context's background service.
///
/// A module can read only its own solver store under `data/stores`. Links to or from a store and
/// directories nested below its element directories are not readable. Permission denied on the
/// module's store is reported as [java.io.IOException] with a site-relative path. An absent store
/// entry is reported as [java.nio.file.NoSuchFileException].
public interface SiteFiles {
  List<String> list(String directory) throws Exception;

  String readText(String file) throws Exception;

  /// Reads the entire file on a background thread. Refuses files larger than maxBytes (negative
  /// limits are invalid), paths outside the site, component artifacts, job directories and other
  /// components' stores. Never truncates. For an undecided job use [Jobs.OwnedJob#proposedData].
  byte[] readBytes(String file, int maxBytes) throws Exception;

  /// Reads a site-relative `.ae` file on a background thread. Returns the current editor text,
  /// including unsaved edits, if the file is open in Studio. Otherwise reads the file on disk.
  String readDesignText(String file) throws Exception;

  /// Reads the same effective design text as [#readDesignText(String)] on a background thread,
  /// counting UTF-16 code units. The limit is inclusive, including zero for an empty file. Refuses
  /// a negative limit with [IllegalArgumentException] and text above the limit with
  /// [java.io.IOException]. Never truncates or substitutes disk text for an oversized buffer.
  String readDesignText(String file, int maxChars) throws Exception;

  /// Background only. Whether this module's old `.ae/stores` entry is still present. No legacy
  /// contents are exposed; a legacy link is neither resolved nor followed.
  default boolean legacyStorePresent() throws Exception {
    return false;
  }

  /// EDT, from an explicit user action only. Opens this module's legacy store in the file manager.
  /// This never moves or changes files.
  default void showLegacyStore() {}

  /// Registers an EDT invalidation callback. Effective design text may have changed; reread the
  /// files you need in the background. Notifications can coalesce or arrive for unchanged text.
  Registration listenDesignChanges(Runnable listener);

  /// Background only. Reads the verified receipt records for the site. Returns the newest unrolled
  /// application whose plan changed this element, or [Unknown] if the records are missing or cannot
  /// establish an answer. This is recorded history, not a check of the live world.
  AppliedReceipt appliedReceipt(String element);

  /// EDT, from an explicit user action only. Opens the receipt in Studio's receipt view. Returns
  /// false if Studio cannot select that receipt. Does not run a command or change the world.
  boolean openReceipt(String receiptId);

  sealed interface AppliedReceipt permits Applied, NotApplied, Unknown {}

  /// The recorded apply and, when available, Studio's exact rollback command for the site working
  /// directory. Display it only; offer to open the receipt if it is absent.
  record Applied(String receiptId, Optional<String> rollbackCommand) implements AppliedReceipt {}

  record NotApplied() implements AppliedReceipt {}

  record Unknown() implements AppliedReceipt {}
}
