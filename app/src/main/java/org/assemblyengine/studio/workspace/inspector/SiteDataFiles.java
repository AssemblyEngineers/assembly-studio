package org.assemblyengine.studio.workspace.inspector;

import java.awt.Component;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.forms.DataFiles;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.kits.EngineKits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnreadReply;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// The data files of a local site, for the settings of one design file. Files and the lock are read
/// off the event thread. A kit's name comes from the engine, since Studio reads no kit, and its
/// findings are the ones the engine gives its text or the language server holds for it.
public final class SiteDataFiles implements DataFiles {
  private static final String READ = "ae/workspace/kit";
  private static final long MAX_BYTES = 1 << 20;
  private final SiteScope scope;

  /// What the engine reads in a kit's text: its name, or how many findings stop it reading.
  private record Read(Optional<String> name, int findings) {}

  private final Path root;
  private final Path design;
  private final LanguageServer lsp;
  private final Consumer<Path> opening;
  private final Executor files;
  private final BiFunction<@Nullable Component, Boolean, Optional<Path>> chooser;
  // The lock as it was last read, or null before the first read. What runs on the event thread uses
  // this, and each listing and look reads the lock again.
  private volatile @Nullable Map<String, Path> libraries;

  /// @param root the site's folder
  /// @param design the design file whose settings are shown, relative to the site
  /// @param opening opens a file given relative to the site
  public SiteDataFiles(Path root, Path design, LanguageServer lsp, Consumer<Path> opening) {
    this(SiteScope.legacy(root), design, lsp, opening);
  }

  public SiteDataFiles(SiteScope scope, Path design, LanguageServer lsp, Consumer<Path> opening) {
    this(
        scope,
        design,
        lsp,
        opening,
        work -> Thread.ofVirtual().start(work),
        (parent, kit) ->
            FilePickers.file(
                parent,
                kit ? "Choose a kit" : "Choose a data file",
                "Choose",
                scope.root().resolve(scope.dataOwner()).resolve("data"),
                kit ? new String[] {"aekit"} : new String[0]));
  }

  SiteDataFiles(
      Path root,
      Path design,
      LanguageServer lsp,
      Consumer<Path> opening,
      Executor files,
      BiFunction<@Nullable Component, Boolean, Optional<Path>> chooser) {
    this(SiteScope.legacy(root), design, lsp, opening, files, chooser);
  }

  SiteDataFiles(
      SiteScope scope,
      Path design,
      LanguageServer lsp,
      Consumer<Path> opening,
      Executor files,
      BiFunction<@Nullable Component, Boolean, Optional<Path>> chooser) {
    this.scope = scope;
    this.root = scope.root();
    this.design = design;
    this.lsp = lsp;
    this.opening = opening;
    this.files = files;
    this.chooser = chooser;
    files.execute(this::read);
  }

  /// The rules for this design, from the lock as it is now. Not for the event thread.
  private DataValues read() {
    var locked = LibraryStore.folders(root, scope.world() != null);
    libraries = locked;
    return new DataValues(scope, design, locked);
  }

  /// The rules for this design, from the lock as last read.
  private DataValues known() {
    var locked = libraries;
    return new DataValues(scope, design, locked == null ? Map.of() : locked);
  }

  @Override
  public void list(boolean kits, Consumer<List<Listed>> shown) {
    files.execute(() -> {
      var values = read();
      List<String> found;
      try {
        found = values.list(kits);
      } catch (IOException unreadable) {
        found = List.of();
      }
      var listed = new LinkedHashMap<String, Optional<String>>();
      var paths = new LinkedHashMap<String, Path>();
      for (var value : found) {
        listed.put(value, Optional.empty());
        values.resolve(value, kits).file().ifPresent(file -> paths.put(value, file));
      }
      SwingUtilities.invokeLater(() -> {
        show(listed, shown);
        name(new ArrayList<>(paths.entrySet()), 0, listed, shown);
      });
    });
  }

  private static void show(Map<String, Optional<String>> listed, Consumer<List<Listed>> shown) {
    shown.accept(
        listed.entrySet().stream()
            .map(entry -> new Listed(entry.getKey(), entry.getValue()))
            .toList());
  }

