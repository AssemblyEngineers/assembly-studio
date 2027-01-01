package org.assemblyengine.studio.extensions;

import static org.assemblyengine.studio.extensions.ConfinedFiles.openDirectory;
import static org.assemblyengine.studio.extensions.ConfinedFiles.openFile;

import java.awt.Color;
import java.awt.Desktop;
import java.awt.EventQueue;
import java.awt.Font;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Background;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Tokens;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/// Owns one module's contributions, subscriptions and background work for one site.
public final class ModuleContext implements StudioContext {
  private static final Pattern CONTRIBUTION_ID =
      Pattern.compile("[a-z][a-z0-9-]*(\\.[a-z0-9][a-z0-9-]*)*");
  // Every id a component contributes is the prefix, the component id with dashes for
  // underscores, a kind, and the contribution's own id.
  private static final String PREFIX = "extension.";
  private static final String ACTION = ".action.";
  private static final String TOOL = ".tool.";
  private static final String PANE = ".pane.";
  // Each opens a kit or a dialog of Studio's that asks before it changes a local file. None
  // changes a world.
  private static final Set<String> HOST_ACTIONS =
      Set.of(
          "kit.open",
          "kit.new",
          "kit.new-section",
          "kit.duplicate-section",
          "kit.rename-section",
          "kit.delete-section",
          "kit.add-role");
  // The commands a module can also name a kit for.
  private static final Set<String> KIT_ACTIONS = Set.of("kit.open", "kit.new-section");

  private final Map<String, Contributions.Pane> panes = new LinkedHashMap<>();
  private final Map<String, Contributions.Action> actions = new LinkedHashMap<>();
  private final Map<String, Contributions.InspectorSection> inspectorSections =
      new LinkedHashMap<>();
  private final Map<String, Contributions.ToolbarGroup> toolbarGroups = new LinkedHashMap<>();
  private final Map<String, Supplier<Viewport.Overlay>> overlays = new LinkedHashMap<>();
  private final Map<String, ProfileSource> profiles = new LinkedHashMap<>();
  private final Set<String> ids = new LinkedHashSet<>();
  private final Set<OwnedRegistration> owned = new LinkedHashSet<>();
  private final Path siteRoot;
  private final @Nullable WorldModuleFiles worldFiles;
  private @Nullable Path resolvedRoot;
  private final ExecutorService executor;
  private Workspace.@Nullable Selection selectionSource;
  private Workspace.@Nullable Camera cameraSource;
  private @Nullable Consumer<Notice> reportFailure;
  private final String componentId;
  private final ExtensionControls controls;
  private volatile @Nullable Services services;
  private final List<Runnable> contributionListeners = new ArrayList<>();
  private final List<Runnable> pictureListeners = new ArrayList<>();
  private final List<Runnable> availabilityListeners = new ArrayList<>();
  private final List<Runnable> profileRequests = new ArrayList<>();
  private Optional<Contributions.SolveStatus> solveStatus = Optional.empty();
  private @Nullable SolveBinding solveBinding;
  // The question the builder has not finished with, if the module has one.
  private @Nullable ModuleQuestion asked;
  // Whether a question's refusal is running.
  private boolean refusing;
  private volatile boolean closed;

  private final Workspace.Selection selection =
      new Workspace.Selection() {
        @Override
        public Workspace.Selected current() {
          requireActiveEdt();
          return localSelection(selectionSource().current());
        }

        @Override
        public Registration listen(Consumer<Workspace.Selected> listener) {
          requireActiveEdt();
          return follow(
              listener,
              callback ->
                  selectionSource().listen(selected -> callback.accept(localSelection(selected))));
        }

        @Override
        public Optional<String> dataFile(String element, String member) {
          requireActiveEdt();
          // The effective member is design text, including library-qualified kit references.
          return selectionSource().dataFile(qualified(element), member);
        }
      };

  /// The workspace identity for an element named by this module.
  public String qualified(String element) {
    return worldFiles == null ? element : worldFiles.qualified(element);
  }

  private String localName(String element) {
    return worldFiles == null ? element : worldFiles.localName(element);
  }

  private String localPath(String path) {
    return worldFiles == null ? path : worldFiles.localPath(path);
  }

  private Workspace.Selected localSelection(Workspace.Selected selected) {
    if (worldFiles == null) return selected;
    return new Workspace.Selected(
        selected.elements().stream()
            .map(element ->
                new Workspace.Element(
                    localName(element.id()), element.file().map(this::localPath), element.solved()))
            .toList());
  }

  private final Workspace.Findings findings =
      new Workspace.Findings() {
        @Override
        public List<Workspace.Finding> current(String element) {
          requireActiveEdt();
          Objects.requireNonNull(element);
          var server = services().language();
          var name = qualified(element);
          var bound = server.elements().stream().filter(e -> name.equals(e.name())).toList();
          if (bound.size() != 1) return List.of();
          var source = bound.getFirst();
          boolean fresh = server.designCurrent();
          return server.diagnostics().stream()
              .filter(d ->
                  d.positioned() && fresh
                      ? source.contains(d)
                      : name.equals(d.namedPart())
                          && (source.path().equals(d.file())
                              || (!d.positioned()
                                  && (worldFiles == null
                                      ? "site.ae".equals(d.file())
                                      : "world.ae".equals(d.file())
                                          || (worldFiles.assemblyHeader().equals(d.file()))))))
              .map(d ->
                  new Workspace.Finding(
                      d.code(),
                      switch (d.severity()) {
                        case 1 -> "error";
                        case 2 -> "warning";
                        default -> "info";
                      },
                      d.message(),
                      localName(name),
                      d.positioned()
                          ? Optional.of(
                              new Workspace.Range(
                                  localPath(d.file()), d.line(), d.start(), d.line(), d.end()))
                          : Optional.empty(),
                      SolveStanding.of(d).needed()))
              .toList();
        }

        @Override
        public Registration listen(String element, Consumer<List<Workspace.Finding>> listener) {
          requireActiveEdt();
          Objects.requireNonNull(element);
          Objects.requireNonNull(listener);
          return invalidations(
              () -> listener.accept(current(element)), services().language()::onChange);
        }
      };

  private final Workspace.Camera camera =
      new Workspace.Camera() {
        @Override
        public Workspace.CameraPlace current() {
          requireActiveEdt();
          return cameraSource().current();
        }

        @Override
        public Registration listen(Consumer<Workspace.CameraPlace> listener) {
          requireActiveEdt();
          return follow(listener, cameraSource()::listen);
        }

        @Override
        public void requestMove(Workspace.CameraPlace place) {
          requireActiveEdt();
          cameraSource().requestMove(Objects.requireNonNull(place));
        }

        @Override
        public Registration seeThrough(String element) {
          requireActiveEdt();
          Objects.requireNonNull(element);
          var request =
              cameraSource() instanceof AttributedCamera source
                  ? source.seeThrough(qualified(element), componentId)
                  : cameraSource().seeThrough(qualified(element));
          // Owned here, so that unloading the module withdraws it.
          return new CleanupRegistration(request::close);
        }
      };

