package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.documents.NewDesignFile;
import org.assemblyengine.studio.documents.NewKitFile;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.kits.EngineKits;
import org.assemblyengine.studio.kits.Kit;
import org.assemblyengine.studio.kits.KitChanges;
import org.assemblyengine.studio.kits.KitDocument;
import org.assemblyengine.studio.kits.KitUses;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// The commands that make a kit and change its sections and roles: New kit, New section, Duplicate,
/// Rename and Delete section, and Add role. Each asks in a dialog. A change to a kit is one step of
/// its text's history, saved and undone as painting is, and a new kit is a new file.
///
/// The section and role commands act on the kit whose pane holds the keys, or else the one on
/// screen. A button in a kit's own pane acts on that kit. Used on the event thread.
final class KitCommands {
  static final String NEW = "kit.new";
  static final String NEW_SECTION = "kit.new-section";
  static final String DUPLICATE = "kit.duplicate-section";
  static final String RENAME = "kit.rename-section";
  static final String DELETE = "kit.delete-section";
  static final String ADD_ROLE = "kit.add-role";

  private static final String NO_KIT = "Open a kit first.";
  private static final String NO_SECTION = "Open a kit’s grid first.";
  private static final String DEMO = "Open a site of your own to paint kits.";
  private static final String READING = "The engine is still reading the kit.";
  private static final String CALLED_OFF = "Nothing was created.";
  // As much as a kit the grid opens may hold.
  private static final int MAX_BYTES = 1 << 20;

  /// What the commands need of the window.
  interface Window {
    /// The site's folder.
    SiteScope scope();

    default Path root() {
      return scope().root();
    }

    boolean demo();

    LanguageServer language();

    /// The open kit panes, or null while the window has opened none.
    @Nullable KitPanes kits();

    /// Why no file can be created now, or null when one can.
    @Nullable String creationUnavailableReason();

    /// The site's design files, as paths relative to its folder.
    List<Path> designFiles();

    /// The text of the open tab of a file, or empty when none has it.
    Optional<String> openText(Path file);

    /// Runs `work` off the event thread, then gives its result to `done` on the event thread.
    <T> void read(Supplier<T> work, Consumer<T> done);

    /// Runs `work`, which writes, off the event thread with the site's other file operations, then
    /// gives its result to `done` on the event thread. Closing and quitting wait for it.
    <T> void write(Supplier<T> work, Consumer<T> done);

    /// The site's block list, or null while it has none.
    @Nullable Path blockList();

    /// Shows a dialog under `title` and returns when it closes.
    void show(String title, DialogScaffold dialog);

    /// A line for the status bar.
    void say(String message);

    /// Tells every reader of the site's files that Studio wrote `file`, and lists it.
    void created(Path file);

    /// Opens the kit at `file` in its pane, with the keys on it. Completes with the kit once its
    /// pane is up, or with empty when none comes up, which the status line then says.
    CompletableFuture<Optional<KitPanes.Target>> openKit(Path file);
  }

  private final Window window;
  private @Nullable DialogScaffold open;
  private boolean closed;

  KitCommands(Window window) {
    this.window = window;
  }

  void bind(CommandBindings commands) {
    commands.bind(NEW, this::newKit, this::newKitReason);
    for (var command : List.of(NEW_SECTION, DUPLICATE, RENAME, DELETE, ADD_ROLE))
      commands.bind(command, () -> run(command, target()), () -> reason(command, target()));
  }

  /// Whether `command` changes one kit's sections or roles, and so is asked about that kit.
  static boolean changesAKit(String command) {
    return List.of(NEW_SECTION, DUPLICATE, RENAME, DELETE, ADD_ROLE).contains(command);
  }

  /// Runs a command that changes a kit on `target`, or says why it can't.
  void run(String command, Optional<KitPanes.Target> target) {
    var asked = asked(command, target);
    if (asked == null) return;
    switch (command) {
      case NEW_SECTION -> newSection(asked);
      case DUPLICATE -> duplicate(asked);
      case RENAME -> rename(asked);
      case DELETE -> delete(asked);
      case ADD_ROLE -> addRole(asked);
      default -> throw new IllegalArgumentException("Not a command on a kit: " + command);
    }
  }