  /// Asks for the kits' names one at a time, so a site with many kits holds one request.
  private void name(
      List<Map.Entry<String, Path>> paths,
      int next,
      Map<String, Optional<String>> listed,
      Consumer<List<Listed>> shown) {
    if (next == paths.size() || EngineKits.unready(lsp.state()) != null) return;
    var entry = paths.get(next);
    if (!entry.getValue().toString().endsWith(".aekit")) {
      name(paths, next + 1, listed, shown);
      return;
    }
    var buffer = lsp.buffer(entry.getValue());
    files.execute(() -> {
      var text = kitText(entry.getValue(), buffer).orElse(null);
      SwingUtilities.invokeLater(() -> {
        var asked = text == null ? CompletableFuture.<Read>completedFuture(null) : read(text);
        asked.whenComplete((read, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (read != null && read.name().isPresent()) {
                listed.put(entry.getKey(), read.name());
                show(listed, shown);
              }
              name(paths, next + 1, listed, shown);
            }));
      });
    });
  }

  /// A queued look may run after the file has acquired another link. Recheck even when an open tab
  /// supplies its text, and read world files through the observed path.
  private Optional<String> kitText(Path relative, Optional<String> buffer) {
    if (!openable(relative)) return Optional.empty();
    if (buffer.isPresent()) return buffer;
    try {
      if (scope.world() != null) {
        var bytes = SitePath.readBytes(root, relative, MAX_BYTES);
        if (bytes == null || !openable(relative)) return Optional.empty();
        return Optional.of(
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
      }
      var file = root.resolve(relative);
      return Files.size(file) > MAX_BYTES ? Optional.empty() : Optional.of(Files.readString(file));
    } catch (IOException unreadable) {
      return Optional.empty();
    }
  }

  private CompletableFuture<Read> read(String text) {
    return lsp.request(READ, Map.of("text", text), lsp.connectionGeneration())
        .thenApply(UnreadReply.reading(READ, SiteDataFiles::reading));
  }

  private static Read reading(Object reply) {
    var result = Json.object(reply);
    if (result.get("kit") == null)
      return new Read(
          Optional.empty(), Json.array(Objects.requireNonNull(result.get("findings"))).size());
    var name = Json.object(result.get("kit")).get("name");
    return new Read(Optional.of((String) Objects.requireNonNull(name)), 0);
  }

  @Override
  public Watch watch(String value, boolean kit, Consumer<State> shown) {
    var watch = new Followed(value, kit, shown);
    watch.stop = lsp.onChange(watch::changed);
    watch.refresh();
    return watch;
  }

  @Override
  public Optional<String> refusal(String value, boolean kit) {
    // Until the lock is read, a library's file is left to the engine.
    if (libraries == null && value.indexOf(':') >= 0) return Optional.empty();
    return known().resolve(value, kit).problem();
  }

  @Override
  public void open(String value) {
    known().resolve(value, false).file().filter(this::openable).ifPresent(opening);
  }

  /// The world document loader admits only locked kits from the private library store.
  private boolean openable(Path file) {
    if (scope.world() == null) return true;
    if (file.toString().endsWith(".aekit")) return DesignFiles.isKit(root, file, scope.dataOwner());
    return !DesignFiles.inLibraryStore(file);
  }

  @Override
  public Optional<Browsed> browse(@Nullable Component parent, boolean kit) {
    return chooser
        .apply(parent, kit)
        .map(chosen -> {
          var named = known().name(chosen, kit);
          return named
              .value()
              .<Browsed>map(Browsed.Value::new)
              .orElseGet(() -> new Browsed.Refused(named.refusal().orElseThrow()));
        });
  }

  /// One value being followed. Everything but [#changed] runs on the event thread.
  private final class Followed implements Watch {
    private final String value;
    private final boolean kit;
    private final Consumer<State> shown;

    // watch sets this before it hands the watch out.
    @SuppressWarnings("NullAway.Init")
    private Runnable stop;

    private boolean closed;
    private boolean queued;
    private int looks;
    private @Nullable String text;
    private long connection;
    private @Nullable Read read;

    private Followed(String value, boolean kit, Consumer<State> shown) {
      this.value = value;
      this.kit = kit;
      this.shown = shown;
    }

    /// The server changes often while it compiles, so changes that arrive together are one look.
    private synchronized void changed() {
      if (queued) return;
      queued = true;
      SwingUtilities.invokeLater(() -> {
        synchronized (this) {
          queued = false;
        }
        refresh();
      });
    }

    @Override
    public void refresh() {
      if (closed) return;
      int look = ++looks;
      var state = lsp.state();
      files.execute(() -> {
        var target = read().resolve(value, kit);
        SwingUtilities.invokeLater(() -> found(look, target, state));
      });
    }

    private void found(int look, DataValues.Target target, LanguageServer.State state) {
      if (closed || look != looks) return;
      var file = target.file().orElse(null);
      if (file == null || target.problem().isPresent()) {
        shown.accept(new State(Optional.empty(), target.problem(), file != null && openable(file)));
        return;
      }
      if (!file.toString().endsWith(".aekit") || EngineKits.unready(state) != null) {
        tell(file, null);
        return;
      }
      var buffer = lsp.buffer(file);
      files.execute(() -> {
        var now = kitText(file, buffer).orElse(null);
        SwingUtilities.invokeLater(() -> ask(look, file, now));
      });
    }

    /// Asks the engine to read the kit, unless it has read this very text on this connection.
    private void ask(int look, Path file, @Nullable String now) {
      if (closed || look != looks) return;
      long generation = lsp.connectionGeneration();
      if (now == null || now.equals(text) && generation == connection) {
        tell(file, now == null ? null : read);
        return;
      }
      SiteDataFiles.this
          .read(now)
          .whenComplete((answer, failure) ->
              SwingUtilities.invokeLater(() -> {
                if (closed || look != looks) return;
                if (answer != null) {
                  text = now;
                  connection = generation;
                  read = answer;
                }
                tell(file, answer);
              }));
    }

    private void tell(Path file, @Nullable Read answer) {
      var path = file.toString().replace('\\', '/');
      int findings =
          (int) lsp.diagnostics().stream().filter(finding -> finding.file().equals(path)).count();
      if (answer != null) findings = Math.max(findings, answer.findings());
      var counted = findings == 0 ? Optional.<String>empty() : Optional.of(counted(findings));
      shown.accept(
          new State(
              answer == null ? Optional.empty() : answer.name(),
              libraryProblem(file).or(() -> counted),
              openable(file)));
    }

    @Override
    public void close() {
      if (closed) return;
      closed = true;
      stop.run();
    }
  }

  /// What the engine holds against the locked library of `file`, which it places on the library's
  /// folder and not on any file in it.
  private Optional<String> libraryProblem(Path file) {
    var store = Path.of(scope.store(), "libraries");
    if (!file.startsWith(store) || file.getNameCount() <= store.getNameCount() + 1)
      return Optional.empty();
    var folder = file.subpath(0, store.getNameCount() + 1);
    var placed = folder.toString().replace('\\', '/');
    var finding =
        lsp.diagnostics().stream()
            .filter(one -> "AE8007".equals(one.code()) && one.file().equals(placed))
            .findFirst()
            .orElse(null);
    if (finding == null) return Optional.empty();
    var id =
        Objects.requireNonNullElse(libraries, Map.<String, Path>of()).entrySet().stream()
            .filter(library -> library.getValue().equals(root.resolve(folder)))
            .map(Map.Entry::getKey)
            .findFirst()
            .orElse("of this file");
    return Optional.of(
        "fingerprint_mismatch".equals(finding.cause())
            ? "The library " + id + " has changed since the site locked it."
            : "The engine can’t use the library " + id + ". Findings says why.");
  }

  private static String counted(int findings) {
    return findings == 1
        ? "1 finding in this kit. Open it to see it."
        : findings + " findings in this kit. Open it to see them.";
  }
}
