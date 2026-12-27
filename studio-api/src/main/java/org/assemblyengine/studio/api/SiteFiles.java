package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Optional;

/// Read access to local site files and recorded receipts. Obtain this service on the EDT and run
/// reads through [StudioContext#background()]. Paths use forward slashes, are relative to the site,
/// and cannot contain parent segments. Studio confines symlink traversal to the site.
///
/// A module can read only its own solver store under `data/stores`. Links to or from a store and
/// directories nested below its element directories are not readable. Permission denied on the
/// module's store is reported as [java.io.IOException] with a site-relative path. An absent store
/// entry is reported as [java.nio.file.NoSuchFileException]. Component artifacts, worker job
/// directories and legacy stores are private.
public interface SiteFiles {
  /// Lists one directory on a background thread. Entries outside the read boundary are omitted.
  ///
  /// Listing a regular file that this method returned fails with
  /// [java.nio.file.NotDirectoryException], so a module may ask this way whether such an entry is a
  /// directory. Before 2.2.1 that could close a file another thread had open (JDK-8392711). A
  /// module that asks declares 2.2.1 or later. A path outside the read boundary fails with
  /// [IllegalArgumentException], whatever it is.
  ///
  /// @param directory the site-relative directory, or `.` for the site root
  /// @return an immutable list of visible immediate children, sorted by their site-relative paths
  /// @throws Exception if the directory cannot be listed
  List<String> list(String directory) throws Exception;

  /// Reads a regular file from disk as UTF-8 on a background thread. For open design buffers use
  /// [#readDesignText(String)].
  ///
  /// @param file the site-relative file to read
  /// @return the complete decoded text
  /// @throws Exception if the file is unavailable, unreadable or contains invalid UTF-8
  String readText(String file) throws Exception;

  /// Reads a regular file from disk on a background thread. Use [Jobs.OwnedJob#proposedData()] to
  /// read an undecided solver result.
  ///
  /// @param file the site-relative file to read
  /// @param maxBytes the inclusive size limit, with zero allowing only an empty file
  /// @return the entire file as a new byte array
  /// @throws IllegalArgumentException if the limit is negative for a readable file
  /// @throws Exception if the file is inaccessible, exceeds the limit or changes size during the
  ///   read
  byte[] readBytes(String file, int maxBytes) throws Exception;

  /// Reads effective design text on a background thread. Studio uses the open editor buffer,
  /// including unsaved text, when available. Otherwise it reads UTF-8 from disk.
  ///
  /// @param file the site-relative `.ae` design file
  /// @return the complete effective text at the time of the read
  /// @throws Exception if the path is refused or the effective text cannot be read
  String readDesignText(String file) throws Exception;

  /// Reads the same effective design text as [#readDesignText(String)] on a background thread. An
  /// open buffer that exceeds the limit is refused even if the disk file would fit.
  ///
  /// @param file the site-relative `.ae` design file
  /// @param maxChars the inclusive limit in UTF-16 code units, with zero allowing empty text
  /// @return the complete effective text within the limit
  /// @throws IllegalArgumentException if the limit is negative
  /// @throws Exception if the text exceeds the limit, the path is refused or the read fails.
  ///   Exceeding the limit is reported as [java.io.IOException].
  String readDesignText(String file, int maxChars) throws Exception;

  /// Checks this module's former store location on a background thread. A link at the component
  /// entry counts as present and is left unresolved.
  ///
  /// @return whether the former `.ae/stores` entry exists
  /// @throws Exception if Studio cannot open the site for inspection
  default boolean legacyStorePresent() throws Exception {
    return false;
  }

  /// From an explicit user action on the EDT, asks Studio to reveal this module's old store in the
  /// file manager. Studio opens the containing directory if the entry is a symbolic link.
  default void showLegacyStore() {}

  /// Subscribes to effective design changes. Read the files you need separately in the background.
  /// Notifications can coalesce or arrive for unchanged text.
  ///
  /// @param listener the EDT callback that signals that cached design text may be out of date
  /// @return a registration that removes this subscription
  Registration listenDesignChanges(Runnable listener);

  /// Checks verified local receipts on a background thread. The answer describes recorded history.
  /// A partial application counts only if the recorded changes include this element. An unfinished
  /// application or rollback can make the answer unknown.
  ///
  /// @param element the exact element name to match in the recorded plan changes
  /// @return the newest application that recorded a change to the element and has no verified
  ///   rollback, [NotApplied] if the records establish there is none, or [Unknown] if the available
  ///   records cannot establish an answer
  AppliedReceipt appliedReceipt(String element);

  /// Requests receipt navigation in Studio from an explicit user action on the EDT.
  ///
  /// @param receiptId an ID from the site's receipt records, such as [Applied#receiptId()]
  /// @return whether Studio accepted the navigation request for that receipt
  boolean openReceipt(String receiptId);

  /// The result of looking up a recorded application for an element.
  sealed interface AppliedReceipt permits Applied, NotApplied, Unknown {}

  /// A verified local receipt for a recorded application that changed the element.
  ///
  /// @param receiptId the ID to pass to [#openReceipt(String)] from a user action
  /// @param rollbackCommand the exact command to display for the site's working directory. Empty if
  ///   Studio cannot construct it for the recorded server.
  record Applied(String receiptId, Optional<String> rollbackCommand) implements AppliedReceipt {}

  /// The verified records show no outstanding application that changed this element.
  record NotApplied() implements AppliedReceipt {}

  /// The records are absent, incomplete or unverifiable, so the answer is unknown.
  record Unknown() implements AppliedReceipt {}
}