  private final Tokens tokens =
      new Tokens() {
        @Override
        public Color color(String name) {
          requireActiveEdt();
          return StudioTheme.color(name);
        }

        @Override
        public Font type(String name) {
          requireActiveEdt();
          return StudioTheme.font(name);
        }

        @Override
        public int size(String name) {
          requireActiveEdt();
          return StudioTheme.px(name);
        }

        @Override
        public Registration listen(Runnable changed) {
          requireActiveEdt();
          Objects.requireNonNull(changed);
          return follow(
              ignored -> changed.run(),
              callback -> {
                var remove = StudioTheme.onSwitch(() -> callback.accept(null));
                return remove::run;
              });
        }
      };

  private final Background background =
      new Background() {
        @Override
        public <T extends @Nullable Object> Registration submit(
            Callable<T> work, Consumer<T> success, Consumer<Throwable> failure) {
          requireActiveEdt();
          var task =
              new Task<>(
                  Objects.requireNonNull(work),
                  Objects.requireNonNull(success),
                  Objects.requireNonNull(failure));
          try {
            executor.execute(task.future);
          } catch (RuntimeException | Error failureToStart) {
            task.close();
            throw failureToStart;
          }
          return task;
        }
      };

  private final SiteFiles siteFiles =
      new SiteFiles() {
        @Override
        public List<String> list(String directory) throws IOException {
          var root = readRoot();
          var path = relativePath(directory);
          if (worldFiles != null) {
            var entries = worldFiles.list(path);
            requireOpen();
            return entries;
          }
          try {
            return listDirectory(root, path);
          } catch (AccessDeniedException denied) {
            throw storeAccessFailure(path, denied);
          }
        }

        private List<String> listDirectory(Path root, Path path) throws IOException {
          var data = observeData(root, path);
          var target = data == null ? readablePath(root, path.toString()) : root.resolve(path);
          try (var stream = openDirectory(target)) {
            var entries = new ArrayList<String>();
            for (var child : stream) {
              var name = child.getFileName().toString();
              // A confined directory can still contain an unreadable entry.
              try {
                var relative = relative(root, target.resolve(name));
                if (observeData(root, relativePath(relative)) == null) readablePath(root, relative);
                entries.add(relative);
              } catch (AccessDeniedException denied) {
                if (solverStore(path)) throw denied;
              } catch (IOException | IllegalArgumentException outsideOrMissing) {
                // Broken links and external targets are deliberately not exposed.
              }
            }
            entries.sort(String::compareTo);
            if (data != null) data.verify();
            requireOpen();
            return List.copyOf(entries);
          }
        }

        @Override
        public String readText(String file) throws IOException {
          var root = readRoot();
          if (worldFiles != null) {
            var text = worldFiles.text(relativePath(file), Integer.MAX_VALUE, null);
            requireOpen();
            return text;
          }
          try {
            var data = readableData(root, file);
            if (data == null) return readUtf8(readablePath(root, file), file, Integer.MAX_VALUE);
            var text =
                data.read(input -> decodeUtf8(Channels.newChannel(input), file, Integer.MAX_VALUE));
            requireOpen();
            return text;
          } catch (AccessDeniedException denied) {
            throw storeAccessFailure(relativePath(file), denied);
          }
        }

        @Override
        public byte[] readBytes(String file, int maxBytes) throws IOException {
          var root = readRoot();
          if (worldFiles != null) {
            var bytes = worldFiles.bytes(relativePath(file), maxBytes);
            requireOpen();
            return bytes;
          }
          try {
            var data = readableData(root, file);
            var bytes =
                data == null
                    ? ConfinedFiles.readBytes(readableFile(root, file), maxBytes)
                    : data.readBytes(maxBytes);
            requireOpen();
            return bytes;
          } catch (AccessDeniedException denied) {
            throw storeAccessFailure(relativePath(file), denied);
          }
        }

        @Override
        public String readDesignText(String file) throws IOException {
          return readEffectiveDesignText(file, Integer.MAX_VALUE);
        }

        @Override
        public String readDesignText(String file, int maxChars) throws IOException {
          if (maxChars < 0) throw new IllegalArgumentException("Negative display limit");
          return readEffectiveDesignText(file, maxChars);
        }

        private String readEffectiveDesignText(String file, int maxChars) throws IOException {
          var held = services;
          var root = readRoot();
          var host = Objects.requireNonNull(held);
          var path = relativePath(file);
          if (worldFiles != null) {
            var text = worldFiles.text(path, maxChars, host.openDesignText());
            requireOpen();
            return text;
          }
          if (dataPath(path)) throw new IllegalArgumentException("A design file is required.");
          Path target;
          try {
            target = readableFile(root, file);
          } catch (NoSuchFileException missing) {
            // An editor can retain unsaved text after the backing file disappears. Only a
            // genuinely absent leaf under a still-confined parent can use that buffer.
            var absent = Path.of(file);
            if (!Files.notExists(root.resolve(absent), LinkOption.NOFOLLOW_LINKS)) throw missing;
            var parent = absent.getParent();
            target =
                readablePath(root, parent == null ? "." : parent.toString())
                    .resolve(absent.getFileName());
            checkPrivateDirectory(absent.normalize());
            checkPrivateDirectory(root.relativize(target));
          }
          if (!path.toString().endsWith(".ae") || !target.toString().endsWith(".ae"))
            throw new IllegalArgumentException("A design file is required.");
          var buffer = host.openDesignText().apply(path);
          if (buffer.isEmpty()) {
            var canonicalPath = root.relativize(target);
            if (!path.equals(canonicalPath)) buffer = host.openDesignText().apply(canonicalPath);
          }
          if (buffer.isEmpty()) return readUtf8(target, file, maxChars);
          requireOpen();
          var text = buffer.get();
          if (text.length() > maxChars) throw exceedsDisplayLimit(file, maxChars);
          return text;
        }

        @Override
        public boolean legacyStorePresent() throws IOException {
          return legacyEntry(readRoot()) != null;
        }

        @Override
        public void showLegacyStore() {
          requireActiveEdt();
          background.submit(
              () -> {
                var entry = legacyEntry(readRoot());
                return entry == null || Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)
                    ? entry
                    : entry.getParent();
              },
              folder -> {
                if (folder == null) {
                  // A closed context delivers no background result.
                  Objects.requireNonNull(reportFailure)
                      .accept(
                          new Notice(
                              "The folder for the earlier solve is no longer in this site.", null));
                  return;
                }
                try {
                  if (!Desktop.isDesktopSupported()
                      || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN))
                    throw new IOException("File manager unavailable");
                  Desktop.getDesktop().open(folder.toFile());
                } catch (IOException | RuntimeException failure) {
                  reportLegacyFolderFailure(failure);
                }
              },
              this::reportLegacyFolderFailure);
        }

        private void reportLegacyFolderFailure(Throwable failure) {
          Objects.requireNonNull(reportFailure)
              .accept(
                  new Notice(
                      "Studio couldn’t open the folder for the earlier solve.",
                      ExtensionCalls.details(failure)));
        }

        private @Nullable Path legacyEntry(Path root) {
          if (worldFiles != null) return null;
          var hidden = root.resolve(".ae");
          var stores = hidden.resolve("stores");
          if (!Files.isDirectory(hidden, LinkOption.NOFOLLOW_LINKS)
              || !Files.isDirectory(stores, LinkOption.NOFOLLOW_LINKS)) return null;
          var entry = stores.resolve(componentId);
          return Files.exists(entry, LinkOption.NOFOLLOW_LINKS) ? entry : null;
        }

        @Override
        public Registration listenDesignChanges(Runnable listener) {
          requireActiveEdt();
          return invalidations(
              Objects.requireNonNull(listener), services().language()::onDesignChange);
        }

        @Override
        public AppliedReceipt appliedReceipt(String element) {
          Objects.requireNonNull(element);
          var host = services();
          try {
            var result = host.appliedReceipt().apply(readRoot(), element);
            requireOpen();
            return result;
          } catch (IOException | SecurityException unreadable) {
            return new Unknown();
          }
        }

        @Override
        public boolean openReceipt(String id) {
          requireActiveEdt();
          return services().openReceipt().test(Objects.requireNonNull(id));
        }
      };

  /// The drawing operations and retained inputs for this module's tools.
  public record ShapeServices(
      Function<Contributions.ShapeTool, Optional<String>> unavailable,
      Consumer<Contributions.ShapeTool> start,
      Function<Jobs.Subject, Optional<Contributions.LevelSettings>> settings) {
    public ShapeServices {
      Objects.requireNonNull(unavailable);
      Objects.requireNonNull(start);
      Objects.requireNonNull(settings);
    }
  }

  /// Studio's own commands that a module may ask for, as the window has them.
  public interface HostActions {
    /// Why the command can't run now, or empty while it can.
    Optional<String> unavailableReason(String actionId);

    /// Runs the command as its menu item does.
    void run(String actionId);

    /// As [#unavailableReason(String)], for a command on the kit that a design names `kit`.
    Optional<String> unavailableReason(String actionId, String kit);

    /// Runs the command on that kit, whatever else is on screen.
    void run(String actionId, String kit);
  }

  /// Application services owned by this context, never shared between module identities.
  public record Services(
      String componentId,
      LanguageServer language,
      Function<Path, Optional<String>> openDesignText,
      Jobs jobs,
      ProposedEdits edits,
      Function<Viewport.Tool, Viewport.ToolRegistration> tools,
      Function<String, Registration> checkpointStores,
      BiFunction<Path, String, SiteFiles.AppliedReceipt> appliedReceipt,
      Predicate<String> openReceipt,
      Function<Controls.PickRequest, Registration> elementPicker,
      ShapeServices shapes,
      HostActions hostActions,
      Consumer<DialogScaffold> questions,
      Registration owner) {
    public Services {
      Objects.requireNonNull(componentId);
      Objects.requireNonNull(language);
      Objects.requireNonNull(openDesignText);
      Objects.requireNonNull(jobs);
      Objects.requireNonNull(edits);
      Objects.requireNonNull(tools);
      Objects.requireNonNull(checkpointStores);
      Objects.requireNonNull(appliedReceipt);
      Objects.requireNonNull(openReceipt);
      Objects.requireNonNull(elementPicker);
      Objects.requireNonNull(shapes);
      Objects.requireNonNull(hostActions);
      Objects.requireNonNull(questions);
      Objects.requireNonNull(owner);
    }
  }

  /// Creates an EDT-owned context without filesystem I/O. The first background site read resolves
  /// and validates the root, including a site root reached through a symlink.
  public ModuleContext(
      Path siteRoot,
      Workspace.Selection selection,
      Workspace.Camera camera,
      Services services,
      Consumer<Notice> reportFailure) {
    this(
        siteRoot,
        selection,
        camera,
        services,
        reportFailure,
        Executors.newVirtualThreadPerTaskExecutor());
  }

  /// The host supplies world-relative editor keys. Modules keep their original site-relative paths.
  public ModuleContext(
      WorldInspection.World world,
      Workspace.Selection selection,
      Workspace.Camera camera,
      Services services,
      Consumer<Notice> reportFailure) {
    this(
        world.format().root(),
        selection,
        camera,
        services,
        reportFailure,
        Executors.newVirtualThreadPerTaskExecutor(),
        new WorldModuleFiles(world, services.componentId()));
  }

  ModuleContext(
      Path siteRoot,
      Workspace.Selection selection,
      Workspace.Camera camera,
      Services services,
      Consumer<Notice> reportFailure,
      ExecutorService executor) {
    this(siteRoot, selection, camera, services, reportFailure, executor, null);
  }

  private ModuleContext(
      Path siteRoot,
      Workspace.Selection selection,
      Workspace.Camera camera,
      Services services,
      Consumer<Notice> reportFailure,
      ExecutorService executor,
      @Nullable WorldModuleFiles worldFiles) {
    requireEdt();
    this.worldFiles = worldFiles;
    this.selectionSource = Objects.requireNonNull(selection);
    this.cameraSource = Objects.requireNonNull(camera);
    this.services = Objects.requireNonNull(services);
    this.componentId = services.componentId();
    this.reportFailure = Objects.requireNonNull(reportFailure);
    this.executor = Objects.requireNonNull(executor);
    this.siteRoot = Objects.requireNonNull(siteRoot).toAbsolutePath().normalize();
    this.controls =
        new ExtensionControls(
            this::requireActiveEdt,
            () -> !closed,
            componentId,
            request -> {
              requireActiveEdt();
              return services.elementPicker().apply(request);
            },
            this::recheckQuestion);
  }

  @Override
  public Registration ask(Contributions.Question question) {
    requireActiveEdt();
    Objects.requireNonNull(question);
    // A question from a refusal would stack dialogs, or never end if it asked itself again.
    if (refusing) throw new IllegalStateException("A question’s refusal can’t ask a question.");
    if (asked != null) asked.withdraw();
    // Canceling the older one ran nothing of the module's, and the module is still here to ask.
    requireActiveEdt();
    var open = new ModuleQuestion(componentId, question, () -> whileRefusing(question.refusal()));
    // Queued, so that the module's own selection listeners have run by the time it is asked.
    var selected =
        selectionSource().listen(ignored -> SwingUtilities.invokeLater(this::recheckQuestion));
    var registration =
        new CleanupRegistration(() -> {
          if (asked == open) asked = null;
          selected.close();
          open.withdraw();
        });
    asked = open;
    open.whenOver(registration::close);
    try {
      // Asked once `ask` has returned, so that a refusal can read the handle. Queued ahead of the
      // showing, so the dialog opens with the answer.
      SwingUtilities.invokeLater(open::recheck);
      services().questions().accept(open.dialog());
    } catch (RuntimeException | Error failure) {
      registration.close();
      throw failure;
    }
    return registration;
  }

  private void recheckQuestion() {
    if (asked != null) asked.recheck();
  }

  private Optional<String> whileRefusing(Supplier<Optional<String>> refusal) {
    var was = refusing;
    refusing = true;
    try {
      return refusal.get();
    } finally {
      refusing = was;
    }
  }

  @Override
  public Registration pane(Contributions.Pane pane) {
    requireActiveEdt();
    Objects.requireNonNull(pane);
    Objects.requireNonNull(pane.title());
    Objects.requireNonNull(pane.region());
    Objects.requireNonNull(pane.content());
    return contribute(panes, pane.id(), pane);
  }

  @Override
  public Registration toolbar(Contributions.ToolbarGroup group) {
    requireActiveEdt();
    Objects.requireNonNull(group);
    Objects.requireNonNull(group.title());
    if (!toolbarGroups.isEmpty()) {
      throw new IllegalArgumentException("A module can contribute only one toolbar group");
    }
    return contribute(toolbarGroups, group.id(), group);
  }

  @Override
  public Registration inspector(Contributions.InspectorSection section) {
    requireActiveEdt();
    Objects.requireNonNull(section);
    Objects.requireNonNull(section.title());
    Objects.requireNonNull(section.content());
    return contribute(inspectorSections, section.id(), section);
  }

  @Override
  public Registration action(Contributions.Action action) {
    requireActiveEdt();
    Objects.requireNonNull(action);
    Objects.requireNonNull(action.title());
    Objects.requireNonNull(action.description());
    action.icon().ifPresent(ModuleContext::requireIcon);
    Objects.requireNonNull(action.shortcut());
    Objects.requireNonNull(action.unavailableReason());
    Objects.requireNonNull(action.run());
    return contribute(actions, action.id(), action);
  }

  @Override
  public Registration shapeTool(Contributions.ShapeTool tool) {
    requireActiveEdt();
    Objects.requireNonNull(tool);
    requireIcon(tool.icon());
    var declaration =
        new Contributions.Action(
            tool.id(),
            tool.title(),
            tool.description(),
            Optional.of(tool.icon()),
            Optional.empty(),
            () ->
                ExtensionCalls.call(
                    componentId,
                    "shape tool availability",
                    () -> services().shapes().unavailable().apply(tool),
                    () -> Optional.of("Studio couldn’t tell if this tool is available.")),
            () -> {
              requireActiveEdt();
              if (shapeToolUnavailable(tool).isEmpty()) services().shapes().start().accept(tool);
            });
    return action(declaration);
  }

  private Optional<String> shapeToolUnavailable(Contributions.ShapeTool tool) {
    requireActiveEdt();
    return Objects.requireNonNull(services().shapes().unavailable().apply(tool));
  }

  @Override
  public void runHostAction(String actionId) {
    requireActiveEdt();
    requireHostAction(actionId);
    // Later, so that a dialog the command opens is never inside the module's guarded callback.
    SwingUtilities.invokeLater(() -> {
      if (!closed) services().hostActions().run(actionId);
    });
  }

  @Override
  public Optional<String> hostActionUnavailableReason(String actionId) {
    requireActiveEdt();
    requireHostAction(actionId);
    return services().hostActions().unavailableReason(actionId);
  }

  private static void requireHostAction(String actionId) {
    if (!HOST_ACTIONS.contains(Objects.requireNonNull(actionId)))
      throw new IllegalArgumentException("A module can’t run the command " + actionId);
  }

  @Override
  public void runHostAction(String actionId, String kit) {
    requireActiveEdt();
    requireKitAction(actionId);
    Objects.requireNonNull(kit);
    SwingUtilities.invokeLater(() -> {
      if (!closed) services().hostActions().run(actionId, kit);
    });
  }

  @Override
  public Optional<String> hostActionUnavailableReason(String actionId, String kit) {
    requireActiveEdt();
    requireKitAction(actionId);
    Objects.requireNonNull(kit);
    return services().hostActions().unavailableReason(actionId, kit);
  }

  private static void requireKitAction(String actionId) {
    if (!KIT_ACTIONS.contains(Objects.requireNonNull(actionId)))
      throw new IllegalArgumentException("A module can’t run the command on a kit: " + actionId);
  }

  @Override
  public void refreshActionAvailability() {
    requireActiveEdt();
    recheckQuestion();
    notifyListeners(availabilityListeners);
  }

  @Override
  public Viewport.ToolRegistration tool(Viewport.Tool tool) {
    requireActiveEdt();
    Objects.requireNonNull(tool);
    Objects.requireNonNull(tool.title());
    Objects.requireNonNull(tool.description());
    requireIcon(tool.icon());
    Objects.requireNonNull(tool.unavailableReason());
    Objects.requireNonNull(tool.workerToolId());
    reserve(tool.id());
    try {
      var qualified =
          new Viewport.Tool(
              toolId(componentId, tool.id()),
              tool.title(),
              tool.description(),
              tool.icon(),
              tool.workerToolId(),
              actionId(componentId, tool.actionId()),
              () ->
                  ExtensionCalls.call(
                      componentId,
                      "tool availability",
                      tool.unavailableReason()::get,
                      () -> Optional.of("Studio couldn’t tell if this tool is available.")),
              tool.editsDesign(),
              tool.resultLabel());
      var registration =
          new OwnedTool(tool.id(), Objects.requireNonNull(services().tools().apply(qualified)));
      contributionsChanged();
      return registration;
    } catch (RuntimeException | LinkageError failure) {
      ids.remove(tool.id());
      throw failure;
    }
  }

  private static void requireIcon(String icon) {
    if (icon == null
        || !icon.matches("[a-z0-9-]+")
        || ModuleContext.class.getResource("/org/assemblyengine/studio/icons/" + icon + ".svg")
            == null) throw new IllegalArgumentException("Unknown Studio icon: " + icon);
  }

  @Override
  public Registration overlay(String id, Supplier<Viewport.Overlay> overlay) {
    requireActiveEdt();
    return contribute(overlays, id, Objects.requireNonNull(overlay));
  }

  @Override
  public Registration profile(String id, ProfileSource source) {
    requireActiveEdt();
    return contribute(profiles, id, Objects.requireNonNull(source));
  }

  @Override
  public void showProfile() {
    requireActiveEdt();
    if (!profiles.isEmpty()) List.copyOf(profileRequests).forEach(Runnable::run);
  }

  @Override
  public Registration checkpointStore(String directory) {
    requireActiveEdt();
    String path = org.assemblyengine.studio.checkpoint.SiteFiles.checkpointStorePath(directory);
    if (worldFiles != null) path = worldFiles.checkpointPath(path);
    var registration = services().checkpointStores().apply(path);
    return new CleanupRegistration(registration::close);
  }

  @Override
  public void publishSolveStatus(Optional<Contributions.SolveStatus> status) {
    requireActiveEdt();
    if (worldFiles != null)
      status =
          status.map(report ->
              new Contributions.SolveStatus(
                  qualified(report.element()),
                  report.state(),
                  report.solveAction(),
                  report.detailAction(),
                  report.undoAction()));
    var binding = Objects.requireNonNull(status).map(this::bindSolve).orElse(null);
    solveStatus = status;
    solveBinding = binding;
  }

  public Optional<Contributions.SolveStatus> solveStatus() {
    requireEdt();
    return solveStatus;
  }

  /// Records which declaration a name-only report could authorize when it was published.
  public record SolveBinding(
      LanguageServer.ElementKey declaration, long connection, long sourceRevision, String action) {}

  public Optional<SolveBinding> solveBinding() {
    requireEdt();
    return Optional.ofNullable(solveBinding);
  }

  private @Nullable SolveBinding bindSolve(Contributions.SolveStatus report) {
    var action = report.solveAction().filter(actions::containsKey).orElse(null);
    if (action == null) return null;
    var selected = selectionSource().current().elements();
    if (selected.size() != 1 || !selected.getFirst().id().equals(report.element())) return null;
    var language = services().language();
    long connection = language.connectionGeneration();
    long source = language.designSourceRevision();
    var key = language.retainedTarget(report.element()).orElse(null);
    if (key == null
        || selected.getFirst().file().filter(file -> !file.equals(key.path())).isPresent()
        || source != language.designSourceRevision()
        || connection != language.connectionGeneration()) return null;
    return new SolveBinding(key, connection, source, action);
  }

  private final ProviderSlot<Contributions.LevelRanges> levelRanges = new ProviderSlot<>(() -> {});
  private final ProviderSlot<Contributions.ElementPictures> pictures =
      new ProviderSlot<>(this::picturesChanged);

  @Override
  public Registration levelRanges(Contributions.LevelRanges ranges) {
    return levelRanges.publish(ranges);
  }

  public boolean hasLevelRanges() {
    requireEdt();
    return !closed && levelRanges.current != null;
  }

  /// Binds a picker to the publication that owns its queries, including their cancellation.
  public Optional<LevelRangeQuery> levelRangeQuery(Jobs.Subject address) {
    requireEdt();
    return hasLevelRanges()
        ? Optional.of(new LevelRangeQuery(Objects.requireNonNull(levelRanges.current), address))
        : Optional.empty();
  }

  /// A picker can retain this query across EDT turns. A replacement can only answer new queries.
  public final class LevelRangeQuery {
    private final Publication<Contributions.LevelRanges> publication;
    private final Jobs.Subject address;

    private LevelRangeQuery(
        Publication<Contributions.LevelRanges> publication, Jobs.Subject address) {
      this.publication = publication;
      this.address = Objects.requireNonNull(address);
    }

    /// Returns the range from this registration while it is active.
    public Optional<Contributions.ReachableLevels> range(
        Optional<Contributions.Footprint> footprint) {
      return levelRange(publication, address, footprint);
    }

    /// Drops interest in the result while the same registration still owns it.
    public void cancel(Optional<Contributions.Footprint> footprint) {
      cancelLevelRange(publication, address, footprint);
    }
  }

  /// The module's answer for a level setting, or empty when it gives none or cannot tell. A module
  /// that fails to answer is reported and treated as giving none, so a pick is never blocked by it.
  public Optional<Contributions.ReachableLevels> levelRange(
      Jobs.Subject address, Optional<Contributions.Footprint> footprint) {
    return levelRange(levelRanges.current, address, footprint);
  }

  private Optional<Contributions.ReachableLevels> levelRange(
      @Nullable Publication<Contributions.LevelRanges> publication,
      Jobs.Subject address,
      Optional<Contributions.Footprint> footprint) {
    requireEdt();
    if (closed || publication == null || publication.value == null) return Optional.empty();
    try {
      var settingsFor = services().shapes().settings();
      var settings = settingsFor.apply(address);
      var source = publication.value;
      if (closed || source == null) return Optional.empty();
      var range =
          settings.isPresent()
              ? source.levelRange(localSubject(address), footprint, settings.orElseThrow())
              : source.levelRange(localSubject(address), footprint);
      if (closed || publication.value == null || range == null || range.isEmpty())
        return Optional.empty();
      // The Engine can withdraw the binding on its reader thread while the provider answers.
      return settings.equals(settingsFor.apply(address)) ? range : Optional.empty();
    } catch (RuntimeException | LinkageError failure) {
      report(failure);
      return Optional.empty();
    }
  }

  private Jobs.Subject localSubject(Jobs.Subject address) {
    return worldFiles == null ? address : worldFiles.localSubject(address);
  }

  public void cancelLevelRange(Jobs.Subject address, Optional<Contributions.Footprint> footprint) {
    cancelLevelRange(levelRanges.current, address, footprint);
  }

  private void cancelLevelRange(
      @Nullable Publication<Contributions.LevelRanges> publication,
      Jobs.Subject address,
      Optional<Contributions.Footprint> footprint) {
    requireEdt();
    if (closed || publication == null || publication.value == null) return;
    try {
      publication.value.cancelLevelRange(localSubject(address), footprint);
    } catch (RuntimeException | LinkageError failure) {
      report(failure);
    }
  }

  @Override
  public Registration pictures(Contributions.ElementPictures source) {
    return pictures.publish(source);
  }

  /// The module's pictures for the setting `member` of a `kind` element, or empty when it doesn't
  /// picture that setting. A module that fails to answer is reported and treated as giving none, so
  /// the setting keeps its list and a picker still lists every element.
  public Optional<Function<String, Optional<Contributions.Picture>>> pictures(
      String kind, String member) {
    requireEdt();
    var publication = pictures.current;
    if (closed || publication == null) return Optional.empty();
    try {
      // The current publication keeps its value: the cleanup that clears it replaces current too.
      if (!Objects.requireNonNull(publication.value).pictures(kind, member)
          || closed
          || publication.value == null) return Optional.empty();
    } catch (RuntimeException | LinkageError failure) {
      report(failure);
      return Optional.empty();
    }
    return Optional.of(element -> picture(publication, element));
  }

  private Optional<Contributions.Picture> picture(
      Publication<Contributions.ElementPictures> publication, String element) {
    requireEdt();
    if (closed || publication.value == null) return Optional.empty();
    try {
      var picture = publication.value.picture(localName(element));
      return closed || publication.value == null || picture == null ? Optional.empty() : picture;
    } catch (RuntimeException | LinkageError failure) {
      report(failure);
      return Optional.empty();
    }
  }

  private Map<Viewport.CellRole, String> cellRoleNames = Map.of();

  @Override
  public void cellRoleNames(Map<Viewport.CellRole, String> names) {
    requireActiveEdt();
    var next = Map.copyOf(names);
    if (next.values().stream().anyMatch(String::isBlank))
      throw new IllegalArgumentException("Cell role names must not be blank.");
    cellRoleNames = next;
    refreshActionAvailability();
  }

  public Map<Viewport.CellRole, String> cellRoleNames() {
    requireEdt();
    return cellRoleNames;
  }

  /// Returns the current panes in registration order, without exposing the owned collection.
  public List<Contributions.Pane> panes() {
    requireEdt();
    return List.copyOf(panes.values());
  }

  /// Returns the current actions in registration order.
  public List<Contributions.Action> actions() {
    requireEdt();
    return List.copyOf(actions.values());
  }

  /// Returns the current inspector sections in registration order.
  public List<Contributions.InspectorSection> inspectorSections() {
    requireEdt();
    return List.copyOf(inspectorSections.values());
  }

  /// Returns the current toolbar group, if registered.
  public List<Contributions.ToolbarGroup> toolbarGroups() {
    requireEdt();
    return List.copyOf(toolbarGroups.values());
  }

  /// Returns overlay suppliers keyed by their module-local IDs. Invoke suppliers on the EDT.
  public Map<String, Supplier<Viewport.Overlay>> overlays() {
    requireEdt();
    return Collections.unmodifiableMap(new LinkedHashMap<>(overlays));
  }

  /// Returns profile sources keyed by their module-local IDs, in registration order.
  public Map<String, ProfileSource> profiles() {
    requireEdt();
    return Collections.unmodifiableMap(new LinkedHashMap<>(profiles));
  }

  /// Follows live contribution changes, including context close. The host removes its listener
  /// before unmounting; callbacks run synchronously on the EDT.
  public Registration onContributionsChanged(Runnable listener) {
    return subscribe(contributionListeners, listener);
  }

  /// Follows the publication and withdrawal of element pictures, which is how an open form learns
  /// that it has to ask for them again. Callbacks run on the EDT, inside the module's own call.
  public Registration onPicturesChanged(Runnable listener) {
    return subscribe(pictureListeners, listener);
  }

  /// Follows module requests to reevaluate actions without reconciling its contributions.
  public Registration onActionAvailabilityChanged(Runnable listener) {
    return subscribe(availabilityListeners, listener);
  }

  /// Follows requests to open the preview's contributed profile.
  public Registration onProfileRequested(Runnable listener) {
    return subscribe(profileRequests, listener);
  }

  private Registration subscribe(List<Runnable> listeners, Runnable listener) {
    requireActiveEdt();
    listeners.add(Objects.requireNonNull(listener));
    return () -> {
      requireEdt();
      listeners.remove(listener);
    };
  }

  /// Whether this module has released its context, including an early module-requested close.
  public boolean isClosed() {
    requireEdt();
    return closed;
  }

  @Override
  public Workspace.Selection selection() {
    requireActiveEdt();
    return selection;
  }

  @Override
  public Workspace.Findings findings() {
    requireActiveEdt();
    return findings;
  }

  @Override
  public Workspace.Camera camera() {
    requireActiveEdt();
    return camera;
  }

  @Override
  public SiteFiles siteFiles() {
    requireActiveEdt();
    return siteFiles;
  }

  @Override
  public Jobs jobs() {
    requireActiveEdt();
    var jobs = services().jobs();
    return worldFiles == null ? jobs : worldFiles.jobs(jobs);
  }

  @Override
  public ProposedEdits proposedEdits() {
    requireActiveEdt();
    return services().edits();
  }

  @Override
  public Tokens tokens() {
    requireActiveEdt();
    return tokens;
  }

  @Override
  public Controls controls() {
    requireActiveEdt();
    return controls;
  }

  @Override
  public Background background() {
    requireActiveEdt();
    return background;
  }

  @Override
  public void close() {
    requireEdt();
    if (closed) {
      return;
    }
    closed = true;
    try {
      controls.close();
    } catch (RuntimeException | LinkageError failure) {
      report(failure);
    }

    try {
      for (var registration : List.copyOf(owned)) {
        try {
          registration.close();
        } catch (RuntimeException | LinkageError failure) {
          report(failure);
        }
      }
      try {
        services().owner().close();
      } catch (RuntimeException | LinkageError failure) {
        report(failure);
      }
      executor.shutdownNow();
    } finally {
      panes.clear();
      actions.clear();
      solveBinding = null;
      inspectorSections.clear();
      toolbarGroups.clear();
      overlays.clear();
      profiles.clear();
      ids.clear();
      owned.clear();
      selectionSource = null;
      cameraSource = null;
      services = null;
      contributionsChanged();
      contributionListeners.clear();
      pictureListeners.clear();
      availabilityListeners.clear();
      profileRequests.clear();
      reportFailure = null;
    }
  }

  /// The one action namespace shared by contribution presentation and authoring tool activation.
  public static String actionId(String componentId, String localId) {
    return qualified(componentId, ACTION) + validId(localId);
  }

  /// The id of a tool a component contributes to the viewport.
  public static String toolId(String componentId, String localId) {
    return qualified(componentId, TOOL) + localId;
  }

  /// The id of the action that opens a pane a component contributes.
  public static String paneActionId(String componentId, String localId) {
    return qualified(componentId, PANE) + localId;
  }

  /// Whether `id` is in the namespace of what components contribute.
  public static boolean contributed(String id) {
    return id.startsWith(PREFIX);
  }

  /// The component an id from this namespace names, as the id spells it, or empty for an id from
  /// anywhere else. A component id can hold dots, so the kind that follows it ends it, not a dot.
  public static Optional<String> contributor(String id) {
    if (!contributed(id)) return Optional.empty();
    var rest = id.substring(PREFIX.length());
    int cut = -1;
    for (var kind : List.of(ACTION, TOOL, PANE)) {
      int at = rest.indexOf(kind);
      if (at > 0 && (cut < 0 || at < cut)) cut = at;
    }
    return cut < 0 ? Optional.empty() : Optional.of(rest.substring(0, cut));
  }

  private static String qualified(String componentId, String kind) {
    return PREFIX + componentId.replace('_', '-') + kind;
  }

  private <T> Registration contribute(Map<String, T> collection, String id, T value) {
    reserve(id);
    collection.put(id, value);
    var registration =
        new CleanupRegistration(() -> {
          // An id can be registered again without a new Solve publication.
          if (value instanceof Contributions.Action
              && solveBinding != null
              && id.equals(solveBinding.action())) solveBinding = null;
          collection.remove(id);
          ids.remove(id);
          contributionsChanged();
        });
    contributionsChanged();
    return registration;
  }

  private static String validId(String id) {
    Objects.requireNonNull(id);
    if (!CONTRIBUTION_ID.matcher(id).matches()) {
      throw new IllegalArgumentException("Contribution IDs use lower-case dotted words: " + id);
    }
    return id;
  }

  private void reserve(String id) {
    validId(id);
    if (!ids.add(id)) throw new IllegalArgumentException("Duplicate module contribution ID: " + id);
  }

  private void contributionsChanged() {
    notifyListeners(contributionListeners);
  }

  private void picturesChanged() {
    contributionsChanged();
    notifyListeners(pictureListeners);
  }

  private void notifyListeners(List<Runnable> listeners) {
    for (var listener : List.copyOf(listeners)) {
      try {
        listener.run();
      } catch (RuntimeException | LinkageError failure) {
        report(failure);
      }
    }
  }

  private Registration invalidations(Runnable callback, Function<Runnable, Runnable> subscribe) {
    return follow(
        (Void ignored) -> callback.run(),
        deliver -> subscribe.apply(() -> deliver.accept(null))::run);
  }

  private <T> Registration follow(
      Consumer<T> callback, Function<Consumer<T>, Registration> subscribe) {
    var registration = new ListenerRegistration<>(Objects.requireNonNull(callback));
    try {
      var upstream = Objects.requireNonNull(subscribe.apply(registration::accept));
      if (registration.disposed) {
        upstream.close();
      } else {
        registration.upstream = upstream;
      }
      return registration;
    } catch (RuntimeException | Error failure) {
      registration.close();
      throw failure;
    }
  }

  private void report(Throwable failure) {
    LoggerFactory.getLogger(ModuleContext.class)
        .error("{}: extension update failed", componentId, TraceOnly.of(failure));
    var reporter = reportFailure;
    if (reporter != null) {
      try {
        reporter.accept(
            new Notice(
                (componentId.isEmpty()
                        ? "The extension"
                        : Character.toUpperCase(componentId.charAt(0)) + componentId.substring(1))
                    + " couldn’t update Studio. Reopen the site to try again.",
                ExtensionCalls.details(failure)));
      } catch (RuntimeException | LinkageError reportingFailure) {
        LoggerFactory.getLogger(ModuleContext.class)
            .warn("Cannot report module failure", TraceOnly.of(reportingFailure));
      }
    }
  }

  private void requireOpen() {
    if (closed) {
      throw new IllegalStateException("This extension has closed");
    }
  }

  private void requireActiveEdt() {
    requireEdt();
    requireOpen();
  }

  private static void requireEdt() {
    if (!EventQueue.isDispatchThread()) {
      throw new IllegalStateException("Module registrations and UI services require the EDT");
    }
  }

  // close() drops the services below. Each entry point refuses a closed context before using one.
  private Services services() {
    return Objects.requireNonNull(services);
  }

  private Workspace.Selection selectionSource() {
    return Objects.requireNonNull(selectionSource);
  }

  private Workspace.Camera cameraSource() {
    return Objects.requireNonNull(cameraSource);
  }

  private Path readRoot() throws IOException {
    requireOpen();
    if (EventQueue.isDispatchThread()) {
      throw new IllegalStateException("Blocking site reads require a background thread");
    }
    synchronized (this) {
      if (resolvedRoot == null) {
        var canonical = siteRoot.toRealPath();
        SitePath.observe(canonical, Path.of(""));
        resolvedRoot = canonical;
      }
      return resolvedRoot;
    }
  }

  private static Path relativePath(String name) {
    Objects.requireNonNull(name);
    if (name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
      throw new IllegalArgumentException("Use a slash-separated site-relative path");
    }
    var relative = Path.of(name);
    if (relative.isAbsolute()) {
      throw new IllegalArgumentException("An absolute site path is not allowed");
    }
    for (var segment : relative) {
      if (segment.toString().equals("..")) {
        throw new IllegalArgumentException("A site path cannot escape its root");
      }
    }
    return relative.normalize();
  }

  private Path confined(Path root, String name) throws IOException {
    var target = root.resolve(relativePath(name)).toRealPath();
    if (!target.startsWith(root)) {
      throw new IllegalArgumentException("A site symlink cannot escape its root");
    }
    return target;
  }

  private Path readableFile(Path root, String name) throws IOException {
    var target = readablePath(root, name);
    if (target.equals(root)) throw new IOException("A site file is required");
    return target;
  }

  private Path readablePath(Path root, String name) throws IOException {
    var target = confined(root, name);
    var requested = relativePath(name);
    var resolved = root.relativize(target);
    checkPrivateDirectory(requested);
    checkPrivateDirectory(resolved);
    if (solverStore(requested) || solverStore(resolved)) {
      if (!requested.equals(resolved))
        throw new IllegalArgumentException("Links to or from a solver store are not readable.");
      if (resolved.getNameCount() == 5 && Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS))
        throw new IllegalArgumentException("A solver store cannot contain a nested directory.");
    }
    return target;
  }

  private static boolean dataPath(Path relative) {
    return relative.getName(0).toString().equalsIgnoreCase("data");
  }

  private SitePath.@Nullable Observation readableData(Path root, String name) throws IOException {
    var observed = observeData(root, relativePath(name));
    if (observed != null && !observed.attributes().isRegularFile())
      throw new IOException("A site file is required: " + name);
    return observed;
  }

  private SitePath.@Nullable Observation observeData(Path root, Path relative) throws IOException {
    if (!dataPath(relative)) return null;
    if (SitePath.caseVariant(relative)) throw new NoSuchFileException(relative.toString());
    checkPrivateDirectory(relative);
    if (solverStore(relative)) readablePath(root, relative.toString());
    var observed = SitePath.observe(root, relative);
    if (observed == null) throw new NoSuchFileException(relative.toString());
    if (solverStore(relative)
        && relative.getNameCount() == 5
        && observed.attributes().isDirectory())
      throw new IllegalArgumentException("A solver store cannot contain a nested directory.");
    return observed;
  }

  private void checkPrivateDirectory(Path path) {
    checkPrivateDirectory(path, componentId);
  }

  static void checkPrivateDirectory(Path path, String componentId) {
    if (path.getNameCount() < 2) return;
    var root = path.getName(0).toString();
    var directory = path.getName(1).toString();
    if ((".ae".equalsIgnoreCase(root)
            && (directory.equalsIgnoreCase("components")
                || directory.equalsIgnoreCase("jobs")
                || directory.equalsIgnoreCase("stores")))
        || (solverStore(path)
            && (path.getNameCount() < 3
                || path.getNameCount() > 5
                || !componentId.equals(path.getName(2).toString())))) {
      throw new IllegalArgumentException("This component directory is not readable.");
    }
  }

  static boolean solverStore(Path path) {
    return path.getNameCount() >= 2
        && "data".equalsIgnoreCase(path.getName(0).toString())
        && "stores".equalsIgnoreCase(path.getName(1).toString());
  }

  static IOException storeAccessFailure(Path path, AccessDeniedException denied) {
    if (!solverStore(path)) return denied;
    String relative = path.toString().replace(path.getFileSystem().getSeparator(), "/");
    return new IOException("Studio can’t read " + relative + ". Check the folder’s permissions.");
  }

  private String readUtf8(Path target, String file, int maxChars) throws IOException {
    if (target.equals(resolvedRoot)) throw new IOException("A site file is required");
    // The target is a file inside the site, so it has a parent.
    try (var directory = openDirectory(Objects.requireNonNull(target.getParent()));
        var channel = openFile(directory, target)) {
      var text = decodeUtf8(channel, file, maxChars);
      requireOpen();
      return text;
    }
  }

  static String decodeUtf8(ReadableByteChannel channel, String file, int maxChars)
      throws IOException {
    var decoder = StandardCharsets.UTF_8.newDecoder();
    var bytes = ByteBuffer.allocate(8192);
    bytes.limit(0);
    var units = CharBuffer.allocate(Math.clamp(1L + maxChars, 2, 8192));
    var text = new StringBuilder();
    boolean eof = false;
    while (true) {
      int remaining = maxChars - text.length();
      units.clear().limit(Math.min(units.capacity() - 1, remaining) + 1);
      var result = decoder.decode(bytes, units, eof);
      int count = units.position();
      // Enough valid text to refuse takes precedence over malformed input past the probe.
      if (count > remaining) throw exceedsDisplayLimit(file, maxChars);
      if (result.isError()) result.throwException();
      if (result.isOverflow() && count == remaining && units.hasRemaining()) {
        // UTF-8 decoders emit a supplementary character atomically; validate that pair when only
        // one probe unit fits so a malformed sequence is not mistaken for extra text.
        var pair = decoder.decode(bytes, units.clear().limit(2), eof);
        if (units.position() == 0) pair.throwException();
        throw exceedsDisplayLimit(file, maxChars);
      }
      text.append(units.array(), 0, count);
      if (result.isUnderflow()) {
        if (eof) return text.toString();
        bytes.compact();
        eof = channel.read(bytes) == -1;
        bytes.flip();
      }
    }
  }

  static IOException exceedsDisplayLimit(String file, int maxChars) {
    return new IOException(file + " exceeds the display limit of " + maxChars + " characters.");
  }

  private String relative(Path root, Path path) {
    return root.relativize(path).toString().replace(path.getFileSystem().getSeparator(), "/");
  }

  private abstract class OwnedRegistration implements Registration {
    volatile boolean disposed;

    OwnedRegistration() {
      owned.add(this);
    }

    @Override
    public final void close() {
      requireEdt();
      if (disposed) {
        return;
      }
      disposed = true;
      owned.remove(this);
      dispose();
    }

    abstract void dispose();
  }

  private Map<String, List<String>> hostPicks(Map<String, List<String>> picks) {
    if (worldFiles == null) return picks;
    // The worker submits fields in the order requested by the module.
    var translated = new LinkedHashMap<String, List<String>>();
    picks.forEach((field, ids) ->
        translated.put(Objects.requireNonNull(field), ids.stream().map(this::qualified).toList()));
    return translated;
  }

  private Viewport.Finished localFinished(Viewport.Finished finished) {
    if (worldFiles == null) return finished;
    return new Viewport.Finished(
        finished.points(),
        localSelection(finished.before()),
        localSelection(finished.after()),
        finished
            .design()
            .map(design -> new Viewport.DesignText(localPath(design.file()), design.text())));
  }

  private final class OwnedTool extends OwnedRegistration implements Viewport.ToolRegistration {
    private final String id;
    private Viewport.@Nullable ToolRegistration source;

    OwnedTool(String id, Viewport.ToolRegistration source) {
      this.id = id;
      this.source = source;
    }

    @Override
    public Optional<String> unavailableReason() {
      requireActiveEdt();
      if (disposed) throw new IllegalStateException("This tool registration is closed");
      return Objects.requireNonNull(source).unavailableReason();
    }

    @Override
    public void requestActivation() {
      requireActiveEdt();
      if (disposed) throw new IllegalStateException("This tool registration is closed");
      Objects.requireNonNull(source).requestActivation();
    }

    @Override
    public void requestActivation(Map<String, List<String>> picks) {
      requireActiveEdt();
      if (disposed) throw new IllegalStateException("This tool registration is closed");
      Objects.requireNonNull(source).requestActivation(hostPicks(picks));
    }

    @Override
    public Registration listenFinished(Consumer<Viewport.Finished> listener) {
      requireActiveEdt();
      if (disposed) throw new IllegalStateException("This tool registration is closed");
      var host = Objects.requireNonNull(source);
      return follow(
          Objects.requireNonNull(listener),
          callback -> host.listenFinished(finished -> callback.accept(localFinished(finished))));
    }

    @Override
    void dispose() {
      var registration = Objects.requireNonNull(source);
      source = null;
      ids.remove(id);
      try {
        registration.close();
      } finally {
        contributionsChanged();
      }
    }
  }

  private final class CleanupRegistration extends OwnedRegistration {
    private @Nullable Runnable cleanup;

    CleanupRegistration(Runnable cleanup) {
      this.cleanup = cleanup;
    }

    @Override
    void dispose() {
      var remove = Objects.requireNonNull(cleanup);
      cleanup = null;
      remove.run();
    }
  }

  /// An EDT-owned view of one provider registration. Holding it across replacement or removal does
  /// not retain the retired provider.
  public static final class Publication<T> {
    private @Nullable T value;

    private Publication(T value) {
      this.value = value;
    }

    /// Returns the published value while its registration is active. Call on the EDT.
    public Optional<T> value() {
      requireEdt();
      return Optional.ofNullable(value);
    }
  }

  private final class ProviderSlot<T> {
    private final Runnable changed;
    private @Nullable Publication<T> current;
    private @Nullable Registration handle;

    ProviderSlot(Runnable changed) {
      this.changed = changed;
    }

    Registration publish(T value) {
      requireActiveEdt();
      var next = new Publication<>(Objects.requireNonNull(value));
      var previous = handle;
      var registration =
          new CleanupRegistration(() -> {
            next.value = null;
            if (current == next) {
              current = null;
              handle = null;
              changed.run();
            }
          });
      // Retire the old publication before listeners see the replacement, even for the same value.
      current = next;
      handle = registration;
      if (previous != null) previous.close();
      changed.run();
      return registration;
    }
  }

  private final class ListenerRegistration<T> extends OwnedRegistration {
    private @Nullable Consumer<T> callback;
    private @Nullable Registration upstream;

    ListenerRegistration(Consumer<T> callback) {
      this.callback = callback;
    }

    void accept(T value) {
      if (!EventQueue.isDispatchThread()) {
        if (!disposed && !closed) {
          EventQueue.invokeLater(() -> accept(value));
        }
        return;
      }
      if (!disposed && !closed) {
        ExtensionCalls.run(
            componentId, "change listener", () -> Objects.requireNonNull(callback).accept(value));
      }
    }

    @Override
    void dispose() {
      callback = null;
      var remove = upstream;
      upstream = null;
      if (remove != null) {
        remove.close();
      }
    }
  }

  // Boxes what the work returned, which may itself be null.
  private record Done<T extends @Nullable Object>(T value) {}

  private final class Task<T extends @Nullable Object> extends OwnedRegistration {
    private @Nullable Callable<T> work;
    private @Nullable Consumer<T> success;
    private @Nullable Consumer<Throwable> failure;
    private @Nullable FutureTask<Void> future;
    private @Nullable Done<T> result;
    private @Nullable Throwable error;

    Task(Callable<T> work, Consumer<T> success, Consumer<Throwable> failure) {
      this.work = work;
      this.success = success;
      this.failure = failure;
      future =
          new FutureTask<>(() -> {
            runWork();
            return null;
          });
    }

    private void runWork() {
      Callable<T> callable;
      synchronized (this) {
        if (disposed) {
          return;
        }
        callable = Objects.requireNonNull(work);
        work = null;
      }
      Done<T> value = null;
      Throwable problem = null;
      try {
        value = new Done<>(callable.call());
      } catch (Throwable caught) {
        problem = caught;
      }
      synchronized (this) {
        if (disposed || closed) {
          return;
        }
        result = value;
        error = problem;
      }
      EventQueue.invokeLater(this::deliver);
    }

    private void deliver() {
      if (disposed || closed) {
        return;
      }
      try {
        if (error == null) {
          ExtensionCalls.run(
              componentId,
              "background result",
              () -> Objects.requireNonNull(success).accept(Objects.requireNonNull(result).value()));
        } else {
          ExtensionCalls.report(componentId, "background work", error);
          ExtensionCalls.run(
              componentId,
              "background failure",
              () -> Objects.requireNonNull(failure).accept(Objects.requireNonNull(error)));
        }
      } finally {
        close();
      }
    }

    @Override
    synchronized void dispose() {
      work = null;
      success = null;
      failure = null;
      result = null;
      error = null;
      var cancel = Objects.requireNonNull(future);
      future = null;
      cancel.cancel(true);
    }
  }
}
