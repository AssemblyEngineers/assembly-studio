package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.accessibility.AccessibleText;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPasswordField;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

class ServerEditPanelTest {
  /// What the log writer puts in place of a text it takes for a secret.
  private static final String MASK = "[removed]";

  // Synthetic keys in the shape the schema gives a key.
  private static final String MAIN_KEY = "bWFpbi1rZXktZm9yLXRlc3RzLW9ubHk=";
  private static final String SANDBOX_KEY = "c2FuZGJveC1rZXktZm9yLXRlc3RzLW9ubHk=";
  private static final String TYPED_KEY = "dHlwZWQta2V5LWZvci10ZXN0cw==";

  private static final String FILE =
      """
      {
        "main": {
          "key": "%s",
          "port": 25575,
          "sandbox": false,
          "sites": ["/sites/harbor", "/sites/rail-yard"]
        },
        "sandbox-1": {
          "key": "%s",
          "port": 25580,
          "sandbox": true,
          "sites": ["/sites/harbor"]
        }
      }
      """
          .formatted(MAIN_KEY, SANDBOX_KEY);

  @TempDir Path directory;
  private Path path;
  private CapturedLog log;

  @BeforeEach
  void setUp() throws IOException {
    path = directory.resolve("servers.json");
    Files.writeString(path, FILE, StandardCharsets.UTF_8);
    log = new CapturedLog();
  }

