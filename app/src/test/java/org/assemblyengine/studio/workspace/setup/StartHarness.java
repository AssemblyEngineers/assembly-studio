package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractButton;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.FakeAe;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.assemblyengine.studio.contracts.ServerKey;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.FileBrowser;

/// The way from a server to a site with its machine in a temporary folder: a stand-in `ae`, a
/// configuration folder of its own, an editor that confirms or declines the change to
/// `servers.json` as the test says, and choosers that answer what the test gave them.
///
/// Nothing here reaches a real server, a real `servers.json` or Studio's real configuration folder.
public final class StartHarness {
  // A synthetic key, in the shape the schema gives a key.
  public static final String KEY = "c3RhcnQta2V5LWZvci10ZXN0cy1vbmx5";

  final Path root;
  final Path config;
  final Path sites;
  final Path servers;
  public final StudioPreferences preferences;
  public final FakeAe ae;
  public final List<Path> opened = new CopyOnWriteArrayList<>();
  final List<String> edits = new CopyOnWriteArrayList<>();
  final Journey journey;
  final StartFromServer wizard;
  volatile boolean confirm = true;
  volatile boolean closed;
  volatile Path chosenFile;
  volatile Path chosenFolder;

  /// @param withServer whether `servers.json` lists a server called `main` already
  public StartHarness(Path root, boolean withServer) throws Exception {
    this(root, withServer, false);
  }

  /// @param listsSite whether the server already lists the folder the tests give the new site
  StartHarness(Path root, boolean withServer, boolean listsSite) throws Exception {
    this(root, withServer, listsSite, Theme.DARK);
  }

  StartHarness(Path root, boolean withServer, boolean listsSite, Theme theme) throws Exception {
    this(root, withServer, listsSite, theme, new FakeAe(root.resolve("bin")), null);
  }

  StartHarness(Path root, FakeAe ae, Journey.Editor editor) throws Exception {
    this(root, false, false, Theme.DARK, ae, editor);
  }

  /// Gives the journey this engine, for tests outside the start package.
  public void useEngine(Engine engine) {
    journey.engine = engine;
  }

  /// The pinned legacy Engine still exercises its real terrain reader against a separate fixture.
  public void useLegacyProbe(Path legacy, Engine engine) {
    var probe = StarterProbe.local();
    journey.starterProbe = (ignored, site, query) -> probe.read(engine, legacy, query);
  }

  /// Makes the journey's starter probe fail with this error, for tests outside the start package.
  public void failStarterProbe(Supplier<? extends IOException> failure) {
    journey.starterProbe =
        (engine, site, query) -> {
          throw failure.get();
        };
  }

  private StartHarness(
      Path root,
      boolean withServer,
      boolean listsSite,
      Theme theme,
      FakeAe ae,
      Journey.Editor editor)
      throws Exception {
    this.root = root;
    this.config = Files.createDirectories(root.resolve("config"));
    this.sites = Files.createDirectories(root.resolve("sites"));
    this.servers = config.resolve("servers.json");
    this.preferences = new StudioPreferences(config.resolve("preferences.properties"));
    this.ae = ae;
    if (withServer) {
      Files.writeString(
          servers,
          "{\"main\":{\"key\":\""
              + KEY
              + "\",\"port\":25575,\"sandbox\":true,\"sites\":[\""
              + root.resolve("elsewhere").toAbsolutePath()
              + "\""
              + (listsSite ? ",\"" + sites.toRealPath().resolve("harbor") + "\"" : "")
              + "]}}\n");
    }
    FileBrowser browser =
        new FileBrowser() {
          public Optional<Path> folder(Component parent, String title, String result, Path start) {
            return Optional.ofNullable(chosenFolder);
          }

          public Optional<Path> file(
              Component parent, String title, String result, Path start, String extension) {
            return Optional.ofNullable(chosenFile);
          }
        };
    var engine = Engine.of(ae.executable());
    var made = new AtomicReference<StartFromServer>();
    var held = new AtomicReference<Journey>();
    onEdt(() -> {
      StudioTheme.install(theme);
      var journey =
          new Journey(
              preferences,
              editor == null ? this::edit : editor,
              browser,
              () -> Optional.of(engine),
              opened::add);
      held.set(journey);
      var wizard = new StartFromServer(journey);
      wizard.onClose(() -> closed = true);
      made.set(wizard);
      wizard.begin();
    });
    this.journey = held.get();
    this.wizard = made.get();
    // Discovery refreshes the current step. Let it settle before driving any of the steps.
    await("engine discovery", () -> !journey.searching);
  }

  /// Closes the wizard and waits for its accepted writes on the test thread.
  public void close() throws Exception {
    onEdt(wizard::close);
    awaitSiteLocation();
    await("the engine command to finish", () -> !journey.running());
    // The EDT has accepted writes from discovery, closing the site state and command completion.
    CompletableFuture.allOf(preferences.flushWrites(), SiteStateStore.flushWrites())
        .get(20, TimeUnit.SECONDS);
  }

  // ---- the editor of servers.json: confirms or declines, as the person would ----