  /// Asks for a section of the kit of `target`, whatever else is on screen, once the engine has
  /// read it. A kit that was just opened has not been read yet.
  void newSection(KitPanes.Target target) {
    var text = target.text();
    var done = new boolean[1];
    var listening = new Runnable[] {() -> {}};
    Runnable ask =
        () -> {
          // A kit the engine can't be asked about is refused with that reason.
          var waiting = text.reading() == null && text.failure() == null && text.unready() == null;
          if (done[0] || waiting) return;
          done[0] = true;
          listening[0].run();
          if (text.failure() != null) window.say(text.failure());
          else run(NEW_SECTION, Optional.of(target));
        };
    listening[0] = text.onChange(ask);
    ask.run();
    if (done[0]) listening[0].run();
  }

  /// Opens New kit with the kit at `source`, relative to the site, chosen to copy.
  void copy(Path source) {
    newKit(source);
  }

  void close() {
    closed = true;
    if (open != null) open.dismiss();
    open = null;
  }

  /// Why no kit can be opened by name now, or null when one can, as Studio's Open kit says.
  @Nullable String openReason() {
    if (closed) return "This site is closed.";
    return window.demo() ? DEMO : null;
  }

  @Nullable String newKitReason() {
    var stopped = openReason();
    if (stopped != null) return stopped;
    var busy = window.creationUnavailableReason();
    // The engine reads a new kit before Studio writes it.
    return busy != null ? busy : EngineKits.unready(window.language().state());
  }

  /// Why `command` can't change the sections or roles of `chosen` now, or null when it can.
  @Nullable String reason(String command, Optional<KitPanes.Target> chosen) {
    var stopped = openReason();
    if (stopped != null) return stopped;
    var target = chosen.orElse(null);
    if (target == null) return NO_KIT;
    if (target.readOnly() != null) return target.readOnly();
    var locked = target.text().locked();
    if (locked != null) return locked;
    var reading = target.text().reading();
    return switch (reading) {
      case EngineKits.Grids grids -> {
        if (!needsSection(command)) yield null;
        if (grids.kit().sections().isEmpty()) yield "This kit has no sections yet.";
        yield target.view().selectedSection().isPresent() ? null : NO_SECTION;
      }
      case EngineKits.Findings findings -> "Fix the kit’s findings first.";
      case EngineKits.TooLarge large -> large.reason();
      case null -> READING;
    };
  }

  private Optional<KitPanes.Target> target() {
    var kits = window.kits();
    return kits == null ? Optional.empty() : kits.target();
  }

  private static boolean needsSection(String command) {
    return !command.equals(NEW_SECTION) && !command.equals(ADD_ROLE);
  }

  /// The kit a command acts on and what it reads as, or null with the reason said.
  private @Nullable Asked asked(String command, Optional<KitPanes.Target> chosen) {
    if (raiseOpenDialog()) return null;
    var reason = reason(command, chosen);
    if (reason != null) {
      window.say(reason);
      return null;
    }
    var target = chosen.orElseThrow();
    // A command with no reason against it has a kit that reads.
    var grids = (EngineKits.Grids) requireNonNull(target.text().reading());
    var name = needsSection(command) ? target.view().selectedSection().orElseThrow() : null;
    return new Asked(target, grids, name);
  }

  private record Asked(KitPanes.Target target, EngineKits.Grids grids, @Nullable String section) {
    /// Set for every command that needs a section, which are the ones that ask for it.
    @Override
    public String section() {
      return requireNonNull(section);
    }

    Set<String> sections() {
      return grids.kit().sections().stream().map(Kit.Section::name).collect(Collectors.toSet());
    }

    /// The section the command acts on.
    Kit.Section chosen() {
      return grids.kit().sections().stream()
          .filter(each -> each.name().equals(section))
          .findFirst()
          .orElseThrow();
    }

    Set<String> paints() {
      return grids.kit().fills().stream().map(Kit.Fill::id).collect(Collectors.toSet());
    }

    String file() {
      return String.valueOf(target.file().getFileName());
    }

    KitForm.Change change(String step, Function<KitDocument.InText, KitDocument.Rewrite> plan) {
      return wanted -> target.text().change(step, wanted, plan);
    }
  }

