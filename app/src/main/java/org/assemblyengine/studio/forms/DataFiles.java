package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Registration;
import org.jspecify.annotations.Nullable;

/// The data files the settings of one design file can name. A form without a source keeps a plain
/// text field for them. Every method is called on the event thread, and every callback comes back
/// on it.
public interface DataFiles {
  /// A file a setting can name.
  ///
  /// @param value what the design writes for it
  /// @param kit the name the kit gives itself, when the engine has read it
  record Listed(String value, Optional<String> kit) {}

  /// What is known about the file a value names.
  ///
  /// @param kit the name the kit gives itself, when the file is a kit that reads
  /// @param problem one line saying what is wrong with the file or the value
  /// @param openable whether there is a file to open
  record State(Optional<String> kit, Optional<String> problem, boolean openable) {}

  /// What the system's file chooser gave: a value to write, or why the file cannot be named.
  sealed interface Browsed {
    record Value(String value) implements Browsed {}

    record Refused(String reason) implements Browsed {}
  }

  /// Lists the files a setting can name. `shown` runs again as kit names are read, each time with
  /// the whole list.
  ///
  /// @param kits whether the setting takes only kits
  void list(boolean kits, Consumer<List<Listed>> shown);

  /// Follows `value`: `shown` runs with its state now and whenever it changes, until the returned
  /// registration is closed. Asking again is how a caller says the disk may have changed.
  Watch watch(String value, boolean kit, Consumer<State> shown);

  /// Why a typed `value` must not be written, in the words Browse refuses a file with, or empty.
  /// Asked as the field is committed, before the engine is asked for the edit.
  Optional<String> refusal(String value, boolean kit);

  /// Opens the file `value` names.
  void open(String value);

  /// Asks for a file of the site with the system's chooser, or empty when the chooser is closed.
  Optional<Browsed> browse(@Nullable Component parent, boolean kit);

  /// One followed value.
  interface Watch extends Registration {
    /// Reads the file again.
    void refresh();
  }
}
