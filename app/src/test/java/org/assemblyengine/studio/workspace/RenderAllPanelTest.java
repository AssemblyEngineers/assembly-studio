package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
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
    var inspectedOffEdt = new AtomicBoolean(true);
    var calls = new AtomicInteger();
    var frozen = new AtomicReference<List<Invocation>>();
    var owner = new LocalCommandRuns();
    var panel = new AtomicReference<RenderAllPanel>();
    var views = List.of("custom", "iso", "top");
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          LocalCommandPanel.withOwner(
              new RenderAllPanel(
                  site,
                  () -> {},
                  (path, id) -> {
                    inspectedOffEdt.compareAndSet(true, !SwingUtilities.isEventDispatchThread());
                    return manifest(views);
                  },
                  commands -> {
                    frozen.set(commands);
                    return new LocalCommandRuns.BatchRun() {
                      public List<Invocation> invocations() {
                        return commands;
                      }

                      public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                        calls.incrementAndGet();
                        return new RenderBatch.Result(
                            commands.stream()
                                .map(i ->
                                    new RenderBatch.Child(
                                        i,
                                        RenderBatch.Status.RENDERED,
                                        new CommandReport("finished", "", "")))
                                .toList(),
                            false,
                            false);
                      }

                      public void cancel() {}
                    };
                  }),
              owner));
      configure(panel.get());
      button(panel.get(), "renderAllLoad").doClick();
    });
    try {
      await(() -> button(panel.get(), "renderAllRun").isEnabled());
      SwingUtilities.invokeAndWait(() -> {
        var expected =
            views.stream()
                .map(view ->
                    RenderGeneration.invocation(
                            site.resolve("ae"), site, PLAN, "assets.zip", view, "change")
                        .with(new Engine(site.resolve("ae").toAbsolutePath().normalize())))
                .toList();
        var rendered = new java.util.ArrayList<String>();
        for (int i = 0; i < expected.size(); i++) {
          var part = i == 0 ? "renderAll" : "renderAllCommand" + (i + 1);
          rendered.add(((JTextArea) find(panel.get(), part + "Preview")).getText());
          assertTrue(
              ((JTextArea) find(panel.get(), part + "Arguments"))
                  .getText()
                  .endsWith(expected.get(i).preview()));
        }
        assertEquals(CommandConfirmation.commands(expected), String.join("\n\n", rendered));
        assertEquals(0, calls.get());
        button(panel.get(), "renderAllRun").doClick();
        assertEquals(expected, frozen.get());
      });
      await(() ->
          !owner.history(site, "renderAll").isEmpty()
              && !owner.history(site, "renderAll").get(0).running());
      assertTrue(inspectedOffEdt.get());
      assertEquals(1, calls.get());
      assertEquals(
          List.of(
              RenderBatch.Status.RENDERED,
              RenderBatch.Status.RENDERED,
              RenderBatch.Status.RENDERED),
          owner.history(site, "renderAll").get(0).batchReport().children().stream()
              .map(RenderBatch.Child::status)
              .toList());
      SwingUtilities.invokeAndWait(() -> {
        panel.get().close();
        var reopened =
            LocalCommandPanel.withOwner(
                new RenderAllPanel(
                    site,
                    () -> {},
                    (path, id) -> manifest(views),
                    commands -> {
                      throw new AssertionError();
                    }),
                owner);
        setEngine(reopened);
        assertEquals(1, ((JComboBox<?>) find(reopened, "renderAllHistory")).getItemCount());
        reopened.close();
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> panel.get().close());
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
        assertFalse(button(panel.get(), "renderAllRun").isEnabled());
        panel.get().close();
      });
      release.countDown();
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(
          () -> assertFalse(button(panel.get(), "renderAllRun").isEnabled()));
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
      await(() -> button(panel.get(), "renderAllRun").isEnabled());
      SwingUtilities.invokeAndWait(() -> {
        field(panel.get(), "renderAllPlan").setText("p-aaaaaaaaaaaaaaaa");
        assertFalse(button(panel.get(), "renderAllRun").isEnabled());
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
        assertFalse(button(panel.get(), "renderAllRun").isEnabled());
        button(panel.get(), "renderAllLoad").doClick();
      });
      await(() -> {
        if (!button(panel.get(), "renderAllRun").isEnabled()) return false;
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
        assertFalse(button(panel.get(), "renderAllRun").isEnabled());
        button(panel.get(), "renderAllLoad").doClick();
      });
      await(() -> button(panel.get(), "renderAllRun").isEnabled());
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
    String output;
    try (var stream = getClass().getResourceAsStream("/cli/render/unavailable.jsonl")) {
      assertNotNull(stream);
      output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
    }
    Path executable = site.resolve("ae");
    Files.writeString(executable, "#!/bin/sh\nprintf '%s' '" + output + "'\n");
    assertTrue(executable.toFile().setExecutable(true));
    var owner = new LocalCommandRuns();
    var panel = new AtomicReference<RenderAllPanel>();
    var received = new AtomicReference<LocalCommandRuns.Entry>();
    var closed = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var render =
          new RenderAllPanel(
              site,
              closed::incrementAndGet,
              (path, id) ->
                  new PlanInspection.Result(
                      PlanInspection.Status.UNVERIFIED,
                      "Available",
                      new PlanInspection.Manifest(recordedPlan, false, 1, null, List.of("top"))),
              commands -> {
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
              });
      panel.set(LocalCommandPanel.withOwner(render, owner));
      setEngine(render);
      field(render, "renderAllPlan").setText(recordedPlan);
      field(render, "renderAllAssets").setText("assets.zip");
      render.bindResultAction(received::set);
      button(render, "renderAllLoad").doClick(0);
    });
    try {
      await(() -> button(panel.get(), "renderAllRun").isEnabled());
      SwingUtilities.invokeAndWait(() -> button(panel.get(), "renderAllRun").doClick(0));
      await(() -> find(panel.get(), "renderAllEngineOutput") != null);
      var entry = owner.history(site, "renderAll").getFirst();
      var size = new AtomicReference<Dimension>();
      SwingUtilities.invokeAndWait(() -> {
        var render = panel.get();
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
        assertEquals(
            finding.message(), ((JTextArea) find(render, "renderAllEngineOutput")).getText());
        size.set(render.getPreferredSize());
      });
      ReviewScreenshotTest.shoot("render-failed", theme, panel.get(), size.get());
      SwingUtilities.invokeAndWait(() -> button(panel.get(), "renderAllResultAction").doClick(0));
      assertSame(entry, received.get());
      assertEquals(1, closed.get());
      SwingUtilities.invokeAndWait(() -> {
        var log = new RunLog();
        var runPane = new RunPane(log);
        try {
          received.set(null);
          runPane.onLocalResult(received::set);
          runPane.showLocalRun(entry);
          runPane.flush();
          assertEquals(RunLog.State.FAILED, log.selected().state());
          var action = button(runPane, "runLocalResultAction");
          assertEquals("Show findings", action.getText());
          action.doClick(0);
          assertSame(entry, received.get());
        } finally {
          runPane.close();
        }
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> panel.get().close());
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
      await(() -> button(panel.get(), "renderAllRun").isEnabled());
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
      var panel = new AtomicReference<RenderAllPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(
            new RenderAllPanel(
                site,
                () -> {},
                (path, id) -> manifest(List.of("custom", "iso", "top")),
                commands -> {
                  throw new AssertionError();
                }));
        configure(panel.get());
        button(panel.get(), "renderAllLoad").doClick();
      });
      try {
        await(() -> button(panel.get(), "renderAllRun").isEnabled());
        SwingUtilities.invokeAndWait(() -> {
          var p = panel.get();
          SwingUtilities.updateComponentTreeUI(p);
          settle(p);
          for (String name : List.of("Plan", "Assets", "Image", "Load", "Run")) {
            var child = find(p, "renderAll" + name);
            assertNotNull(child);
            Point point = SwingUtilities.convertPoint(child.getParent(), child.getLocation(), p);
            assertTrue(
                point.x >= 0
                    && point.y >= 0
                    && point.x + child.getWidth() <= p.getWidth()
                    && point.y + child.getHeight() <= p.getHeight()
                    && child.getWidth() > 0
                    && child.getHeight() > 0,
                name);
          }
          assertTrue(((JTextArea) find(p, "renderAllPreview")).getText().contains("custom"));
          assertTrue(
              ((JTextComponent) find(p, "renderAllDiscovery")).getText().contains("3 saved views"));
          ((AbstractButton) find(p, "renderAllFullCommand")).doClick();
          ((AbstractButton) find(p, "renderAllDetails")).doClick();
          settle(p);
          var boundary = (JTextArea) find(p, "renderAllBoundary");
          try {
            assertTrue(
                boundary.modelToView2D(boundary.getDocument().getLength()).getMaxY()
                    <= boundary.getHeight(),
                "Boundary guidance must not be clipped");
          } catch (javax.swing.text.BadLocationException e) {
            throw new AssertionError(e);
          }
          ((AbstractButton) find(p, "renderAllDetails")).doClick();
          ((AbstractButton) find(p, "renderAllFullCommand")).doClick();
          settle(p);
          var preview = (JTextArea) find(p, "renderAllPreview");
          var previewViewport = (javax.swing.JViewport) preview.getParent();
          int line = preview.getFontMetrics(preview.getFont()).getHeight();
          assertTrue(previewViewport.getHeight() >= line, "The preview shows at least a line");
          assertTrue(
              previewViewport.getHeight() <= line * CommandBlock.MAX_LINES,
              "The preview scrolls after four lines: "
                  + previewViewport.getHeight()
                  + " vs "
                  + line
                  + " text "
                  + preview.getText().length());
          var image = new BufferedImage(p.getWidth(), p.getHeight(), BufferedImage.TYPE_INT_ARGB);
          var graphics = image.createGraphics();
          p.printAll(graphics);
          graphics.dispose();
          try {
            ImageIO.write(
                image, "png", output.resolve("renderAll-" + theme.id() + ".png").toFile());
          } catch (java.io.IOException failure) {
            throw new AssertionError(failure);
          }
        });
      } finally {
        SwingUtilities.invokeAndWait(() -> panel.get().close());
      }
    }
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
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      var value = new AtomicBoolean();
      SwingUtilities.invokeAndWait(() -> value.set(condition.getAsBoolean()));
      if (value.get()) return;
      Thread.sleep(10);
    }
    fail("Timed out waiting for panel state");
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