  private void edit(
      Component parent,
      ServersFile file,
      ServerEditPanel.Mode mode,
      Server selected,
      String newSite,
      Consumer<ServersFile.Plan> written) {
    edits.add(mode + " " + newSite);
    if (!confirm) return;
    try {
      var plan =
          mode.addsFolder()
              ? file.addSite(selected.name(), newSite)
              : file.add(new Server("main", 25575, true, List.of(newSite), new ServerKey(KEY)));
      assertTrue(plan.valid(), plan.problems().toString());
      plan.write();
      written.accept(plan);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  // ---- driving the screens ----

  public static void onEdt(Runnable task) throws Exception {
    if (SwingUtilities.isEventDispatchThread()) task.run();
    else SwingUtilities.invokeAndWait(task);
  }

  public static <T> T onEdt(Supplier<T> task) throws Exception {
    var result = new AtomicReference<T>();
    onEdt(() -> result.set(task.get()));
    return result.get();
  }

  public <T extends Component> T find(Class<T> type, String name) {
    var found = find(wizard, type, name);
    if (found == null) throw new AssertionError("no " + type.getSimpleName() + " named " + name);
    return found;
  }

  static <T extends Component> T find(Container root, Class<T> type, String name) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child) && name.equals(child.getName())) return type.cast(child);
      if (child instanceof Container nested) {
        var found = find(nested, type, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  public void click(String name) throws Exception {
    onEdt(() -> {
      var button = find(AbstractButton.class, name);
      assertTrue(pressable(button), name + " is enabled");
      button.doClick();
    });
    await("the server file check", () -> !journey.checkingServer());
    awaitSiteLocation();
  }

  /// What the dialog's main button says.
  String wizardNextLabel() throws Exception {
    return onEdt(() -> find(AbstractButton.class, "startNext").getText());
  }

  /// Whether the button can be pressed now: enabled, and not blocked for a reason.
  boolean enabled(String name) throws Exception {
    return onEdt(() -> pressable(find(AbstractButton.class, name)));
  }

  public static boolean pressable(AbstractButton button) {
    return button.isEnabled() && !Buttons.isBlocked(button);
  }

  public String text(String name) throws Exception {
    return onEdt(() -> find(JTextComponent.class, name).getText());
  }

  /// A text as it is now, for a condition that is already on the event thread.
  public String shown(String name) {
    return find(JTextComponent.class, name).getText();
  }

  public void set(String name, String text) throws Exception {
    onEdt(() -> find(JTextField.class, name).setText(text));
    awaitSiteLocation();
  }

  private void awaitSiteLocation() throws Exception {
    if (step() == 1) await("the site folder check", () -> !((SiteStep) wizard.step(1)).checking());
  }

  @SuppressWarnings("unchecked")
  <T> JList<T> list(String name) {
    return find(JList.class, name);
  }

  int step() throws Exception {
    return onEdt(wizard::index);
  }

  public void await(String what, BooleanSupplier condition) throws Exception {
    if (SwingUtilities.isEventDispatchThread()) {
      throw new IllegalStateException("Wait for " + what + " on the test thread");
    }
    long end = System.nanoTime() + 20_000_000_000L;
    while (System.nanoTime() < end) {
      if (onEdt(condition::getAsBoolean)) return;
      Thread.sleep(25);
    }
    var runs = new StringBuilder();
    onEdt(() -> {
      for (var run : journey.log.runs()) {
        runs.append("\n").append(run.title()).append(" ").append(run.state());
        run.lines()
            .forEach(
                line -> runs.append("\n  ").append(line.name()).append(" ").append(line.text()));
      }
    });
    throw new AssertionError("timed out waiting for " + what + runs);
  }

  /// Walks the steps with the answers a new user gives, as far as `target`.
  public void goTo(int target) throws Exception {
    for (int at = step(); at < target; at = step()) {
      switch (at) {
        case 0 -> click("startNext");
        case 1 -> {
          set("startSiteParent", sites.toString());
          set("startSiteName", "harbor");
          click("startNext");
        }
        case 2 -> {
          click("startRunInfo");
          await("the dimensions", () -> journey.dimension != null);
          click("startNext");
        }
        case 3 -> click("startNext");
        case 4 -> {
          var jar = Files.writeString(root.resolve("client.jar"), "jar");
          click("startAssetsBuild");
          set("startAssetsClient", jar.toString());
          click("startRunAssets");
          await("the archive", () -> journey.archive != null && !journey.running());
          click("startNext");
        }
        default -> throw new AssertionError("no step after " + at);
      }
      int moved = at;
      await("step " + (at + 1), () -> wizard.index() > moved);
    }
  }

  /// The folder the new site goes in, by its real path, as the Engine compares sites.
  public Path worldSettings() {
    return org.assemblyengine.studio.workspace.site.SiteScope.worldSettings(
        preferences.siteStatesDirectory(), "harbor", "main");
  }

  public Path site() throws Exception {
    return sites.toRealPath().resolve("harbor");
  }

  /// The lines of `calls.log`, in order.
  List<String> calls() throws Exception {
    return new ArrayList<>(ae.calls());
  }
}
