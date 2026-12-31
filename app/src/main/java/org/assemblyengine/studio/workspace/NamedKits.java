package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.kits.EngineKits;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// The two commands an extension runs on a kit it names as a design does: open it, and add a
/// section to it. Studio's chooser and these list the same files, so an extension opens no file the
/// builder couldn't choose. Used on the event thread.
final class NamedKits {
  static final String OPEN = "kit.open";
  private static final String UNLISTED = "Studio couldn’t list this site’s kit files.";

  private final KitCommands.Window window;
  private final KitCommands commands;

  NamedKits(KitCommands.Window window, KitCommands commands) {
    this.window = window;
    this.commands = commands;
  }

  /// Why `command` can't run on `kit`, or null when nothing known without searching the site stops
  /// it. An extension asks on the event thread, where the site's files are not listed.
  @Nullable String reason(String command, String kit) {
    var stopped = commands.openReason();
    if (stopped != null) return stopped;
    if (!kit.endsWith(".aekit")) return kit + " isn’t a kit. Kits are .aekit files.";
    var file = at(kit);
    if (file.isEmpty()) return missing(kit);
    return command.equals(OPEN) ? null : sectionReason(file.get());
  }

  /// Runs `command` on `kit`, or says in the status line why it can't.
  void run(String command, String kit) {
    // A kit command's dialog that is up is answered first, as with the other kit commands.
    if (commands.raiseOpenDialog()) return;
    var refused = reason(command, kit);
    if (refused != null) {
      window.say(refused);
      return;
    }
    var scope = window.scope();
    window.read(() -> find(scope, kit), found -> open(command, kit, found));
  }

  /// The kit that the chooser lists under the name `kit`, or why there is none.
  private record Found(@Nullable Path file, boolean unlisted) {}

  private static Found find(SiteScope scope, String kit) {
    try {
      return new Found(KitFiles.named(scope, kit).map(KitFiles.Entry::file).orElse(null), false);
    } catch (IOException | RuntimeException failure) {
      return new Found(null, true);
    }
  }

  private void open(String command, String kit, Found found) {
    // The site may have closed, or the file gone, since it was asked for.
    if (commands.openReason() != null) return;
    if (found.file() == null) {
      window.say(found.unlisted() ? UNLISTED : missing(kit));
      return;
    }
    var opened = window.openKit(found.file());
    if (!command.equals(OPEN)) opened.thenAccept(target -> target.ifPresent(commands::newSection));
  }

  /// The file `kit` names, relative to the site, when one is there.
  private Optional<Path> at(String kit) {
    var root = window.root();
    try {
      return KitFiles.at(window.scope(), kit)
          .filter(file -> Files.isRegularFile(root.resolve(file)));
    } catch (InvalidPathException unusable) {
      return Optional.empty();
    }
  }

  /// Why the kit at `file` can't be given a section, from what is known before it opens.
  private @Nullable String sectionReason(Path file) {
    var kits = window.kits();
    var open = kits == null ? Optional.<KitPanes.Target>empty() : kits.at(file);
    // An open kit says what New section of its own pane says.
    if (open.isPresent()) return commands.reason(KitCommands.NEW_SECTION, open);
    var root = window.root();
    try {
      var locked = LibraryStore.readOnlyReason(root.toRealPath(), root.resolve(file).toRealPath());
      return locked != null ? locked : EngineKits.unready(window.language().state());
    } catch (IOException gone) {
      return "Studio couldn’t read " + file.toString().replace('\\', '/') + ".";
    }
  }

  private static String missing(String kit) {
    return "There’s no kit " + kit + " in this site.";
  }
}