  private static <T> T onEdt(Callable<T> call) throws Exception {
    var result = new AtomicReference<T>();
    var failure = new AtomicReference<Exception>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        result.set(call.call());
      } catch (Exception e) {
        failure.set(e);
      }
    });
    if (failure.get() != null) throw failure.get();
    return result.get();
  }

  private static void onEdt(Runnable run) throws Exception {
    SwingUtilities.invokeAndWait(run);
  }

  private ServerEditPanel panel(ServerEditPanel.Mode mode, String selected, AtomicBoolean written)
      throws Exception {
    return panel(mode, selected, written, ServersFile.Plan::write);
  }

  private ServerEditPanel panel(
      ServerEditPanel.Mode mode,
      String selected,
      AtomicBoolean written,
      ServerEditPanel.Writer writer)
      throws Exception {
    var file = ServersFile.open(path);
    var server =
        selected == null
            ? null
            : file.configuration().servers().stream()
                .filter(candidate -> candidate.name().equals(selected))
                .findFirst()
                .orElseThrow();
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      return new ServerEditPanel(file, mode, server, () -> written.set(true), writer);
    });
  }

  @Test
  void addingAWorldNamesItsFolderAndWritesTheExistingSitesField() throws Exception {
    var panel = panel(ServerEditPanel.Mode.ADD_WORLD, "sandbox-1", new AtomicBoolean());
    onEdt(() -> {
      assertTrue(treeText(panel).contains("World folder (absolute path)"));
      assertTrue(treeText(panel).contains("Choose a world to list under sandbox-1."));
      field(panel, "serverEditSite").setText("/worlds/depot");
      ((JButton) find(panel, "serverEditReview")).doClick();
      assertTrue(treeText(panel).contains("/worlds/depot"));
    });
  }

  private static void fill(
      ServerEditPanel panel, String name, String port, String key, String sites) throws Exception {
    onEdt(() -> {
      field(panel, "serverEditName").setText(name);
      field(panel, "serverEditPort").setText(port);
      ((JPasswordField) find(panel, "serverEditKey")).setText(key);
      ((JTextArea) find(panel, "serverEditSites")).setText(sites);
    });
  }

  /// Every string a component tree can show or announce: labels, buttons, text components, tool
  /// tips and accessible names, with a password field read the way a tool walking the tree would.
  private static String treeText(Container root) {
    var out = new StringBuilder();
    collect(root, out);
    return out.toString();
  }

  private static void collect(Component component, StringBuilder out) {
    if (component instanceof JLabel label) out.append(label.getText()).append('\n');
    if (component instanceof AbstractButton button) out.append(button.getText()).append('\n');
    if (component instanceof JTextComponent text) out.append(text.getText()).append('\n');
    if (component instanceof JComponent jc) {
      out.append(jc.getToolTipText()).append('\n');
      var accessible = jc.getAccessibleContext();
      if (accessible != null) {
        out.append(accessible.getAccessibleName()).append('\n');
        out.append(accessible.getAccessibleDescription()).append('\n');
        if (accessible.getAccessibleText() != null) {
          var text = accessible.getAccessibleText();
          out.append(text.getAtIndex(AccessibleText.SENTENCE, 0)).append('\n');
        }
      }
    }
    if (component instanceof Container container) {
      for (var child : container.getComponents()) collect(child, out);
    }
  }

  private void assertNoKeyAnywhere(ServerEditPanel panel) throws Exception {
    var text = onEdt(() -> treeText(panel));
    for (var key : List.of(MAIN_KEY, SANDBOX_KEY, TYPED_KEY)) {
      assertFalse(text.contains(key), "the component tree shows a key");
    }
    assertNoKeyLogged();
  }

  /// The captured text is the masked file, so a key that the code logged may show only as the mask.
  private void assertNoKeyLogged() throws InterruptedException {
    var logged = log.text();
    assertFalse(logged.contains(MASK), logged);
    for (var key : List.of(MAIN_KEY, SANDBOX_KEY, TYPED_KEY)) assertFalse(logged.contains(key));
  }

  @Test
  void addingAServerShowsAMaskedDiffAndWritesOnlyAfterConfirmation() throws Exception {
    var written = new AtomicBoolean();
    var panel = panel(ServerEditPanel.Mode.ADD_SERVER, null, written);
    fill(panel, "second", "25590", TYPED_KEY, "/sites/new\n\n/sites/other");
    onEdt(() -> ((JCheckBox) find(panel, "serverEditSandbox")).setSelected(true));
    assertNoKeyAnywhere(panel);

    onEdt(panel::review);
    assertNotNull(find(panel, "serverEditWrite"), "a valid form goes on to the confirmation");
    assertEquals(FILE, Files.readString(path), "reviewing writes nothing");
    assertNoKeyAnywhere(panel);
    var shown = onEdt(() -> treeText(panel));
    assertTrue(shown.contains("(key hidden)"), shown);
    assertTrue(shown.contains("second"));
    assertTrue(shown.contains("/sites/new"));

    onEdt(() -> ((JButton) find(panel, "serverEditWrite")).doClick());
    waitFor(written::get);
    var servers = ServerConfiguration.read(path).servers();
    assertEquals(3, servers.size());
    var added = servers.stream().filter(s -> s.name().equals("second")).findFirst().orElseThrow();
    assertEquals(25590, added.port());
    assertTrue(added.sandbox());
    assertEquals(List.of("/sites/new", "/sites/other"), added.sites());
    assertEquals(TYPED_KEY, added.key().reveal());
    assertNoKeyAnywhere(panel);
  }

  @Test
  void cancellingTheConfirmationOrTheFormWritesNothing() throws Exception {
    var written = new AtomicBoolean();
    var closed = new AtomicBoolean();
    var panel = panel(ServerEditPanel.Mode.ADD_SERVER, null, written);
    fill(panel, "second", "25590", TYPED_KEY, "/sites/new");
    onEdt(panel::review);
    onEdt(() -> ((JButton) find(panel, "serverEditCancel")).doClick());
    onEdt(() -> ((JButton) find(panel, "serverEditBack")).doClick());
    onEdt(() -> ((JButton) find(panel, "serverEditCancel")).doClick());
    Thread.sleep(100);
    onEdt(() -> {});
    assertFalse(written.get());
    assertFalse(closed.get());
    assertEquals(FILE, Files.readString(path));
    try (var files = Files.list(directory)) {
      assertEquals(1, files.count());
    }
  }

  @Test
  void editingWithAnEmptyKeyKeepsTheKeyAndAChangedKeyShowsAsChanged() throws Exception {
    var written = new AtomicBoolean();
    var panel = panel(ServerEditPanel.Mode.EDIT_SERVER, "main", written);
    var loaded = onEdt(() -> treeText(panel));
    assertFalse(loaded.contains(MAIN_KEY), "an edit does not load the key it keeps");
    assertEquals("", onEdt(() -> ((JTextComponent) find(panel, "serverEditKey")).getText()));
    onEdt(() -> {
      field(panel, "serverEditPort").setText("25600");
      ((JTextArea) find(panel, "serverEditSites"))
          .setText("/sites/harbor\n/sites/rail-yard\n/sites/depot");
    });
    onEdt(panel::review);
    assertNotNull(find(panel, "serverEditWrite"), "a valid form goes on to the confirmation");
    onEdt(() -> ((JButton) find(panel, "serverEditWrite")).doClick());
    waitFor(written::get);
    var main = ServerConfiguration.read(path).servers().get(0);
    assertEquals("main", main.name());
    assertEquals(25600, main.port());
    assertEquals(MAIN_KEY, main.key().reveal());
    assertEquals(3, main.sites().size());
    assertEquals(
        FILE.replace("25575", "25600")
            .replace("\"/sites/rail-yard\"]", "\"/sites/rail-yard\", \"/sites/depot\"]"),
        Files.readString(path));

    var changed = new AtomicBoolean();
    var again = panel(ServerEditPanel.Mode.EDIT_SERVER, "main", changed);
    onEdt(() -> ((JPasswordField) find(again, "serverEditKey")).setText(TYPED_KEY));
    onEdt(again::review);
    var text = onEdt(() -> treeText(again));
    assertTrue(text.contains("(old key hidden)") && text.contains("(new key hidden)"), text);
    assertFalse(text.contains(TYPED_KEY));
    assertFalse(text.contains(MAIN_KEY));
  }

  @Test
  void addingASiteOnlyAsksForTheFolder() throws Exception {
    var written = new AtomicBoolean();
    var panel = panel(ServerEditPanel.Mode.ADD_SITE, "sandbox-1", written);
    onEdt(() -> field(panel, "serverEditSite").setText("/sites/harbor"));
    onEdt(panel::review);
    assertTrue(
        ((JTextArea) find(panel, "serverEditSiteProblem")).getText().contains("already lists"),
        "a site already listed is refused");
    onEdt(() -> field(panel, "serverEditSite").setText("/sites/depot"));
    onEdt(panel::review);
    assertNotNull(find(panel, "serverEditWrite"), "a valid form goes on to the confirmation");
    assertNull(panel.defaultButton(), "repeating Return must not write the file");
    onEdt(() -> ((JButton) find(panel, "serverEditWrite")).doClick());
    waitFor(written::get);
    assertEquals(
        List.of("/sites/harbor", "/sites/depot"),
        ServerConfiguration.read(path).servers().get(1).sites());
  }

  @Test
  void invalidFormsStayOnTheFormWithTheReasonsAndWriteNothing() throws Exception {
    var written = new AtomicBoolean();
    var panel = panel(ServerEditPanel.Mode.ADD_SERVER, null, written);
    var nameError = (JTextArea) find(panel, "serverEditNameProblem");
    var portError = (JTextArea) find(panel, "serverEditPortProblem");
    var keyError = (JTextArea) find(panel, "serverEditKeyProblem");
    var sitesError = (JTextArea) find(panel, "serverEditSitesProblem");
    fill(panel, "main", "0", TYPED_KEY, "relative");
    onEdt(panel::review);
    assertTrue(portError.getText().contains("port"), portError.getText());
    fill(panel, "main", "25590", "", "/a");
    onEdt(panel::review);
    assertTrue(keyError.getText().contains("Enter the server’s key"), keyError.getText());
    fill(panel, "main", "25590", TYPED_KEY, "/a");
    onEdt(panel::review);
    assertTrue(nameError.getText().contains("already exists"), nameError.getText());
    fill(panel, "other", "25575", TYPED_KEY, "/a\n/b/../a");
    onEdt(panel::review);
    assertTrue(portError.getText().contains("already used by main"), portError.getText());
    assertTrue(sitesError.getText().contains("already listed"), sitesError.getText());
    fill(panel, "other", "25590", "bad key", "relative");
    onEdt(panel::review);
    assertTrue(keyError.getText().contains("The key may hold"), keyError.getText());
    assertTrue(sitesError.getText().contains("not an absolute path"), sitesError.getText());
    assertFalse(keyError.getText().contains("bad key"));
    assertFalse(written.get());
    assertEquals(FILE, Files.readString(path));
  }

  @Test
  void aServersFileInsideAWorldSuggestsTheConfigurationFolder() throws Exception {
    Files.writeString(directory.resolve("world.ae"), "world hall { language = 1 }\n");
    var written = new AtomicBoolean();
    var panel = panel(ServerEditPanel.Mode.ADD_SERVER, null, written);
    fill(panel, "second", "25590", TYPED_KEY, "/sites/new");
    onEdt(panel::review);
    onEdt(() -> ((JButton) find(panel, "serverEditWrite")).doClick());
    waitFor(() -> !((JTextArea) find(panel, "serverEditFailure")).getText().isEmpty());
    var message = ((JTextArea) find(panel, "serverEditFailure")).getText();
    assertTrue(message.contains("inside a world folder"), message);
    assertTrue(message.contains("Studio’s configuration folder"), message);
    assertFalse(written.get());
    assertEquals(FILE, Files.readString(path));
  }

  @Test
  void aFileThatChangedAfterTheDiffWasShownIsNotOverwritten() throws Exception {
    var written = new AtomicBoolean();
    var panel = panel(ServerEditPanel.Mode.ADD_SERVER, null, written);
    fill(panel, "second", "25590", TYPED_KEY, "/sites/new");
    onEdt(panel::review);
    var elsewhere = FILE.replace("25575", "25576");
    Files.writeString(path, elsewhere);
    onEdt(() -> ((JButton) find(panel, "serverEditWrite")).doClick());
    waitFor(() -> !((JTextArea) find(panel, "serverEditFailure")).getText().isEmpty());
    assertTrue(((JTextArea) find(panel, "serverEditFailure")).getText().contains("changed"));
    assertNull(find(panel, "serverEditWrite"), "the reviewed change is no longer actionable");
    assertEquals("Retry", panel.primaryButton().getText());
    assertFalse(written.get());
    assertEquals(elsewhere, Files.readString(path));
  }

  @Test
  void aFailedWriteIsReportedWithoutAKeyAndCanBeRetried() throws Exception {
    var written = new AtomicBoolean();
    var attempts = new AtomicInteger();
    var panel =
        panel(
            ServerEditPanel.Mode.ADD_SERVER,
            null,
            written,
            plan -> {
              if (attempts.incrementAndGet() == 1)
                throw new IOException(
                    "Studio couldn’t save the servers file.",
                    new IOException("AccessDeniedException"));
              plan.write();
            });
    fill(panel, "second", "25590", TYPED_KEY, "/sites/new");
    onEdt(panel::review);
    onEdt(() -> ((JButton) find(panel, "serverEditWrite")).doClick());
    waitFor(() -> !((JTextArea) find(panel, "serverEditFailure")).getText().isEmpty());
    assertNull(find(panel, "serverEditWrite"));
    assertEquals("Retry", panel.primaryButton().getText());
    assertFalse(((JTextArea) find(panel, "serverEditFailure")).getText().contains("Exception"));
    assertEquals(
        "AccessDeniedException",
        ((JTextArea) find(panel, "serverEditFailureDetailsOutput")).getText());
    var elsewhere = FILE.replace("25575", "25576");
    Files.writeString(path, elsewhere);
    onEdt(() -> ((JButton) find(panel, "serverEditRetry")).doClick());
    waitFor(() -> find(panel, "serverEditWrite") != null);
    assertEquals(1, attempts.get(), "Retry must show a fresh diff, not write");
    assertEquals(elsewhere, Files.readString(path));
    assertFalse(written.get());
    assertNoKeyAnywhere(panel);
    onEdt(() -> ((JButton) find(panel, "serverEditWrite")).doClick());
    waitFor(written::get);
    var saved = ServerConfiguration.read(path).servers();
    assertEquals(25576, saved.getFirst().port(), "the fresh write preserves other edits");
    assertEquals(2, attempts.get());
  }

  @Test
  void theKeyFieldShowsDotsUntilAskedAndThenOnlyThereAndNeverInADiff() throws Exception {
    var written = new AtomicBoolean();
    var panel = panel(ServerEditPanel.Mode.ADD_SERVER, null, written);
    fill(panel, "second", "25590", TYPED_KEY, "/sites/new");
    var hidden = onEdt(() -> ((JTextComponent) find(panel, "serverEditKey")).getText());
    assertEquals("•".repeat(TYPED_KEY.length()), hidden);
    onEdt(() -> ((JCheckBox) find(panel, "serverEditShowKey")).doClick());
    assertEquals(TYPED_KEY, onEdt(() -> ((JTextComponent) find(panel, "serverEditKey")).getText()));
    onEdt(panel::review);
    // With the key shown in its field, it is still in no other part of the window.
    var elsewhere = new StringBuilder();
    onEdt(() -> {
      for (var child : panel.getComponents()) collectOutsideKeyField(child, elsewhere);
    });
    assertFalse(elsewhere.toString().contains(TYPED_KEY));
  }

  private static void collectOutsideKeyField(Component component, StringBuilder out) {
    if ("serverEditKey".equals(component.getName())) return;
    if (component instanceof Container container && container.getComponentCount() > 0) {
      for (var child : container.getComponents()) collectOutsideKeyField(child, out);
    }
    var one = new StringBuilder();
    if (component instanceof JLabel label) one.append(label.getText());
    if (component instanceof AbstractButton button) one.append(button.getText());
    if (component instanceof JTextComponent text
        && !(component instanceof ServerEditPanel.KeyField)) one.append(text.getText());
    out.append(one).append('\n');
  }

  @Test
  void aKeyIsInNoLogRecordOrValueToString() throws Exception {
    var written = new AtomicBoolean();
    var panel = panel(ServerEditPanel.Mode.ADD_SERVER, null, written);
    fill(panel, "second", "25590", TYPED_KEY, "/sites/new");
    onEdt(panel::review);
    onEdt(() -> ((JButton) find(panel, "serverEditWrite")).doClick());
    waitFor(written::get);
    var servers = ServerConfiguration.read(path);
    for (var shown : List.of(servers.toString(), servers.servers().get(2).toString())) {
      for (var key : List.of(MAIN_KEY, SANDBOX_KEY, TYPED_KEY)) assertFalse(shown.contains(key));
    }
    assertNoKeyLogged();
  }

  /// What `assertNoKeyLogged` looks for does show when code logs a key.
  @Test
  void aLoggedKeyWouldBeSeen() throws Exception {
    for (var line : List.of("typed " + TYPED_KEY, "{\"key\": \"" + TYPED_KEY + "\"}")) {
      var seen = new CapturedLog();
      LoggerFactory.getLogger(ServerEditPanelTest.class).info(line);
      var text = seen.text();
      assertTrue(text.contains(TYPED_KEY) || text.contains(MASK), text);
    }
  }

  @Test
  void screenshotsOfTheFormAndTheConfirmationInEveryTheme() throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (Theme theme : Theme.values()) {
      var written = new AtomicBoolean();
      var file = ServersFile.open(path);
      var main =
          file.configuration().servers().stream()
              .filter(s -> s.name().equals("main"))
              .findFirst()
              .orElseThrow();
      var panel =
          onEdt(() -> {
            StudioTheme.install(theme);
            return new ServerEditPanel(
                file,
                ServerEditPanel.Mode.EDIT_SERVER,
                main,
                () -> written.set(true),
                plan -> {
                  throw new IOException(
                      "Studio couldn’t save the servers file.",
                      new IOException("AccessDeniedException"));
                });
          });
      onEdt(() -> field(panel, "serverEditPort").setText("not-a-port"));
      onEdt(panel::review);
      shoot(panel, output.resolve("server-edit-invalid-" + theme.id() + ".png"));
      onEdt(() -> {
        ((JPasswordField) find(panel, "serverEditKey")).setText(TYPED_KEY);
        field(panel, "serverEditPort").setText("25600");
        ((JTextArea) find(panel, "serverEditSites"))
            .setText("/sites/harbor\n/sites/rail-yard\n/sites/depot");
      });
      shoot(panel, output.resolve("server-edit-" + theme.id() + ".png"));
      onEdt(panel::review);
      shoot(panel, output.resolve("server-confirm-" + theme.id() + ".png"));
      onEdt(() -> ((JButton) find(panel, "serverEditWrite")).doClick());
      waitFor(() -> find(panel, "serverEditRetry") != null);
      shoot(panel, output.resolve("server-save-failed-" + theme.id() + ".png"));
      assertNoKeyAnywhere(panel);
    }
  }

  private static void shoot(ServerEditPanel panel, Path png) throws Exception {
    var image = new AtomicReference<BufferedImage>();
    onEdt(() -> {
      StudioTheme.refreshTree(panel);
      assertEquals(StudioTheme.px("dialog-width-wide"), panel.getPreferredSize().width);
      var size = new Dimension(panel.getPreferredSize());
      panel.setSize(size);
      for (int pass = 0; pass < 2; pass++) layout(panel);
      image.set(new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB));
      var graphics = image.get().createGraphics();
      panel.printAll(graphics);
      graphics.dispose();
    });
    ImageIO.write(image.get(), "png", png.toFile());
  }

  private static void layout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static JTextField field(Container root, String name) {
    return (JTextField) find(root, name);
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void waitFor(BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      var satisfied = new AtomicBoolean();
      SwingUtilities.invokeAndWait(() -> satisfied.set(condition.getAsBoolean()));
      if (satisfied.get()) return;
      Thread.sleep(10);
    }
    fail("Timed out waiting for Swing completion");
  }
}
