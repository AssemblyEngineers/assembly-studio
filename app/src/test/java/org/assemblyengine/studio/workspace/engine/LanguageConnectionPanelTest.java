package org.assemblyengine.studio.workspace.engine;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JRootPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.EngineChoice;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.StandInServe;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LanguageConnectionPanelTest {
  @TempDir Path site;

  @Test
  void previewsArgumentsAsDataAndFollowsTheEngineChosenInSettings() throws Exception {
    var executable = Files.createFile(site.resolve("engine ae $(echo literal)")).toRealPath();
    assertTrue(executable.toFile().setExecutable(true));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var session = new LanguageServerSession()) {
        var engines = WorkspaceEngine.none();
        var panel = new LanguageConnectionPanel(site, session, engines, assets(), trust());
        try {
          var connect = button(panel, "Start engine");
          var shown = (javax.swing.JLabel) byName(panel, "languageEngine");
          assertEquals("No engine chosen", shown.getText());
          BlockedButtons.assertInert(connect);
          assertEquals("Choose an engine in Settings.", connect.getToolTipText());
          assertFalse(button(panel, "Copy").isEnabled());
          connect.doClick();
          assertFalse(session.connected());
          // The engine is chosen in one place, so nothing here takes a path or browses for one.
          assertNull(findNamed(panel, JTextField.class, "Engine"));
          assertNull(buttonOrNull(panel, "Choose engine…"));
          assertNotNull(button(panel, "Engine settings"));
          engines.use(org.assemblyengine.studio.cli.Engine.of(executable));
          assertEquals(executable.toString(), shown.getText());
          assertEquals(executable.toString(), shown.getToolTipText());
          assertTrue(Buttons.acts(connect));
          var preview = findNamed(panel, JTextArea.class, "Engine command preview");
          assertTrue(preview.getText().contains(executable.toString()));
          assertTrue(preview.getText().contains("Arguments:\n\"serve\""));
          assertEquals(
              CommandConfirmation.commands(
                  java.util.List.of(
                      new org.assemblyengine.studio.cli.Invocation(
                          executable, site, java.util.List.of("serve")))),
              findNamed(panel, JTextArea.class, "Engine command").getText());
          assertTrue(Buttons.acts(button(panel, "Copy")));
          assertEquals(DialogScaffold.Width.COMPACT.pixels(), panel.getPreferredSize().width);
          var controls = connect.getParent();
          assertSame(connect, controls.getComponent(controls.getComponentCount() - 1));
          assertFalse(preview.getText().contains("--snapshot"));
          assertFalse(preview.getText().contains("--registry"));
          BlockedButtons.assertInert(button(panel, "Use selected files"));
          assertNotNull(button(panel, "Use selected files").getToolTipText());
          assertTrue(preview.getText().contains(site.toString()));
          assertFalse(button(panel, "Stop engine").isVisible());
        } finally {
          panel.close();
        }
      }
    });
  }

  @Test
  void changeInSettingsClosesThePanelThenOpensTheEnginePageThroughTheRegistry() throws Exception {
    var invoked = new java.util.ArrayList<String>();
    var actions =
        new ActionContext() {
          public void run(String id) {
            invoked.add(id);
          }

          public String commandLine(String id) {
            return null;
          }

          public void status(String text) {}
        };
    var panel = new AtomicReference<LanguageConnectionPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var session = new LanguageServerSession()) {
        panel.set(
            new LanguageConnectionPanel(
                site, session, WorkspaceEngine.none(), assets(), trust(), actions));
        var change = button(panel.get(), "Engine settings");
        assertEquals("engine.settings", change.getClientProperty("studio.actionId"));
        change.doClick();
        // Settings is a sheet on the same window, so it opens after this panel has gone.
        assertTrue(panel.get().dismissed());
        assertEquals(java.util.List.of(), invoked);
      }
    });
    SwingUtilities.invokeAndWait(() -> {});
    assertEquals(java.util.List.of("engine.settings"), invoked);
  }

  @Test
  void withoutAWindowContextChangeInSettingsAsksTheEngineToChoose() throws Exception {
    var asked = new AtomicInteger();
    var engines = WorkspaceEngine.none();
    engines.bindSettings(asked::incrementAndGet);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var session = new LanguageServerSession()) {
        var panel = new LanguageConnectionPanel(site, session, engines, assets(), trust());
        button(panel, "Engine settings").doClick();
      }
    });
    SwingUtilities.invokeAndWait(() -> {});
    assertEquals(1, asked.get());
  }

  @Test
  void theDescriptionIsTextToReadNotAFieldToTypeIn() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var session = new LanguageServerSession()) {
        var panel =
            new LanguageConnectionPanel(site, session, WorkspaceEngine.none(), assets(), trust());
        try {
          var description = findNamed(panel, JTextArea.class, "About the engine");
          assertFalse(description.isEditable());
          var before = description.getText();
          // Assistive tools and the caret's own insertion skip the editable flag.
          var text = description.getAccessibleContext().getAccessibleEditableText();
          text.setTextContents("typed");
          text.insertTextAtIndex(0, "typed");
          description.setCaretPosition(0);
          description.replaceSelection("typed");
          assertEquals(before, description.getText());
          // With no problem to show, the row for one takes no line and leaves no gap.
          var row = byName(panel, "languageSelectionRow");
          assertInstanceOf(FormLayout.Inline.class, row);
          assertFalse(row.isVisible());
        } finally {
          panel.close();
        }
      }
    });
  }

  @Test
  void connectionPreviewIsReadableInEveryTheme() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots"));
    Files.createDirectories(output);
    var executable =
        Files.createFile(
            Files.createDirectory(site.resolve("Engine developer build")).resolve("ae"));
    assertTrue(executable.toFile().setExecutable(true));
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        try (var session = new LanguageServerSession()) {
          var panel =
              new LanguageConnectionPanel(
                  site,
                  session,
                  WorkspaceEngine.fixed(org.assemblyengine.studio.cli.Engine.of(executable)),
                  assets(),
                  trust());
          try {
            // The command is folded until asked for. This capture is of the open block.
            find(panel, org.assemblyengine.studio.ui.CommandBlock.class).foldToggle().doClick();
            var size = panel.getPreferredSize();
            assertEquals(DialogScaffold.Width.COMPACT.pixels(), size.width);
            panel.setSize(size);
            layout(panel);
            var heading = findNamed(panel, JTextArea.class, panel.headingText());
            assertEquals(DialogScaffold.inset(), heading.getY());
            assertEquals(
                heading.getY() + heading.getHeight() + DialogScaffold.gap(),
                panel.introText().getY());
            var root = new JRootPane();
            root.setContentPane(panel);
            root.setDefaultButton(panel.defaultButton());
            var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
            var graphics = image.createGraphics();
            panel.printAll(graphics);
            graphics.dispose();
            try {
              ImageIO.write(
                  image,
                  "png",
                  output.resolve("language-connection-" + theme.id() + ".png").toFile());
            } catch (java.io.IOException failure) {
              throw new java.io.UncheckedIOException(failure);
            }
            assertTrue(findNamed(panel, JTextArea.class, "Engine command").getWidth() > 0);
          } finally {
            panel.close();
          }
        }
      });
    }
  }

  @Test
  void aFailedSavedFileReadCanBeRetriedAndDoesNotClaimTheStoreIsEmpty() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots"));
    Files.createDirectories(output);
    var snapshots = site.resolve(".ae/snapshots");
    Files.createDirectories(snapshots.getParent());
    for (var theme : Theme.values()) {
      Files.createFile(snapshots);
      var panel = new AtomicReference<LanguageConnectionPanel>();
      try (var session = new LanguageServerSession()) {
        SwingUtilities.invokeAndWait(() -> {
          StudioTheme.install(theme);
          panel.set(
              new LanguageConnectionPanel(
                  site, session, WorkspaceEngine.none(), assets(), trust()));
        });
        try {
          var retry = new AtomicReference<JButton>();
          var done = new java.util.concurrent.CountDownLatch(1);
          var timer =
              new javax.swing.Timer(
                  10,
                  event -> {
                    var button = actionButton(panel.get(), "language.refresh-saved-files");
                    if (button != null
                        && Buttons.acts(button)
                        && button.getText().equals("Retry")) {
                      retry.set(button);
                      done.countDown();
                    }
                  });
          SwingUtilities.invokeAndWait(timer::start);
          try {
            assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS));
          } finally {
            SwingUtilities.invokeAndWait(timer::stop);
          }
          var painted = panel.get();
          var size = new AtomicReference<java.awt.Dimension>();
          SwingUtilities.invokeAndWait(() -> {
            assertNotNull(
                findNamed(painted, JTextArea.class, "Studio couldn’t read the saved world files."));
            assertNull(
                findNamed(
                    painted,
                    JTextArea.class,
                    "This site has no saved world snapshot or block list."));
            assertNotNull(findNamed(painted, JTextArea.class, "Problem details"));
            size.set(painted.getPreferredSize());
            painted.setSize(size.get());
            layout(painted);
            var button = retry.get();
            assertTrue(button.isVisible());
            assertTrue(button.getWidth() > 0);
            assertTrue(button.getX() + button.getWidth() <= button.getParent().getWidth());
          });
          ReviewScreenshotTest.shoot("language-saved-files-failure", theme, painted, size.get());
          Files.delete(snapshots);
          SwingUtilities.invokeAndWait(() -> retry.get().doClick(0));
          var recovered = new java.util.concurrent.CountDownLatch(1);
          var refresh =
              new javax.swing.Timer(
                  10,
                  event -> {
                    if (Buttons.acts(retry.get()) && retry.get().getText().equals("Refresh list"))
                      recovered.countDown();
                  });
          SwingUtilities.invokeAndWait(refresh::start);
          try {
            assertTrue(recovered.await(5, java.util.concurrent.TimeUnit.SECONDS));
          } finally {
            SwingUtilities.invokeAndWait(refresh::stop);
          }
        } finally {
          SwingUtilities.invokeAndWait(panel.get()::close);
          Files.deleteIfExists(snapshots);
        }
      }
    }
  }

  private static JButton actionButton(Container parent, String actionId) {
    for (var child : parent.getComponents()) {
      if (child instanceof JButton button
          && actionId.equals(button.getClientProperty("studio.actionId"))) return button;
      if (child instanceof Container nested) {
        var button = actionButton(nested, actionId);
        if (button != null) return button;
      }
    }
    return null;
  }

  @Test
  void aRefusedBlockListOffersItsChooserAndKeepsTheEngineDetails() throws Exception {
    var store = Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(store.resolve("e".repeat(64) + ".json"), "{}");
    var engine = StandInServe.install(site.resolve("engine"), site, site.resolve("received.jsonl"));
    try (var session = new LanguageServerSession()) {
      var panel =
          onEdt(() -> {
            StudioTheme.install(Theme.DARK);
            var form =
                new LanguageConnectionPanel(
                    site, session, WorkspaceEngine.fixed(engine), assets(), trust());
            button(form, "Start engine").doClick(0);
            return form;
          });
      try {
        JComboBox<?> blockList = onEdt(() -> findNamed(panel, JComboBox.class, "Block list"));
        awaitState(() -> blockList.isEnabled() && blockList.getItemCount() == 3, "the block list");
        SwingUtilities.invokeAndWait(() -> {
          blockList.setSelectedIndex(2);
          button(panel, "Use selected files").doClick(0);
        });
        awaitState(
            () -> actionButton(panel, "engine.change-block-list") != null,
            "the block list recovery");
        SwingUtilities.invokeAndWait(() -> {
          var recovery = actionButton(panel, "engine.change-block-list");
          assertTrue(recovery.isVisible() && Buttons.acts(recovery));
          assertFalse(panel.canRetrySelection());
          assertNotNull(
              findNamed(
                  panel, JTextArea.class, "The engine couldn’t use the selected block list."));
          var details = findNamed(panel, JTextArea.class, "Problem details");
          assertTrue(details.getText().contains("Context rejected (code -32803)"));
          assertTrue(details.getText().contains("\"input\":\"registry\""));
        });
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    }
  }

  @Test
  void assetChoiceAndClearUseTheSceneCallbacksEvenWithTheEngineStopped() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var session = new LanguageServerSession()) {
        var choice = new AtomicReference<Optional<Path>>(Optional.empty());
        var selected = site.resolve("assets.zip");
        var assets =
            new LanguageConnectionPanel.AssetArchive(
                choice::get,
                () -> choice.set(Optional.of(selected)),
                () -> choice.set(Optional.empty()));
        var panel =
            new LanguageConnectionPanel(site, session, WorkspaceEngine.none(), assets, trust());
        try {
          var help = (JTextArea) byName(panel, "engineAssetHelp");
          assertTrue(help.getText().contains("plain colors"));
          assertTrue(help.getText().contains("Render needs an archive"));
          assertFalse(button(panel, "Remove asset archive").isEnabled());
          button(panel, "Choose asset archive…").doClick();
          var field = findNamed(panel, JTextField.class, "Asset archive");
          assertEquals(selected.toString(), field.getText());
          assertFalse(field.isEditable());
          assertTrue(Buttons.acts(button(panel, "Remove asset archive")));
          button(panel, "Remove asset archive").doClick();
          assertTrue(choice.get().isEmpty());
          assertEquals("None: untextured preview", field.getText());
          assertFalse(button(panel, "Remove asset archive").isEnabled());
          assertFalse(session.connected());
        } finally {
          panel.close();
        }
      }
    });
  }

  @Test
  void startIsThePrimaryButtonOnlyWhileTheEngineIsStopped() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var session = new LanguageServerSession()) {
        var panel =
            new LanguageConnectionPanel(site, session, WorkspaceEngine.none(), assets(), trust());
        try {
          var start = button(panel, "Start engine");
          var stop = button(panel, "Stop engine");
          var restart = button(panel, "Restart engine");
          for (var phase : LanguageConnectionPanel.Phase.values()) {
            panel.showPhase(phase);
            var row = java.util.List.of(panel.closeButton().getParent().getComponents());
            boolean stopped = phase == LanguageConnectionPanel.Phase.STOPPED;
            if (stopped) {
              assertSame(start, panel.primaryButton(), phase.name());
              assertSame(start, panel.defaultButton(), phase.name());
              assertTrue(start.isVisible());
              assertEquals(row.size() - 1, row.indexOf(start), "the primary is last");
            } else {
              assertNull(panel.primaryButton(), phase.name());
              assertSame(panel.closeButton(), panel.defaultButton(), phase.name());
              assertFalse(start.isVisible());
              assertFalse(row.contains(start));
            }
            assertTrue(row.indexOf(stop) < row.indexOf(panel.closeButton()));
            assertTrue(row.indexOf(restart) < row.indexOf(panel.closeButton()));
            assertEquals("Close", panel.closeButton().getText());
          }
        } finally {
          panel.close();
        }
      }
    });
  }

  private LanguageConnectionPanel.AssetArchive assets() {
    var selected = new AtomicReference<Optional<Path>>(Optional.empty());
    return new LanguageConnectionPanel.AssetArchive(
        selected::get,
        () -> selected.set(Optional.of(site.resolve("assets.zip"))),
        () -> selected.set(Optional.empty()));
  }

  private LanguageConnectionPanel.SiteTrust trust() {
    var trusted = new AtomicBoolean(true);
    return new LanguageConnectionPanel.SiteTrust(trusted::get, () -> trusted.set(true));
  }

  /// Every other place that offers to restart a stopped engine: this panel, the engine popover, the
  /// preview and the command that the status bar's button runs.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aRefusalThatRestartingCannotChangeOffersNoRestart(boolean converted) throws Exception {
    var folder = converted ? ConvertedWorld.convert(site.resolve("hall")) : site;
    var script = site.resolve("refusing.py");
    Files.writeString(
        script,
        """
        import sys,json
        while True:
          headers={}
          while True:
            line=sys.stdin.buffer.readline()
            if not line: sys.exit(0)
            if line in (b'\\r\\n',b'\\n'): break
            k,v=line.decode().split(':',1); headers[k.lower()]=v.strip()
          m=json.loads(sys.stdin.buffer.read(int(headers['content-length'])))
          if m.get('method')=='exit': sys.exit(0)
          if 'id' not in m: continue
          v={'jsonrpc':'2.0','id':m['id'],'error':{'code':-32602,'message':'Not served here.'}}
          b=json.dumps(v).encode()
          sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b)
          sys.stdout.buffer.flush()
        """);
    try (var session = new LanguageServerSession()) {
      // The panel reads the first word of the command as the engine, so its path is absolute.
      session.connect(java.util.List.of("/usr/bin/env", "python3", script.toString()), folder);
      session.openDocument(Path.of("test.ae"), "one");
      awaitState(() -> session.refusal().isPresent(), "the engine refuses to start");
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var engines = WorkspaceEngine.none();
        var panel = new LanguageConnectionPanel(folder, session, engines, assets(), trust());
        try {
          assertEquals(!converted, button(panel, "Restart engine").isVisible());
        } finally {
          panel.close();
        }
        var commands = new CommandBindings();
        new EngineCommands(session, null, engines, false, () -> null)
            .bind(commands, () -> {}, () -> {}, input -> {});
        assertEquals(
            converted ? NewerWorld.SENTENCE : null, commands.unavailableReason("language.restart"));
        assertEquals(
            converted
                ? "The engine didn’t start, so this site can’t be drawn."
                : "Restart the engine to draw this site.",
            LocalScene.Gate.engine(session, true).text());
        var status = new ServerStatus(noActions());
        status.showDetails(facts(session, engines));
        var details =
            EngineTestHooks.content(
                status, ServerStatus.State.STOPPED, null, null, null, "hall", false);
        assertEquals(!converted, buttonOrNull(details, "Restart engine") != null);
      });
    }
  }

  private static ActionContext noActions() {
    return new ActionContext() {
      public void run(String id) {}

      public String commandLine(String id) {
        return null;
      }

      public void status(String text) {}
    };
  }

  private static ServerStatus.Facts facts(LanguageServerSession session, WorkspaceEngine engines) {
    return new ServerStatus.Facts() {
      public ServerStatus.State state() {
        return ServerStatus.State.STOPPED;
      }

      public ServerStatus.Inputs inputs() {
        return null;
      }

      public LanguageServer language() {
        return session;
      }

      public String siteName() {
        return "hall";
      }

      public EngineChoice engines() {
        return engines;
      }
    };
  }

  @Test
  void startingAnEngineCannotBypassSiteTrust() throws Exception {
    var installed =
        StandInServe.install(site.resolve("engine"), site, site.resolve("received.jsonl"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var asked = new AtomicInteger();
      try (var session = new LanguageServerSession()) {
        var panel =
            new LanguageConnectionPanel(
                site,
                session,
                WorkspaceEngine.fixed(installed),
                assets(),
                new LanguageConnectionPanel.SiteTrust(() -> false, asked::incrementAndGet));
        try {
          button(panel, "Start engine").doClick();
          assertEquals(1, asked.get());
          assertFalse(session.connected());
          assertFalse(Files.exists(site.resolve("received.jsonl")));
          session.connect(
              java.util.List.of(installed.executable().toString(), "serve"),
              site,
              installed.environment());
          long before = session.connectionGeneration();
          Buttons.block(button(panel, "Restart engine"), null);
          button(panel, "Restart engine").doClick();
          assertEquals(2, asked.get());
          assertEquals(before, session.connectionGeneration());
        } finally {
          panel.close();
        }
      }
    });
  }

  @Test
  void emptyEngineSettingsOfferTrustAndFetchThroughRegisteredActions() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var invoked = new java.util.ArrayList<String>();
      var actions =
          new ActionContext() {
            public void run(String id) {
              invoked.add(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          };
      try (var session = new LanguageServerSession()) {
        var panel =
            new LanguageConnectionPanel(
                site,
                session,
                WorkspaceEngine.none(),
                assets(),
                new LanguageConnectionPanel.SiteTrust(
                    () -> false, () -> fail("Use the action registry")),
                actions);
        try {
          var trustButton = button(panel, "Trust this site…");
          assertTrue(trustButton.isVisible());
          trustButton.doClick();
          assertEquals("language.trust", invoked.getLast());
          var fetchButton = button(panel, "Fetch world…");
          assertTrue(fetchButton.isVisible());
          assertTrue(Buttons.acts(fetchButton));
          fetchButton.doClick();
          assertEquals("server.fetch-world", invoked.getLast());
          assertNotNull(findNamed(panel, javax.swing.JComboBox.class, "World snapshot"));
          assertNotNull(findNamed(panel, javax.swing.JComboBox.class, "Block list"));
          assertFalse(
              findNamed(panel, JTextArea.class, "About the engine").getText().contains("ae serve"));
        } finally {
          panel.close();
        }
      }
    });
  }

  private static JButton button(Container root, String text) {
    for (var component : root.getComponents()) {
      if (component instanceof JButton button && button.getText().equals(text)) return button;
      if (component instanceof Container container) {
        var found = buttonOrNull(container, text);
        if (found != null) return found;
      }
    }
    throw new AssertionError("Missing button " + text);
  }

  private static JButton buttonOrNull(Container root, String text) {
    for (var component : root.getComponents()) {
      if (component instanceof JButton button && button.getText().equals(text)) return button;
      if (component instanceof Container container) {
        var found = buttonOrNull(container, text);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static Component byName(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = byName(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static <T> T find(Component root, Class<T> type) {
    return findNamed(root, type, null);
  }

  private static <T> T findNamed(Component root, Class<T> type, String name) {
    if (type.isInstance(root)
        && (name == null
            || root instanceof javax.accessibility.Accessible accessible
                && name.equals(accessible.getAccessibleContext().getAccessibleName())))
      return type.cast(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = findNamed(child, type, name);
        if (found != null) return found;
      }
    return null;
  }

  private static void layout(Component root) {
    root.doLayout();
    if (root instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
