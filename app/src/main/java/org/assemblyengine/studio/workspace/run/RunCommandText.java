package org.assemblyengine.studio.workspace.run;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.ui.DisplayPath;
import org.jspecify.annotations.Nullable;

/// The command of a run as the Run pane shows it.
///
/// The `Executable:` and `Working directory:` lines that
/// [org.assemblyengine.studio.cli.Invocation#preview] writes show a path under the home folder with
/// that folder as `~`, so a site path fits on a line and the account name stays off screen. Nothing
/// else changes: the arguments and environment are shown exactly, and the run keeps the exact text,
/// which is what Copy command copies. A selection of the shown text copies as the exact text it
/// stands for, through [Shown#exact].
final class RunCommandText {
  private static final String[] PATH_LABELS = {"Executable: \"", "Working directory: \""};

  private RunCommandText() {}

  /// The shown text, and the offsets in it of each `~` that stands for the home folder. The offsets
  /// are sorted, and each one is a single `~` character in [#text].
  record Shown(String text, String home, List<Integer> tildes) {
    Shown {
      tildes = List.copyOf(tildes);
    }

    /// The exact text that the shown characters from `start` to `end` stand for: the same
    /// characters, with each shortening `~` inside the range given back as the home folder.
    String exact(int start, int end) {
      var exact = new StringBuilder();
      int from = start;
      for (int at : tildes) {
        if (at < start || at >= end) continue;
        exact.append(text, from, at).append(home);
        from = at + 1;
      }
      return exact.append(text, from, end).toString();
    }
  }

  static String forDisplay(String command, Path home) {
    return shown(command, home).text();
  }

  static Shown shown(String command) {
    return shown(command, DisplayPath.home());
  }

  static Shown shown(String command, Path home) {
    var base = home.toString();
    if (command == null || command.isEmpty()) return new Shown(command, base, List.of());
    // The preview quotes each character on its own, so a quoted path starts with the quoted home
    // folder. A home folder that quoting would change is left alone rather than unquoted here.
    if (home.getNameCount() == 0 || !quotesAsItself(base)) {
      return new Shown(command, base, List.of());
    }
    var shown = new StringBuilder();
    var tildes = new ArrayList<Integer>();
    var lines = command.split("\n", -1);
    for (int i = 0; i < lines.length; i++) {
      if (i > 0) shown.append('\n');
      var line = lines[i];
      var label = shortenedLabel(line, base);
      if (label == null) {
        shown.append(line);
        continue;
      }
      shown.append(label);
      tildes.add(shown.length());
      shown.append('~').append(line, label.length() + base.length(), line.length());
    }
    return new Shown(shown.toString(), base, tildes);
  }

  /// The label of a path line whose path is the home folder or under it, or null.
  private static @Nullable String shortenedLabel(String line, String home) {
    for (var label : PATH_LABELS) {
      if (!line.startsWith(label)) continue;
      var value = line.substring(label.length());
      if (value.equals(home + "\"") || value.startsWith(home + File.separator)) return label;
    }
    return null;
  }

  private static boolean quotesAsItself(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '\\' || c == '"' || Character.isISOControl(c)) return false;
    }
    return true;
  }
}
