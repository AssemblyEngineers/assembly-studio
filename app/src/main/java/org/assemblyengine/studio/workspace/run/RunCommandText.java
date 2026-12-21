package org.assemblyengine.studio.workspace.run;

import java.io.File;
import java.nio.file.Path;
import org.assemblyengine.studio.ui.DisplayPath;

/// The command of a run as the Run pane shows it.
///
/// The `Executable:` and `Working directory:` lines that
/// [org.assemblyengine.studio.cli.Invocation#preview] writes show a path under the home folder with
/// that folder as `~`, so a site path fits on a line and the account name stays off screen. Nothing
/// else changes: the arguments and environment are shown exactly, and the run keeps the exact text,
/// which is what Copy command copies.
final class RunCommandText {
  private static final String[] PATH_LABELS = {"Executable: \"", "Working directory: \""};

  private RunCommandText() {}

  static String forDisplay(String command) {
    return forDisplay(command, DisplayPath.home());
  }

  static String forDisplay(String command, Path home) {
    if (command == null || command.isEmpty()) return command;
    var base = home.toString();
    // The preview quotes each character on its own, so a quoted path starts with the quoted home
    // folder. A home folder that quoting would change is left alone rather than unquoted here.
    if (home.getNameCount() == 0 || !quotesAsItself(base)) return command;
    var lines = command.split("\n", -1);
    for (int i = 0; i < lines.length; i++) lines[i] = shortened(lines[i], base);
    return String.join("\n", lines);
  }

  private static String shortened(String line, String home) {
    for (var label : PATH_LABELS) {
      if (!line.startsWith(label)) continue;
      var value = line.substring(label.length());
      if (value.equals(home + "\"")) return label + "~\"";
      if (value.startsWith(home + File.separator)) {
        return label + "~" + value.substring(home.length());
      }
    }
    return line;
  }

  private static boolean quotesAsItself(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '\\' || c == '"' || Character.isISOControl(c)) return false;
    }
    return true;
  }
}