  private void newSection(Asked asked) {
    var names = asked.sections();
    var added = new String[1];
    var form =
        KitDialogs.newSection(
            asked.file(),
            names,
            section -> {
              added[0] = section.name();
              return asked.change(
                  "New section",
                  KitChanges.newSection(
                      section.name(),
                      section.width(),
                      section.height(),
                      section.at(),
                      section.bay()));
            },
            () -> {
              window.say("Added section " + added[0] + ".");
              select(asked, added[0]);
            });
    show("New section", form);
  }

  private void duplicate(Asked asked) {
    var section = asked.chosen();
    var at = asked.grids().details().spots().get(asked.grids().kit().sections().indexOf(section));
    var copy = new String[1];
    var form =
        KitDialogs.duplicate(
            asked.file(),
            section,
            at,
            asked.sections(),
            wanted -> {
              copy[0] = wanted.name();
              return asked.change(
                  "Duplicate section",
                  KitChanges.duplicateSection(
                      asked.section(), wanted.name(), wanted.width(), wanted.height()));
            },
            () -> {
              window.say("Copied " + asked.section() + " as " + copy[0] + ".");
              select(asked, copy[0]);
            });
    show("Duplicate section", form);
  }

  private void rename(Asked asked) {
    var section = asked.section();
    var uses =
        new KitUsesPanel(
            section,
            "Renaming changes the kit only. Design files that name "
                + section
                + " keep the old name.");
    var renamed = new String[1];
    var form =
        KitDialogs.rename(
            asked.file(),
            section,
            asked.sections(),
            uses,
            name -> {
              renamed[0] = name;
              return asked.change("Rename section", KitChanges.renameSection(section, name));
            },
            () -> {
              window.say("Renamed " + section + " to " + renamed[0] + ".");
              select(asked, renamed[0]);
            });
    findUses(asked, uses);
    show("Rename section", form);
  }

  private void delete(Asked asked) {
    var section = asked.section();
    var uses =
        new KitUsesPanel(
            section,
            "Deleting changes the kit only. An element that names "
                + section
                + " will no longer find it. Undo brings the section back.");
    var form =
        KitDialogs.delete(
            asked.file(),
            section,
            uses,
            asked.change("Delete section", KitChanges.deleteSection(section)),
            () -> {
              window.say("Deleted section " + section + ".");
              asked.target().view().takeKeys();
            });
    findUses(asked, uses);
    show("Delete section", form);
  }

  private static void select(Asked asked, String section) {
    var view = asked.target().view();
    view.goTo(new EngineKits.Cell(section, 0, 0));
    view.takeKeys();
  }

  /// Looks through the design files for elements that name the section, and shows what it finds.
  private void findUses(Asked asked, KitUsesPanel uses) {
    var file = asked.target().file();
    // A design names a kit by its path under data, so no design names a kit outside it.
    var named = KitFiles.localName(window.scope(), file);
    if (named.isEmpty()) {
      uses.show(new KitUses.Found(List.of(), List.of()));
      return;
    }
    var designs = window.designFiles();
    var opened = new java.util.HashMap<Path, String>();
    for (var design : designs) window.openText(design).ifPresent(text -> opened.put(design, text));
    var root = window.root();
    var section = asked.section();
    window.read(
        () -> KitUses.of(sources(root, designs, opened), named.orElseThrow(), section), uses::show);
  }

  private static List<KitUses.Source> sources(
      Path root, List<Path> designs, Map<Path, String> opened) {
    var sources = new ArrayList<KitUses.Source>();
    for (var design : designs) {
      var text = Optional.ofNullable(opened.get(design));
      if (text.isEmpty())
        try {
          text = Optional.of(Files.readString(root.resolve(design)));
        } catch (IOException unreadable) {
          // Said in the dialog, which lists the files it could not read.
        }
      sources.add(new KitUses.Source(design, text));
    }
    return sources;
  }

  private void addRole(Asked asked) {
    var list = window.blockList();
    window.read(() -> blocks(list), blocks -> addRole(asked, blocks));
  }

  private void addRole(Asked asked, List<String> blocks) {
    if (closed || raiseOpenDialog()) return;
    var added = new String[1];
    var form =
        KitDialogs.addRole(
            asked.file(),
            asked.paints(),
            blocks,
            (name, block) -> {
              added[0] = name;
              return asked.change("Add role", KitChanges.addRole(name, block));
            },
            () -> {
              window.say("Added role " + added[0] + ".");
              asked.target().view().choosePaint(added[0]);
              asked.target().view().takeKeys();
            });
    show("Add role", form);
  }

