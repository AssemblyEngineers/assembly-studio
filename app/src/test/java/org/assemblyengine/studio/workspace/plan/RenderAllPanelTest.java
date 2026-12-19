package org.assemblyengine.studio.workspace.plan;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitEnabled;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.command.CommandRunTestSignals.awaitCompletion;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.run.RunTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RenderAllPanelTest {
  private static final String PLAN = "p-0123456789abcdef";
  @TempDir Path site;

  @org.junit.jupiter.api.BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private PlanInspection.Result manifest(List<String> views) {
    return new PlanInspection.Result(
        PlanInspection.Status.UNVERIFIED,
        "unverified",
        new PlanInspection.Manifest(PLAN, false, 1, null, views));
  }

  @Test
  void previewsFrozenCommandsAndRetainsTypedResults() throws Exception {
    var owner = new LocalCommandRuns();
    var batch = new RenderBatchProbe(List.of("custom", "iso", "top"));
    var panel =
        onEdt(() -> {
          var render =
              LocalCommandPanel.withOwner(
                  new RenderAllPanel(site, () -> {}, batch::inspect, batch::freeze), owner);
          configure(render);
          button(render, "renderAllLoad").doClick();
          return render;
        });
    try {
      awaitEnabled(onEdt(() -> button(panel, "renderAllRun")));
      var expected = expectedInvocations(batch.views);
      SwingUtilities.invokeAndWait(() -> {
        assertFrozenCommandPreview(panel, expected);
        assertEquals(0, batch.calls.get());
        button(panel, "renderAllRun").doClick();
        assertEquals(expected, batch.frozen.get());
      });
      var entry = owner.history(site, "renderAll").getFirst();
      awaitCompletion(entry);
      assertTrue(batch.inspectedOffEdt.get());
      assertEquals(1, batch.calls.get());
      assertEquals(
          List.of(
              RenderBatch.Status.RENDERED,
              RenderBatch.Status.RENDERED,
              RenderBatch.Status.RENDERED),
          entry.batchReport().children().stream().map(RenderBatch.Child::status).toList());
      SwingUtilities.invokeAndWait(() -> {
        panel.close();
        assertReopenedHistory(owner, batch.views);
      });
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private final class RenderBatchProbe {
    private final List<String> views;
    private final AtomicBoolean inspectedOffEdt = new AtomicBoolean(true);
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<List<Invocation>> frozen = new AtomicReference<>();

    RenderBatchProbe(List<String> views) {
      this.views = views;
    }

    PlanInspection.Result inspect(Path path, String id) {
      inspectedOffEdt.compareAndSet(true, !SwingUtilities.isEventDispatchThread());
      return manifest(views);
    }

    LocalCommandRuns.BatchRun freeze(List<Invocation> commands) {
      frozen.set(commands);
      return new LocalCommandRuns.BatchRun() {
        public List<Invocation> invocations() {
          return commands;
        }

        public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
          calls.incrementAndGet();
          var children =
              commands.stream()
                  .map(command ->
                      new RenderBatch.Child(
                          command,
                          RenderBatch.Status.RENDERED,
                          new CommandReport("finished", "", "")))
                  .toList();
          return new RenderBatch.Result(children, false, false);
        }

        public void cancel() {}
      };
    }
  }

  private List<Invocation> expectedInvocations(List<String> views) {
    Path executable = site.resolve("ae");
    var engine = new Engine(executable.toAbsolutePath().normalize());
    return views.stream()
        .map(view ->
            RenderGeneration.invocation(executable, site, PLAN, "assets.zip", view, "change")
                .with(engine))
        .toList();
  }

  private static void assertFrozenCommandPreview(RenderAllPanel panel, List<Invocation> expected) {
    var rendered = new ArrayList<String>();
    for (int i = 0; i < expected.size(); i++) {
      var part = i == 0 ? "renderAll" : "renderAllCommand" + (i + 1);
      rendered.add(((JTextArea) find(panel, part + "Preview")).getText());
      String arguments = ((JTextArea) find(panel, part + "Arguments")).getText();
      assertTrue(arguments.endsWith(expected.get(i).preview()), arguments);
    }
    assertEquals(CommandConfirmation.commands(expected), String.join("\n\n", rendered));
  }

  private void assertReopenedHistory(LocalCommandRuns owner, List<String> views) {
    var reopened =
        LocalCommandPanel.withOwner(
            new RenderAllPanel(
                site,
                () -> {},
                (path, id) -> manifest(views),
                commands -> {
                  throw new AssertionError("Reopening history must not start a render");
                }),
            owner);
    try {
      setEngine(reopened);
      assertEquals(1, ((JComboBox<?>) find(reopened, "renderAllHistory")).getItemCount());
    } finally {
      reopened.close();
    }
  }

  @Test
  void staleInspectionCannotRestoreChangedOrClosedSelection() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel = new AtomicReference<RenderAllPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new RenderAllPanel(
              site,
              () -> {},
              (path, id) -> {
                entered.countDown();
                try {
                  if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("timeout");
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                  throw new AssertionError(e);
                }
                return manifest(List.of("iso"));
              },
              commands -> {
                throw new AssertionError();
              }));
      configure(panel.get());
      button(panel.get(), "renderAllLoad").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        field(panel.get(), "renderAllPlan").setText("p-aaaaaaaaaaaaaaaa");
        BlockedButtons.assertInert(button(panel.get(), "renderAllRun"));
        panel.get().close();
      });
      release.countDown();
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(
          () -> assertFalse(Buttons.acts(button(panel.get(), "renderAllRun"))));
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void changingLoadedPlanImmediatelyInvalidatesPreview() throws Exception {
    var panel = new AtomicReference<RenderAllPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new RenderAllPanel(
              site,
              () -> {},
              (path, id) -> manifest(List.of("iso")),
              commands -> {
                throw new AssertionError();
              }));
      configure(panel.get());
      button(panel.get(), "renderAllLoad").doClick();
    });
    try {
      await(() -> Buttons.acts(button(panel.get(), "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> {
        field(panel.get(), "renderAllPlan").setText("p-aaaaaaaaaaaaaaaa");
        BlockedButtons.assertInert(button(panel.get(), "renderAllRun"));
        var preview = find(panel.get(), "renderAllPreview");
        assertFalse(SwingUtilities.getAncestorOfClass(CommandBlock.class, preview).isVisible());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void staleInspectionFinishesBeforeAnotherReadIsAdmitted() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel = new AtomicReference<RenderAllPanel>();
    String newer = "p-aaaaaaaaaaaaaaaa";
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new RenderAllPanel(
              site,
              () -> {},
              (path, id) -> {
                if (id.equals(PLAN)) {
                  entered.countDown();
                  try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("timeout");
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                  }
                  return manifest(List.of("iso"));
                }
                return new PlanInspection.Result(
                    PlanInspection.Status.UNVERIFIED,
                    "unverified",
                    new PlanInspection.Manifest(newer, false, 1, null, List.of("custom")));
              },
              commands -> {
                throw new AssertionError();
              }));
      configure(panel.get());
      button(panel.get(), "renderAllLoad").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        field(panel.get(), "renderAllPlan").setText(newer);
        assertFalse(button(panel.get(), "renderAllLoad").isEnabled());
      });
      release.countDown();
      await(() -> button(panel.get(), "renderAllLoad").isEnabled());
      SwingUtilities.invokeAndWait(() -> {
        BlockedButtons.assertInert(button(panel.get(), "renderAllRun"));
        button(panel.get(), "renderAllLoad").doClick();
      });
      await(() -> {
        if (!Buttons.acts(button(panel.get(), "renderAllRun"))) return false;
        String preview = ((JTextArea) find(panel.get(), "renderAllPreview")).getText();
        return preview.contains(newer)
            && preview.contains("custom")
            && !preview.contains("--view iso");
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void refusesExcessViewsAndChangedPreflight() throws Exception {
    var calls = new AtomicInteger();
    var inspections = new AtomicInteger();
    var panel = new AtomicReference<RenderAllPanel>();
    var owner = new LocalCommandRuns();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          LocalCommandPanel.withOwner(
              new RenderAllPanel(
                  site,
                  () -> {},
                  (path, id) -> {
                    int n = inspections.incrementAndGet();
                    if (n == 1)
                      return manifest(
                          java.util.stream.IntStream.range(0, 65)
                              .mapToObj(i -> "view" + i)
                              .toList());
                    return manifest(n == 2 ? List.of("iso") : List.of("top"));
                  },
                  commands ->
                      new LocalCommandRuns.BatchRun() {
                        public List<Invocation> invocations() {
                          return commands;
                        }

                        public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                          calls.incrementAndGet();
                          throw new AssertionError();
                        }

                        public void cancel() {}
                      }),
              owner));
      configure(panel.get());
      button(panel.get(), "renderAllLoad").doClick();
    });
    try {
      await(() ->
          ((JTextComponent) find(panel.get(), "renderAllDiscovery"))
              .getText()
              .contains("More than 64"));
      SwingUtilities.invokeAndWait(() -> {
        BlockedButtons.assertInert(button(panel.get(), "renderAllRun"));
        button(panel.get(), "renderAllLoad").doClick();
      });
      await(() -> Buttons.acts(button(panel.get(), "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> button(panel.get(), "renderAllRun").doClick());
      await(() ->
          !owner.history(site, "renderAll").isEmpty()
              && !owner.history(site, "renderAll").get(0).running());
      assertEquals(0, calls.get());
      assertEquals(
          RenderBatch.Status.NOT_STARTED,
          owner.history(site, "renderAll").get(0).batchReport().children().get(0).status());
    } finally {
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void failedRenderEndsTheWaitAndOffersTheExactFinding(Theme theme) throws Exception {
    String recordedPlan = "p-5a5850a1858414f8";
    installRefusingRenderExecutable();
    var owner = new LocalCommandRuns();
    var received = new AtomicReference<LocalCommandRuns.Entry>();
    var closed = new AtomicInteger();
    var render =
        onEdt(() -> {
          StudioTheme.install(theme);
          var panel =
              new RenderAllPanel(
                  site,
                  closed::incrementAndGet,
                  (path, id) ->
                      new PlanInspection.Result(
                          PlanInspection.Status.UNVERIFIED,
                          "Available",
                          new PlanInspection.Manifest(
                              recordedPlan, false, 1, null, List.of("top"))),
                  RenderAllPanelTest::runProcessBatch);
          CommandTestHooks.attachOwner(panel, owner);
          setEngine(panel);
          field(panel, "renderAllPlan").setText(recordedPlan);
          field(panel, "renderAllAssets").setText("assets.zip");
          panel.bindResultAction(received::set);
          button(panel, "renderAllLoad").doClick(0);
          return panel;
        });
    try {
      awaitEnabled(onEdt(() -> button(render, "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> button(render, "renderAllRun").doClick(0));
      awaitState(() -> find(render, "renderAllEngineOutput") != null, "the rendered finding");
      var entry = owner.history(site, "renderAll").getFirst();
      var size =
          onEdt(() -> {
            assertFailedRenderConfirmation(render, entry);
            return render.getPreferredSize();
          });
      ReviewScreenshotTest.shoot("render-failed", theme, render, size);
      SwingUtilities.invokeAndWait(() -> button(render, "renderAllResultAction").doClick(0));
      assertSame(entry, received.get());
      assertEquals(1, closed.get());
      SwingUtilities.invokeAndWait(() -> assertRunLogOffersFinding(entry));
    } finally {
      SwingUtilities.invokeAndWait(render::close);
    }
  }

  private void installRefusingRenderExecutable() throws IOException {
    String output;
    try (var stream = getClass().getResourceAsStream("/cli/render/unavailable.jsonl")) {
      assertNotNull(stream);
      output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
    Path executable = site.resolve("ae");
    Files.writeString(executable, "#!/bin/sh\nprintf '%s' '" + output + "'\n");
    assertTrue(executable.toFile().setExecutable(true));
  }

  private static LocalCommandRuns.BatchRun runProcessBatch(List<Invocation> commands) {
    var batch = new RenderBatch(commands);
    return new LocalCommandRuns.BatchRun() {
      public List<Invocation> invocations() {
        return commands;
      }

      public RenderBatch.Result run(LocalCommandRuns.Entry observations) {
        return batch.run(observations::renderProgress);
      }

      public void cancel() {
        batch.cancel();
      }
    };
  }

  private static void assertFailedRenderConfirmation(
      RenderAllPanel render, LocalCommandRuns.Entry entry) {
    var recovery = button(render, "renderAllResultAction");
    assertEquals("Show findings", recovery.getText());
    assertTrue(recovery.isVisible());
    assertSame(recovery, render.primaryButton());
    assertEquals("Close", render.closeButton().getText());
    assertFalse(button(render, "renderAllCancel").isVisible());
    assertFalse(button(render, "renderAllBackground").isVisible());
    assertFalse(find(render, "renderAllBoundary").isVisible());
    assertFalse(entry.running());
    var finding = entry.renderFindings().getFirst();
    assertEquals("AE7001", finding.code());
    assertEquals("The view top cannot be rendered: no_cells.", finding.message());
    assertEquals(finding.message(), ((JTextArea) find(render, "renderAllEngineOutput")).getText());
  }

  private static void assertRunLogOffersFinding(LocalCommandRuns.Entry entry) {
    var log = new RunLog();
    var runPane = new RunPane(log);
    try {
      var received = new AtomicReference<LocalCommandRuns.Entry>();
      runPane.onLocalResult(received::set);
      runPane.showLocalRun(entry);
      RunTestHooks.flush(runPane);
      assertEquals(RunLog.State.FAILED, log.selected().state());
      var action = button(runPane, "runLocalResultAction");
      assertEquals("Show findings", action.getText());
      action.doClick(0);
      assertSame(entry, received.get());
    } finally {
      runPane.close();
    }
  }

  @Test
  void runningInBackgroundClosesTheDialogWithoutRequestingCancellation() throws Exception {
    var owner = new LocalCommandRuns();
    var panel = new AtomicReference<RenderAllPanel>();
    var entered = new CountDownLatch(1);
    var finish = new CountDownLatch(1);
    var closed = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          LocalCommandPanel.withOwner(
              new RenderAllPanel(
                  site,
                  closed::incrementAndGet,
                  (path, id) -> manifest(List.of("iso")),
                  commands ->
                      new LocalCommandRuns.BatchRun() {
                        public List<Invocation> invocations() {
                          return commands;
                        }

                        public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                          progress.renderProgress(0, commands.getFirst());
                          entered.countDown();
                          try {
                            assertTrue(finish.await(5, TimeUnit.SECONDS));
                          } catch (InterruptedException failure) {
                            Thread.currentThread().interrupt();
                            throw new AssertionError(failure);
                          }
                          return new RenderBatch.Result(
                              List.of(
                                  new RenderBatch.Child(
                                      commands.getFirst(),
                                      RenderBatch.Status.RENDERED,
                                      new CommandReport("Rendered", "", ""))),
                              false,
                              false);
                        }

                        public void cancel() {
                          finish.countDown();
                        }
                      }),
              owner));
      configure(panel.get());
      button(panel.get(), "renderAllLoad").doClick(0);
    });
    try {
      await(() -> Buttons.acts(button(panel.get(), "renderAllRun")));
      SwingUtilities.invokeAndWait(() -> button(panel.get(), "renderAllRun").doClick(0));
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      var entry = owner.history(site, "renderAll").getFirst();
      SwingUtilities.invokeAndWait(() -> {
        var background = button(panel.get(), "renderAllBackground");
        assertTrue(background.isVisible());
        background.doClick(0);
      });
      assertEquals(1, closed.get());
      assertSame(entry, owner.backgroundTask(site.toAbsolutePath().normalize()));
      assertEquals(0, entry.progress().total(), "A single render has no reliable total");
      assertFalse(entry.cancellationRequested());
      finish.countDown();
      await(() -> !entry.running());
      assertTrue(entry.succeeded());
    } finally {
      finish.countDown();
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void layoutsFitTheCompactWidthInEveryTheme() throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (Theme theme : Theme.values()) {
      var panel =
          onEdt(() -> {
            StudioTheme.install(theme);
            var render =
                new RenderAllPanel(
                    site,
                    () -> {},
                    (path, id) -> manifest(List.of("custom", "iso", "top")),
                    commands -> {
                      throw new AssertionError("A layout test must not run a batch");
                    });
            configure(render);
            button(render, "renderAllLoad").doClick();
            return render;
          });
      try {
        awaitEnabled(onEdt(() -> button(panel, "renderAllRun")));
        var image =
            onEdt(() -> {
              StudioTheme.refreshTree(panel);
              settle(panel);
              assertCompactControls(panel);
              assertCompactPreview(panel);
              return paint(panel);
            });
        ImageIO.write(image, "png", output.resolve("renderAll-" + theme.id() + ".png").toFile());
      } finally {
        SwingUtilities.invokeAndWait(panel::close);
      }
    }
  }

  private static void assertCompactControls(RenderAllPanel panel) {
    for (String name : List.of("Plan", "AssetsDisplay", "Image", "Load", "Run")) {
      var child = find(panel, "renderAll" + name);
      assertNotNull(child, name);
      Point point = SwingUtilities.convertPoint(child.getParent(), child.getLocation(), panel);
      assertTrue(
          point.x >= 0
              && point.y >= 0
              && point.x + child.getWidth() <= panel.getWidth()
              && point.y + child.getHeight() <= panel.getHeight()
              && child.getWidth() > 0
              && child.getHeight() > 0,
          name);
    }
    assertTrue(((JTextArea) find(panel, "renderAllPreview")).getText().contains("custom"));
    var effect = ((JTextArea) find(panel, "renderAllEffect")).getText();
    assertTrue(effect.startsWith("Studio will render "), effect);
    assertTrue(effect.contains(" of plan ") && effect.contains("custom"), effect);
    assertTrue(
        ((JTextComponent) find(panel, "renderAllDiscovery")).getText().contains("3 saved views"));
  }

  private static void assertCompactPreview(RenderAllPanel panel) throws BadLocationException {
    ((AbstractButton) find(panel, "renderAllToggle")).doClick();
    settle(panel);
    var fullCommand = (AbstractButton) find(panel, "renderAllFullCommand");
    var details = (AbstractButton) find(panel, "renderAllDetails");
    fullCommand.doClick();
    details.doClick();
    settle(panel);
    var boundary = (JTextArea) find(panel, "renderAllBoundary");
    assertTrue(
        boundary.modelToView2D(boundary.getDocument().getLength()).getMaxY()
            <= boundary.getHeight(),
        "Boundary guidance must not be clipped");
    details.doClick();
    fullCommand.doClick();
    settle(panel);
    var preview = (JTextArea) find(panel, "renderAllPreview");
    var viewport = (JViewport) preview.getParent();
    int line = preview.getFontMetrics(preview.getFont()).getHeight();
    assertTrue(viewport.getHeight() >= line, "The preview shows at least a line");
    assertTrue(
        viewport.getHeight() <= line * CommandBlock.MAX_LINES,
        () ->
            "The preview scrolls after four lines: "
                + viewport.getHeight()
                + " vs "
                + line
                + " text "
                + preview.getText().length());
  }

  private static BufferedImage paint(RenderAllPanel panel) {
    var image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      panel.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static void settle(JComponent panel) {
    var size = panel.getPreferredSize();
    assertEquals(DialogScaffold.Width.COMPACT.pixels(), size.width);
    panel.setSize(size);
    layout(panel);
  }

  private void configure(RenderAllPanel p) {
    setEngine(p);
    field(p, "renderAllPlan").setText(PLAN);
    field(p, "renderAllAssets").setText("assets.zip");
  }

  private void setEngine(RenderAllPanel panel) {
    LocalCommandPanel.withEngine(
        panel, WorkspaceEngine.fixed(new Engine(site.resolve("ae").toAbsolutePath().normalize())));
  }

  private static void await(java.util.function.BooleanSupplier condition) throws Exception {
    awaitState(condition, "render panel state");
  }

  private static void layout(Component c) {
    c.doLayout();
    if (c instanceof Container p) for (Component child : p.getComponents()) layout(child);
  }

  private static JTextField field(Container c, String name) {
    return (JTextField) find(c, name);
  }

  private static JButton button(Container c, String name) {
    return (JButton) find(c, name);
  }

  private static Component find(Container c, String name) {
    for (Component child : c.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
