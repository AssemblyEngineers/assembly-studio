package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Solve everything out of date in a real window against the pinned engine: the command runs
/// through `ae solve --stale`, each result is bound to its element through `ae serve`, Accept saves
/// the set, and a second run finds nothing. Cancel solve and closing the workspace stop a running
/// solve with its worker, and the status bar follows the run's events while it runs.
class RealSolveOutOfDateWorkspaceTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String SOLVE = "solve.out-of-date";
  private static final String ACCEPT = "proposal.accept";
  private static final String UPPER =
      "\nearthwork upper {\n  areas = [\n    { box = { min = [11, -64, 11] max = [14, -56, 15] } }\n"
          + "  ]\n  replant = none\n}\n";

  @TempDir Path temporary;
  private WorkspaceView view;
  private LanguageServerSession engine;

  @AfterEach
  void dispose() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  // Plants: a binding that names the element's kind members instead of asking ae serve leaves
  // the set unacceptable; accepting only the first result of the set leaves upper unsolved, so
  // the second run is not empty.
  @Test
  void anEditedEarthworksSiteIsSolvedAcceptedAndASecondRunChangesNothing() throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var fixture = path("AE_EARTHWORKS_FIXTURE", "../assembly-earthworks/build/fixture");
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine");
    var site = temporary.resolve("site");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    site = site.toRealPath();
    // An earthwork with no solved file lowers to nothing and is never out of date, so upper is
    // added and solved first, as the builder would have done. Each earthwork's solve depends on
    // the others in the site, so grade is solved again for upper before upper can be solved.
    Files.writeString(site.resolve("upper.ae"), UPPER.strip() + "\n");
    solveAndAccept(ae, site, "grade");
    solveAndAccept(ae, site, "upper");
    open(site, ae, "earthworks", "upper");
    byte[] grade = Files.readAllBytes(site.resolve("data/solved/grade.solved"));
    byte[] upper = Files.readAllBytes(site.resolve("data/solved/upper.solved"));

    // The builder edits both earthworks in the editor, saves, and closes each file.
    edit(site, "grade.ae", "level = -60", "level = -61");
    edit(site, "upper.ae", "max = [14, -56, 15]", "max = [14, -56, 14]");
    until(
        "the engine sees both edits",
        () ->
            engine.diagnostics().stream()
                    .filter(d -> org.assemblyengine.studio.lsp.SolveStanding.of(d).needed())
                    .count()
                == 2);

    runWhenAvailable(SOLVE);
    until("open the set for review", () -> reason(ACCEPT) == null && !busy());
    var review = paneText();
    assertTrue(review.contains("Solves of 2 elements"), review);
    assertEquals(List.of("1. grade", "2. upper"), setElements(), review);
    assertArrayEquals(grade, Files.readAllBytes(site.resolve("data/solved/grade.solved")));
    assertArrayEquals(upper, Files.readAllBytes(site.resolve("data/solved/upper.solved")));

    runWhenAvailable(ACCEPT);
    until("accept the set", () -> statusText().contains("Solve accepted."));
    assertFalse(
        java.util.Arrays.equals(
            grade, Files.readAllBytes(site.resolve("data/solved/grade.solved"))),
        "grade was solved again for its new level");
    assertFalse(
        java.util.Arrays.equals(
            upper, Files.readAllBytes(site.resolve("data/solved/upper.solved"))),
        "upper was solved again for its new area");
    var accepted = files(site);

    runWhenAvailable(SOLVE);
    until(
        "find nothing out of date",
        () -> statusText().contains("Nothing is out of date. No files changed."));
    assertEquals(accepted, files(site));
  }

  // Plant: a binding that reads its solved member names from the kind rather than ae serve
  // binds solution under the wrong name, and Accept refuses the set.
  @Test
  void aChainOfLinksIsSolvedThroughTheWorkspaceInOrder() throws Exception {
    var site =
        openLinks(
            "test_link c {\n  from = b\n}\n\ntest_link a {}\n\ntest_link b {\n  from = a\n}\n",
            "c");
    runWhenAvailable(SOLVE);
    until("open the set for review", () -> reason(ACCEPT) == null && !busy());
    var review = paneText();
    assertTrue(
        review.indexOf("Linked a") < review.indexOf("Linked b")
            && review.indexOf("Linked b") < review.indexOf("Linked c"),
        review);
    runWhenAvailable(ACCEPT);
    until("accept the set", () -> statusText().contains("Solve accepted."));
    for (var element : List.of("a", "b", "c"))
      assertTrue(Files.isRegularFile(site.resolve("data/solved/" + element + ".solution")));
    runWhenAvailable(SOLVE);
    until(
        "find nothing out of date",
        () -> statusText().contains("Nothing is out of date. No files changed."));
  }

  // Plants: a solve.cancel that only cancels the wait for the design check leaves the run going;
  // progress read only when the run ends never shows the step.
  @Test
  void cancelSolveStopsTheRunningSolveAfterShowingItsProgress() throws Exception {
    var site = openLinks("test_link a {\n  hold = 60\n}\n", "a");
    assertEquals("No solve is running or waiting for the design check.", reason("solve.cancel"));
    runWhenAvailable(SOLVE);
    until(
        "show the run's progress",
        () -> statusText().contains("Solving a (element 1). 1 of 60 done."));
    var running = staleRun();
    assertNull(reason("solve.cancel"));
    SwingUtilities.invokeAndWait(() -> view.run("solve.cancel"));
    until(
        "say the run was cancelled",
        () ->
            statusText()
                .contains(
                    "Solve cancelled. No files changed. The unfinished solve of a stays in .ae/jobs."));
    for (var process : running)
      assertNotNull(process.onExit().get(10, TimeUnit.SECONDS), process.info().toString());
    assertNotNull(reason(ACCEPT), "a cancelled run opens no review");
    assertFalse(Files.exists(site.resolve("data/solved/a.solution")));
    assertEquals("No solve is running or waiting for the design check.", reason("solve.cancel"));
  }

  // Plant: a close that neither cancels the run nor interrupts the thread waiting on it keeps the
  // command and its worker solving. Either one alone stops it, through the runner's same stop.
  @Test
  void closingTheWorkspaceStopsTheRunningSolve() throws Exception {
    openLinks("test_link a {\n  hold = 60\n}\n", "a");
    runWhenAvailable(SOLVE);
    until("show the run's progress", () -> statusText().contains("1 of 60 done."));
    var running = staleRun();
    SwingUtilities.invokeAndWait(view::dispose);
    view = null;
    for (var process : running)
      assertNotNull(process.onExit().get(10, TimeUnit.SECONDS), process.info().toString());
  }

  // ---- helpers ----

  private Path openLinks(String links, String last) throws Exception {
    var ae = LinkSite.runtime().resolve("ae").toAbsolutePath().normalize();
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var site = LinkSite.create(temporary.resolve("links"), links);
    open(site, ae, "fixture.test", last);
    return site;
  }

  private void open(Path site, Path ae, String component, String element) throws Exception {
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var model = DemoSite.openLocal(site);
    engine = (LanguageServerSession) model.lsp();
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get(component)).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
        });
    WorkspaceTestSupport.awaitLoaded(view);
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    until(
        "start the engine",
        () ->
            engine.state() == LanguageServer.State.READY
                || engine.state() == LanguageServer.State.PAUSED);
    engine
        .setContext(
            LanguageContext.Change.select(LinkSite.SNAPSHOT.substring(0, 12)),
            LanguageContext.Change.select(LinkSite.REGISTRY.substring(0, 12)))
        .get(60, TimeUnit.SECONDS);
    until(
        "publish " + element,
        () -> engine.elements().stream().anyMatch(e -> e.name().equals(element)));
  }

  /// The running `ae solve --stale` command and everything it started.
  private static List<ProcessHandle> staleRun() {
    var command =
        ProcessHandle.current()
            .descendants()
            .filter(p -> p.info().commandLine().orElse("").contains("--stale"))
            .toList();
    assertEquals(1, command.size(), "one solve command runs");
    var all = new java.util.ArrayList<>(command);
    all.addAll(command.getFirst().descendants().toList());
    assertTrue(all.size() >= 2, "the command and its worker: " + all);
    return all;
  }

  /// Opens a design file, makes one edit, saves it and closes it, as Accept needs.
  private void edit(Path site, String file, String from, String to) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of(file), 1, 1));
    until(
        "open " + file,
        () ->
            ui(() -> {
              var source = ExtensionUiFixture.currentEditor(view.editorPanel());
              return source != null
                  && view.editorPanel().hasTab(Path.of(file))
                  && source.getText().contains(from);
            }));
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      int at = source.getText().indexOf(from);
      source.replaceRange(to, at, at + from.length());
    });
    SwingUtilities.invokeAndWait(() -> view.run("file.save"));
    until(
        "save " + file,
        () ->
            Files.readString(site.resolve(file)).contains(to)
                && !ui(() -> view.editorPanel().dirty()));
    SwingUtilities.invokeAndWait(() -> view.run("file.close-tab"));
    until("close " + file, () -> !ui(() -> view.editorPanel().hasTab(Path.of(file))));
  }

  /// Solves one element with the real command and accepts its result with Studio's acceptance.
  private void solveAndAccept(Path ae, Path site, String element) throws Exception {
    var process =
        new ProcessBuilder(
                ae.toString(),
                "--json",
                "solve",
                element,
                "--component",
                "earthworks",
                "--solver",
                "earthwork",
                "--snapshot",
                LinkSite.SNAPSHOT.substring(0, 8),
                "--registry",
                LinkSite.REGISTRY.substring(0, 8))
            .directory(site.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    String output;
    try {
      output = new String(process.getInputStream().readAllBytes());
      assertTrue(process.waitFor(180, TimeUnit.SECONDS));
    } finally {
      process.destroyForcibly();
    }
    var last = Json.object(Json.parse(output.strip().lines().reduce((a, b) -> b).orElseThrow()));
    assertEquals("finished", last.get("event"), output);
    var result = org.assemblyengine.studio.serve.JobClient.Result.ofStandalone(last.get("result"));
    var proposal =
        org.assemblyengine.studio.proposal.Proposal.open(
            temporary.resolve("setup-" + element), site);
    new org.assemblyengine.studio.proposal.SolverAcceptance(site)
        .accept(
            new org.assemblyengine.studio.proposal.SolverOffer.Request(
                result.job(),
                "earthworks",
                new org.assemblyengine.studio.serve.JobClient.Binding(
                    element + ".ae", element, java.util.Set.of("solved")),
                result),
            new org.assemblyengine.studio.proposal.SolverAcceptance.Host() {
              public boolean current() {
                return true;
              }

              public org.assemblyengine.studio.proposal.SolverAcceptance.Buffer buffer(Path p) {
                return null;
              }

              public String checkpoint() throws java.io.IOException {
                return proposal.checkpointBeforeSolve();
              }

              public void checkpointRolledBack(String before) throws java.io.IOException {
                proposal.checkpointRolledBack(before);
              }

              public void checkpointAccepted(
                  List<org.assemblyengine.studio.proposal.SolverOffer> accepted)
                  throws java.io.IOException {
                proposal.checkpointAcceptedSolve(accepted);
              }
            });
    assertTrue(Files.isRegularFile(site.resolve("data/solved/" + element + ".solved")));
  }

  private static Path path(String variable, String fallback) {
    return Path.of(System.getenv().getOrDefault(variable, ROOT.resolve(fallback).toString()));
  }

  private static Map<String, String> files(Path site) throws Exception {
    var state = new TreeMap<String, String>();
    try (var paths = Files.walk(site)) {
      for (var p : paths.filter(Files::isRegularFile).toList()) {
        var name = site.relativize(p).toString();
        if (!name.startsWith(".ae/"))
          state.put(name, java.util.HexFormat.of().formatHex(Files.readAllBytes(p)));
      }
    }
    return state;
  }

  private interface Condition {
    boolean holds() throws Exception;
  }

  private void until(String stage, Condition condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (!condition.holds()) {
      if (System.nanoTime() > deadline)
        throw new AssertionError(
            "Timed out waiting to "
                + stage
                + ". Status: "
                + statusText()
                + ". Solve: "
                + reason(SOLVE)
                + ". Accept: "
                + reason(ACCEPT)
                + ". Diagnostics: "
                + engine.diagnostics());
      Thread.sleep(20);
    }
  }

  private <T> T ui(java.util.function.Supplier<T> read) throws Exception {
    var out = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> out.set(read.get()));
    return out.get();
  }

  private boolean busy() throws Exception {
    return ui(() -> view.proposals().busy());
  }

  private String reason(String id) throws Exception {
    return view == null ? null : ui(() -> view.unavailableReason(id));
  }

  private void runWhenAvailable(String id) throws Exception {
    until(
        "run " + id,
        () ->
            ui(() -> {
              if (view.unavailableReason(id) != null) return false;
              view.run(id);
              return true;
            }));
  }

  private String statusText() throws Exception {
    if (view == null) return "";
    return ui(() -> {
      var text = new StringBuilder();
      collect(view.statusBar(), text);
      return text.toString();
    });
  }

  private String paneText() throws Exception {
    return ui(() -> {
      var text = new StringBuilder();
      collect(view.proposals().pane(), text);
      return text.toString();
    });
  }

  /// The elements the open review set lists, in its order.
  private List<String> setElements() throws Exception {
    return ui(() -> {
      var found = new java.util.ArrayList<String>();
      setElements(view.proposals().pane(), found);
      return found;
    });
  }

  private static void setElements(Component root, List<String> found) {
    if ("reviewSetElement".equals(root.getName()) && root instanceof JLabel label)
      found.add(label.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) setElements(child, found);
  }

  private static void collect(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof javax.swing.text.JTextComponent area && !area.getText().isEmpty())
      text.append(area.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, text);
  }
}