  /// The ids of the block list, sorted, or none when there is no list or it can't be read.
  static List<String> blocks(@Nullable Path list) {
    if (list == null) return List.of();
    try {
      // A file or a member that holds null is caught below like any other unreadable one.
      var document = Json.object(requireNonNull(Json.read(list)));
      return Json.object(requireNonNull(document.get("blocks"))).keySet().stream()
          .sorted()
          .toList();
    } catch (RuntimeException unreadable) {
      return List.of();
    }
  }

  private record Listing(List<KitFiles.Entry> kits, Set<String> taken, boolean failed) {}

  private void newKit() {
    newKit(null);
  }

  private void newKit(@Nullable Path source) {
    if (raiseOpenDialog()) return;
    var reason = newKitReason();
    if (reason != null) {
      window.say(reason);
      return;
    }
    var scope = window.scope();
    window.read(() -> listing(scope), listing -> askNewKit(listing, source));
  }

  private static Listing listing(SiteScope scope) {
    var taken = new HashSet<String>();
    try {
      var kits = KitFiles.list(scope);
      for (var kit : kits)
        if (kit.file().startsWith(scope.dataOwner().resolve("data/kits")))
          taken.add(kit.file().getFileName().toString().replaceFirst("\\.aekit$", ""));
      return new Listing(kits, taken, false);
    } catch (IOException | RuntimeException failure) {
      return new Listing(List.of(), taken, true);
    }
  }

  private void askNewKit(Listing listing, @Nullable Path source) {
    if (closed || raiseOpenDialog()) return;
    if (listing.failed()) window.say("Studio couldn’t list this site’s kit files.");
    var files = listing.kits().stream().map(KitFiles.Entry::file).toList();
    int from = source == null ? -1 : files.indexOf(source);
    if (source != null && from < 0) {
      window.say("Studio can’t find " + source.toString().replace('\\', '/') + " to copy.");
      return;
    }
    var made = new Path[1];
    var form =
        KitDialogs.newKit(
            window.scope().dataOwner(),
            listing.kits().stream().map(KitFiles.Entry::shownPath).toList(),
            listing.taken(),
            from,
            asked ->
                wanted ->
                    create(
                        asked,
                        asked.from() < 0 ? null : listing.kits().get(asked.from()),
                        wanted,
                        file -> made[0] = file),
            () -> {
              window.say("Created " + made[0].toString().replace('\\', '/') + ".");
              window.openKit(made[0]);
            });
    show("New kit", form);
  }

  /// The text of the kit to write and where, or why there is none.
  private record Prepared(@Nullable Path file, @Nullable String text, @Nullable String refused) {
    static Prepared refused(String reason) {
      return new Prepared(null, null, reason);
    }
  }

  private CompletableFuture<Optional<String>> create(
      KitDialogs.NewKit asked,
      KitFiles.@Nullable Entry from,
      BooleanSupplier wanted,
      Consumer<Path> written) {
    var done = new CompletableFuture<Optional<String>>();
    var scope = window.scope();
    // A kit that is open is copied as its tab holds it, which is what the builder sees.
    var held = from == null ? Optional.<String>empty() : window.openText(from.file());
    window.read(
        () -> prepare(scope, asked, from, held),
        prepared -> {
          if (prepared.refused() != null) done.complete(Optional.of(prepared.refused()));
          else read(prepared, from, wanted, written, done);
        });
    return done;
  }

