package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.RealRenderFixture;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RenderReceiptPanelTest {
  private static final String PLAN = "p-0123456789abcdef";
  @TempDir Path site;

  @org.junit.jupiter.api.BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private ReceiptNotePanel notePanel(ReceiptNotePanel.Run run) {
    return new ReceiptNotePanel(site, () -> run, () -> {});
  }

  @Test
  void noteRequiresDistinctEligiblePathsAndTypedIdentity() throws Exception {
    var calls = new AtomicInteger();
    var invocation = new AtomicReference<Invocation>();
    var entered = new CountDownLatch(1);
    var panel = new AtomicReference<ReceiptNotePanel>();
    String path = ".ae/plans/" + PLAN + "/renders/iso.change.png";
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new ReceiptNotePanel(
              site,
              () -> {
                calls.incrementAndGet();
                return new ReceiptNotePanel.Run() {
                  public CommandReport run(Invocation value) {
                    invocation.set(value);
                    entered.countDown();
                    return new CommandReport("finished", "", "");
                  }

                  public void cancel() {}
                };
              },
              () -> {}));
      var p = panel.get();
      setEngine(p, site.resolve("ae"));
      field(p, "receiptNotePlan").setText(PLAN);
      var renders = (JTextArea) find(p, "receiptNoteRenders");
      renders.setText(path);
      assertFalse(button(p, "receiptNoteRun").isEnabled());
      field(p, "receiptNoteBy").setText("inspector");
      renders.setText(path + "\n" + path);
      assertFalse(button(p, "receiptNoteRun").isEnabled());
      renders.setText(path.replace("iso", "Side"));
      assertFalse(button(p, "receiptNoteRun").isEnabled());
      renders.setText("\n" + path + "\n\n");
      assertTrue(button(p, "receiptNoteRun").isEnabled());
      assertEquals(0, calls.get());
      button(p, "receiptNoteRun").doClick();
    });
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      assertEquals(site.toAbsolutePath().normalize(), invocation.get().directory());
      assertEquals(site.resolve("ae").toAbsolutePath().normalize(), invocation.get().executable());
      assertEquals(
          List.of("--json", "receipt", "note", PLAN, "--by", "inspector", "--render", path),
          invocation.get().arguments());
    } finally {
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void rollbackNoteAcceptsOnlyBeforeImagesAndNamesTheFlagFirst() throws Exception {
    var panel = new AtomicReference<ReceiptNotePanel>();
    String before = ".ae/plans/" + PLAN + "/renders/side.before.png";
    SwingUtilities.invokeAndWait(() -> {
      panel.set(notePanel(null));
      var p = panel.get();
      setEngine(p, site.resolve("ae"));
      field(p, "receiptNotePlan").setText(PLAN);
      field(p, "receiptNoteBy").setText("inspector");
      var renders = (JTextArea) find(p, "receiptNoteRenders");
      ((JCheckBox) find(p, "receiptNoteRollback")).doClick();
      renders.setText(".ae/plans/" + PLAN + "/renders/side.after.png");
      assertFalse(button(p, "receiptNoteRun").isEnabled());
      renders.setText(before);
      assertTrue(button(p, "receiptNoteRun").isEnabled());
      var expected =
          org.assemblyengine.studio.cli.ReceiptNote.invocation(
                  site.resolve("ae"), site, PLAN, "inspector", List.of(before), true)
              .with(new Engine(site.resolve("ae").toAbsolutePath().normalize()));
      assertEquals(
          CommandConfirmation.commands(List.of(expected)),
          ((JTextArea) find(p, "receiptNotePreview")).getText());
      var details = ((JTextArea) find(p, "receiptNoteArguments")).getText();
      assertTrue(details.startsWith("Engine: "));
      assertTrue(details.endsWith(expected.preview()));
    });
    SwingUtilities.invokeAndWait(() -> panel.get().close());
  }

  @Test
  void defaultsListRendersOfTheSelectedPlanAndRemembersNothingTyped() throws Exception {
    var panel = new AtomicReference<ReceiptNotePanel>();
    String selectedPlan = "p-aaaaaaaaaaaaaaaa";
    String path = ".ae/plans/" + selectedPlan + "/renders/iso.change.png";
    var defaults =
        CommandFixture.recorded(
            site,
            java.util.Map.of(
                selectedPlan,
                List.of(path, ".ae/plans/" + selectedPlan + "/renders/top.before.png")));
    SwingUtilities.invokeAndWait(() -> {
      panel.set(notePanel(null));
      var p = panel.get();
      setEngine(p, site.resolve("ae"));
      LocalCommandPanel.withDefaults(p, defaults);
      assertEquals(selectedPlan, field(p, "receiptNotePlan").getText());
      assertEquals(System.getProperty("user.name", ""), field(p, "receiptNoteBy").getText());
      var available = (JList<?>) find(p, "receiptNoteAvailableRenders");
      assertEquals(2, available.getModel().getSize());
      assertTrue(available.isSelectionEmpty());
      assertEquals("", ((JTextArea) find(p, "receiptNoteRenders")).getText());
      assertFalse(button(p, "receiptNoteRun").isEnabled());
      field(p, "receiptNoteBy").setText("inspector");
      available.setSelectedIndex(0);
      assertEquals(path, ((JTextArea) find(p, "receiptNoteRenders")).getText());
      assertTrue(button(p, "receiptNoteRun").isEnabled());
    });
    SwingUtilities.invokeAndWait(() -> panel.get().close());
  }

  @Test
  void unchangedInspectedRendersPassTheFinalRead() throws Exception {
    RealRenderFixture.install(site);
    var chosen = SavedRender.listed(site, RealRenderFixture.PLAN);
    assertEquals(2, chosen.size());
    assertTrue(SavedRender.changed(site, RealRenderFixture.PLAN, chosen).isEmpty());
  }

  @Test
  void changingPixelsWithTheSameFileSizeAndTimeRequiresASecondLook() throws Exception {
    var images = RealRenderFixture.install(site);
    var defaults = new CommandFixture(site).savedRenders(RealRenderFixture.PLAN).build();
    var calls = new AtomicInteger();
    var owner = new LocalCommandRuns();
    var panel =
        SwingTestSignals.onEdt(() -> {
          var p =
              notePanel(
                  new ReceiptNotePanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      calls.incrementAndGet();
                      return new CommandReport("Noted", "", "");
                    }

                    public void cancel() {}
                  });
          setEngine(p, site.resolve("ae"));
          LocalCommandPanel.withOwner(p, owner);
          LocalCommandPanel.withDefaults(p, defaults);
          field(p, "receiptNoteBy").setText("inspector");
          ((JList<?>) find(p, "receiptNoteAvailableRenders")).setSelectionInterval(0, 1);
          return p;
        });
    try {
      var changed = images.resolve("iso.change.png");
      var time = Files.getLastModifiedTime(changed);
      var bytes = Files.readAllBytes(changed);
      bytes[bytes.length / 2] ^= 1;
      Files.write(changed, bytes);
      Files.setLastModifiedTime(changed, time);
      SwingUtilities.invokeAndWait(() -> button(panel, "receiptNoteRun").doClick(0));
      var noted = owner.history(site, "receiptNote").getFirst();
      CommandRunTestSignals.awaitCompletion(noted);
      assertEquals(0, calls.get());
      assertFalse(noted.launched());
      assertTrue(noted.resultText().contains("iso.change.png"), noted.resultText());
      SwingTestSignals.awaitState(
          () ->
              ((JTextArea) find(panel, "receiptNoteRenders")).getText().endsWith("top.change.png")
                  && !((JTextArea) find(panel, "receiptNoteRenders"))
                      .getText()
                      .contains("iso.change.png"),
          "only the unchanged render to remain selected");
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void losingOneSelectedRenderCannotSubmitTheOtherWithoutAnotherReview() throws Exception {
    RealRenderFixture.install(site);
    var top = ".ae/plans/" + RealRenderFixture.PLAN + "/renders/top.change.png";
    var iso = ".ae/plans/" + RealRenderFixture.PLAN + "/renders/iso.change.png";
    var defaults = new CommandFixture(site).savedRenders(RealRenderFixture.PLAN).build();
    var starts = new AtomicInteger();
    var panel = new AtomicReference<ReceiptNotePanel>();
    SwingUtilities.invokeAndWait(() -> {
      var p =
          new ReceiptNotePanel(
              site,
              () -> {
                starts.incrementAndGet();
                throw new IllegalStateException("Unexpected submission");
              },
              () -> {});
      panel.set(p);
      setEngine(p, site.resolve("ae"));
      LocalCommandPanel.withDefaults(p, defaults);
      field(p, "receiptNotePlan").setText(RealRenderFixture.PLAN);
      field(p, "receiptNoteBy").setText("inspector");
      ((JList<?>) find(p, "receiptNoteAvailableRenders")).setSelectionInterval(0, 1);
      assertTrue(button(p, "receiptNoteRun").isEnabled());
    });
    try {
      Files.delete(site.resolve(top));
      SwingUtilities.invokeAndWait(() -> button(panel.get(), "receiptNoteRun").doClick(0));
      SwingTestSignals.awaitState(
          () ->
              button(panel.get(), "receiptNoteRun").isEnabled()
                  && ((JTextArea) find(panel.get(), "receiptNoteRenders")).getText().equals(iso),
          "a fresh command with the one unchanged image, waiting for another review");
      SwingUtilities.invokeAndWait(() -> {
        var p = panel.get();
        assertEquals(0, starts.get());
        var images = (JList<?>) find(p, "receiptNoteAvailableRenders");
        assertEquals(1, images.getSelectedValuesList().size());
        assertEquals(iso, ((SavedRender) images.getSelectedValue()).path());
        var preview = ((JTextArea) find(p, "receiptNotePreview")).getText();
        assertTrue(preview.contains(iso), preview);
        assertFalse(preview.contains(top), preview);
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  @Test
  void layoutsFitTheCompactWidthInEveryTheme() throws Exception {
    String prefix = "receiptNote";
    for (Theme theme : Theme.values()) {
      var panel = new AtomicReference<LocalCommandPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(
            new ReceiptNotePanel(
                site,
                () -> {
                  throw new AssertionError();
                },
                () -> {}));
        setEngine(panel.get(), site.resolve("ae"));
      });
      SwingUtilities.invokeAndWait(() -> {
        var p = panel.get();
        StudioTheme.refreshTree(p);
        settle(p);
        for (String name : List.of("Plan", "By", "AvailableRenders", "Run"))
          assertInside(p, find(p, prefix + name));
        var boundary = (JTextArea) find(p, prefix + "Boundary");
        try {
          var end = boundary.modelToView2D(boundary.getDocument().getLength() - 1);
          assertNotNull(end);
          assertTrue(
              end.getMaxY() <= boundary.getHeight() - boundary.getInsets().bottom,
              "boundary text is clipped");
        } catch (javax.swing.text.BadLocationException e) {
          fail(e);
        }
        var result = (JTextArea) find(p, prefix + "Result");
        var details =
            (org.assemblyengine.studio.ui.Disclosure)
                SwingUtilities.getAncestorOfClass(
                    org.assemblyengine.studio.ui.Disclosure.class, result);
        assertFalse(details.content().isVisible(), "Details stay collapsed.");
        paint(p, prefix + "-" + theme.id());
      });
      SwingUtilities.invokeAndWait(() -> {
        var p = panel.get();
        setEngine(p, site.resolve("trusted ae executable"));
        String selectedPlan = "p-aaaaaaaaaaaaaaaa";
        var paths =
            List.of(
                ".ae/plans/" + selectedPlan + "/renders/iso.change.png",
                ".ae/plans/" + selectedPlan + "/renders/top.after.png");
        LocalCommandPanel.withDefaults(
            p, CommandFixture.recorded(site, java.util.Map.of(selectedPlan, paths)));
        field(p, prefix + "By").setText("inspector");
        var available = (JList<?>) find(p, prefix + "AvailableRenders");
        available.setSelectionInterval(0, 1);
        assertEquals(2, available.getModel().getSize());
        assertEquals(
            paths,
            available.getSelectedValuesList().stream()
                .map(SavedRender.class::cast)
                .map(SavedRender::path)
                .toList());
        assertEquals(String.join("\n", paths), ((JTextArea) find(p, prefix + "Renders")).getText());
        assertTrue(find(p, prefix + "Boundary").isVisible());
        assertTrue(button(p, prefix + "Run").isEnabled());
      });
      SwingUtilities.invokeAndWait(() -> {
        var p = panel.get();
        settle(p);
        var preview = (JTextArea) find(p, prefix + "Preview");
        assertTrue(preview.getText().contains("--json"));
        assertInside(p, SwingUtilities.getAncestorOfClass(CommandBlock.class, preview));
        assertInside(p, find(p, prefix + "AvailableRenders"));
        paint(p, prefix + "-populated-" + theme.id());
      });
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  private static void setEngine(LocalCommandPanel panel, Path executable) {
    LocalCommandPanel.withEngine(
        panel, WorkspaceEngine.fixed(new Engine(executable.toAbsolutePath().normalize())));
  }

  private static void settle(JComponent panel) {
    var size = panel.getPreferredSize();
    assertEquals(DialogScaffold.Width.COMPACT.pixels(), size.width);
    panel.setSize(size);
    layout(panel);
  }

  private static void paint(JComponent panel, String name) {
    var image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    panel.printAll(graphics);
    graphics.dispose();
    try {
      Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
      Files.createDirectories(output);
      ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
    } catch (java.io.IOException failure) {
      throw new AssertionError(failure);
    }
  }

  private static void assertInside(Container root, Component child) {
    assertNotNull(child);
    Point point = SwingUtilities.convertPoint(child.getParent(), child.getLocation(), root);
    assertTrue(point.x >= 0 && point.y >= 0, child.getName());
    assertTrue(point.x + child.getWidth() <= root.getWidth(), child.getName());
    assertTrue(point.y + child.getHeight() <= root.getHeight(), child.getName());
    assertTrue(child.getWidth() > 0 && child.getHeight() > 0, child.getName());
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (Component child : container.getComponents()) layout(child);
  }

  private static JTextField field(Container root, String name) {
    return (JTextField) find(root, name);
  }

  private static JButton button(Container root, String name) {
    return (JButton) find(root, name);
  }

  private static Component find(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        Component found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