  private static Prepared prepare(
      SiteScope scope,
      KitDialogs.NewKit asked,
      KitFiles.@Nullable Entry from,
      Optional<String> held) {
    var root = scope.root();
    var world = scope.inspection();
    var checked =
        world == null
            ? NewKitFile.check(root, asked.folder(), asked.name())
            : NewKitFile.check(world, asked.folder(), asked.name());
    if (checked instanceof NewKitFile.Refused refused) return Prepared.refused(refused.reason());
    var file = ((NewKitFile.Accepted) checked).file();
    var name = asked.name().strip();
    if (from == null) return new Prepared(file, KitChanges.emptyKit(name), null);
    if (world != null && !DesignFiles.isKit(root, from.file(), scope.dataOwner()))
      return Prepared.refused("Studio couldn’t read " + from.shownPath() + ".");
    try {
      var source = root.resolve(from.file());
      long size =
          held.isPresent()
              ? held.get().getBytes(StandardCharsets.UTF_8).length
              : Files.size(source);
      if (size > MAX_BYTES) return Prepared.refused(from.shownPath() + " is too large to copy.");
      var text = held.isPresent() ? held.get() : Files.readString(source, StandardCharsets.UTF_8);
      return KitChanges.copiedKit(text, name)
          .map(copy -> new Prepared(file, copy, null))
          .orElseGet(() ->
              Prepared.refused(from.shownPath() + " has no kit entry, so it can’t be copied."));
    } catch (IOException | RuntimeException unreadable) {
      return Prepared.refused("Studio couldn’t read " + from.shownPath() + ".");
    }
  }

  /// Has the engine read the new kit, and writes it only when it reads with no finding.
  private void read(
      Prepared prepared,
      KitFiles.@Nullable Entry from,
      BooleanSupplier wanted,
      Consumer<Path> written,
      CompletableFuture<Optional<String>> done) {
    new EngineKits(window.language())
        // A kit that was not refused has its text and its file.
        .read(requireNonNull(prepared.text()))
        .whenComplete((reading, failure) -> {
          if (failure != null) done.complete(Optional.of(EngineKits.reason(failure)));
          else if (reading instanceof EngineKits.Findings findings)
            done.complete(
                Optional.of(
                    (from == null ? "The new kit" : from.shownPath())
                        + " doesn’t read as a kit: "
                        + findings.findings().getFirst().message()));
          else if (reading instanceof EngineKits.TooLarge large)
            done.complete(Optional.of(large.reason()));
          else write(prepared, wanted, written, done);
        });
  }

  private sealed interface Attempt {
    record Made() implements Attempt {}

    record Refused(String reason, boolean left) implements Attempt {}
  }

  private void write(
      Prepared prepared,
      BooleanSupplier wanted,
      Consumer<Path> written,
      CompletableFuture<Optional<String>> done) {
    var reason = newKitReason();
    if (reason == null && !wanted.getAsBoolean()) reason = CALLED_OFF;
    if (reason != null) {
      done.complete(Optional.of(reason));
      return;
    }
    var scope = window.scope();
    var file = requireNonNull(prepared.file());
    window.write(
        () -> write(scope, prepared),
        attempt -> {
          if (closed) return;
          switch (attempt) {
            case Attempt.Made made -> {
              window.created(file);
              written.accept(file);
              done.complete(Optional.empty());
            }
            case Attempt.Refused refused -> {
              if (refused.left()) window.created(file);
              done.complete(Optional.of(refused.reason()));
            }
          }
        });
  }

  private static Attempt write(SiteScope scope, Prepared prepared) {
    var file = requireNonNull(prepared.file());
    var shown = file.toString().replace('\\', '/');
    try {
      var world = scope.inspection();
      var text = requireNonNull(prepared.text());
      if (world == null) NewKitFile.create(scope.root(), file, text);
      else NewKitFile.create(world, file, text);
      return new Attempt.Made();
    } catch (NewDesignFile.Incomplete incomplete) {
      return new Attempt.Refused(
          "Studio couldn’t finish writing " + shown + ". Check the file in the site tree.", true);
    } catch (FileAlreadyExistsException taken) {
      return new Attempt.Refused(shown + " already exists. Choose another name.", false);
    } catch (NewerWorld.Refused converted) {
      return new Attempt.Refused(NewerWorld.SENTENCE, false);
    } catch (IOException | RuntimeException failure) {
      return new Attempt.Refused(
          "Studio couldn’t create " + shown + ". Nothing was added to the site.", false);
    }
  }

  private void show(String title, KitForm form) {
    var dialog = form.dialog();
    // A modal window still hears commands from outside its owner, so it is noted before it shows.
    open = dialog;
    try {
      window.show(title, dialog);
    } finally {
      if (open == dialog && dialog.dismissed()) open = null;
    }
  }

  boolean raiseOpenDialog() {
    if (open == null || open.dismissed()) return false;
    var shown = open.dialog();
    if (shown == null) return true;
    if (!shown.isDisplayable()) return false;
    shown.toFront();
    return true;
  }
}
