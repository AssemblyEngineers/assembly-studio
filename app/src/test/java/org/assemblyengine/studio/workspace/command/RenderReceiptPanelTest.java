package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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
import org.assemblyengine.studio.cli.ReceiptNote;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RenderReceiptPanelTest {
  @TempDir Path site;

  @org.junit.jupiter.api.BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private ReceiptNotePanel notePanel(ReceiptNotePanel.Run run) {
    return new ReceiptNotePanel(site, () -> run, () -> {});
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void onlyAConfirmedReviewCanRememberTheName(boolean remember) throws Exception {
    RealRenderFixture.install(site);
    var store = new InspectorStore(site.resolve("settings/inspector.txt"));
    store.save("previous-review");
    var defaults =
        new CommandFixture(site).savedRenders(RealRenderFixture.PLAN).inspector(store).build();
    var owner = new LocalCommandRuns();
    var consumed = new AtomicReference<Invocation>();
    var panel =
        SwingTestSignals.onEdt(() -> {
          var note =
              notePanel(
                  new ReceiptNotePanel.Run() {
                    public CommandReport run(Invocation invocation) {
                      consumed.set(invocation);
                      return new CommandReport("Inspection saved.", "", "");
                    }

                    public void cancel() {}
                  });
          LocalCommandPanel.withOwner(note, owner);
          setEngine(note, site.resolve("ae"));
          LocalCommandPanel.withDefaults(note, defaults);
          return note;
        });
    try {
      SwingUtilities.invokeAndWait(() -> {
        var by = field(panel, "receiptNoteBy");
        assertEquals("previous-review", by.getText());
        var record = button(panel, "receiptNoteRun");
        assertTrue(available(panel).isSelectionEmpty());
        BlockedButtons.assertInert(record);
        ((JCheckBox) find(panel, "receiptNoteRememberBy")).setSelected(remember);
        by.setText("site_lead2");
        available(panel).setSelectedIndex(1);
        assertEquals("previous-review", store.read());
        assertNull(consumed.get());
        assertTrue(Buttons.acts(record));
        record.doClick(0);
      });
      CommandRunTestSignals.awaitCompletion(owner.history(site, "receiptNote").getFirst());
      String path = ".ae/plans/" + RealRenderFixture.PLAN + "/renders/top.change.png";
      var expected =
          ReceiptNote.invocation(
                  site.resolve("ae"), site, RealRenderFixture.PLAN, "site_lead2", List.of(path))
              .with(new Engine(site.resolve("ae")));
      assertEquals(expected, consumed.get());
      assertEquals(remember ? "site_lead2" : "previous-review", store.read());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void rollbackNoteAcceptsOnlyBeforeImagesAndNamesTheFlagFirst() throws Exception {
    var panel = new AtomicReference<ReceiptNotePanel>();
    String plan = CommandFixture.PLAN_A;
    String before = ".ae/plans/" + plan + "/renders/top.before.png";
    String after = before.replace("before", "after");
    var defaults = CommandFixture.recorded(site, Map.of(plan, List.of(after, before)));
    SwingUtilities.invokeAndWait(() -> {
      panel.set(notePanel(null));
      var p = panel.get();
      setEngine(p, site.resolve("ae"));
      LocalCommandPanel.withDefaults(p, defaults);
      field(p, "receiptNoteBy").setText("inspector");
      var available = available(p);
      available.setSelectionInterval(0, 1);
      ((JCheckBox) find(p, "receiptNoteRollback")).doClick();
      assertEquals(1, available.getModel().getSize());
      assertEquals(List.of(before), selectedPaths(p));
      assertTrue(Buttons.acts(button(p, "receiptNoteRun")));
      var expected =
          ReceiptNote.invocation(site.resolve("ae"), site, plan, "inspector", List.of(before), true)
              .with(new Engine(site.resolve("ae").toAbsolutePath().normalize()));
      assertEquals(
          CommandConfirmation.commands(List.of(expected)),
          ((JTextArea) find(p, "receiptNotePreview")).getText());
      assertEquals(
          "Studio will record that inspector inspected 1 render of plan "
              + CommandDefaults.shortId(plan)
              + ". The record is saved in this site. No server is contacted.",
          ((JTextArea) find(p, "receiptNoteEffect")).getText());
      var details = ((JTextArea) find(p, "receiptNoteArguments")).getText();
      assertTrue(details.startsWith("Engine: "));
      assertTrue(details.endsWith(expected.preview()));
    });
    SwingUtilities.invokeAndWait(() -> panel.get().close());
  }

  @Test
  void defaultsSuggestOnlyValidNamesAndNeverSelectARender() throws Exception {
    var panel = new AtomicReference<ReceiptNotePanel>();
    String selectedPlan = CommandFixture.PLAN_A;
    String path = ".ae/plans/" + selectedPlan + "/renders/iso.change.png";
    var defaults =
        CommandFixture.recorded(
            site,
            Map.of(
                selectedPlan,
                List.of(path, ".ae/plans/" + selectedPlan + "/renders/top.before.png")));
    SwingUtilities.invokeAndWait(() -> {
      panel.set(notePanel(null));
      var p = panel.get();
      setEngine(p, site.resolve("ae"));
      LocalCommandPanel.withDefaults(p, defaults);
      assertEquals(selectedPlan, field(p, "receiptNotePlan").getText());
      var account = System.getProperty("user.name", "");
      assertEquals(
          ReceiptNote.isInspectorName(account) ? account : "", field(p, "receiptNoteBy").getText());
      var available = available(p);
      assertEquals(2, available.getModel().getSize());
      assertTrue(available.isSelectionEmpty());
      BlockedButtons.assertInert(button(p, "receiptNoteRun"));
      field(p, "receiptNoteBy").setText("inspector");
      available.setSelectedIndex(0);
      assertEquals(List.of(path), selectedPaths(p));
      assertTrue(Buttons.acts(button(p, "receiptNoteRun")));
    });
    SwingUtilities.invokeAndWait(() -> panel.get().close());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void lateNameOrRememberChoiceCannotStartThePreviewedCommand(boolean changeName) throws Exception {
    RealRenderFixture.install(site);
    var store = new InspectorStore(site.resolve("settings/inspector.txt"));
    var defaults =
        new CommandFixture(site).savedRenders(RealRenderFixture.PLAN).inspector(store).build();
    var owner = new LocalCommandRuns();
    var panel =
        SwingTestSignals.onEdt(() -> {
          var note =
              new ReceiptNotePanel(
                  site,
                  () -> {
                    throw new AssertionError(
                        "The note adapter must not start with a stale preview.");
                  },
                  () -> {});
          LocalCommandPanel.withOwner(note, owner);
          setEngine(note, site.resolve("ae"));
          LocalCommandPanel.withDefaults(note, defaults);
          return note;
        });
    try {
      SwingUtilities.invokeAndWait(() -> {
        var by = field(panel, "receiptNoteBy");
        by.setText("first-review");
        var remember = (JCheckBox) find(panel, "receiptNoteRememberBy");
        remember.setSelected(changeName);
        available(panel).setSelectedIndex(0);
        var record = button(panel, "receiptNoteRun");
        assertTrue(Buttons.acts(record));
        var edited = changeName ? by : remember;
        // A control can deliver a final edit while confirmation disables the inputs.
        edited.addPropertyChangeListener(
            "enabled",
            event -> {
              if (edited.isEnabled()) return;
              if (changeName) by.setText("later-review");
              else remember.setSelected(true);
            });
        record.doClick(0);
      });
      var entry = owner.history(site, "receiptNote").getFirst();
      CommandRunTestSignals.awaitCompletion(entry);
      assertTrue(entry.resultText().contains("Review the command again."), entry.resultText());
      assertFalse(entry.launched());
      assertFalse(Files.exists(store.file()));
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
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
    var store = new InspectorStore(site.resolve("settings/inspector.txt"));
    var defaults =
        new CommandFixture(site).savedRenders(RealRenderFixture.PLAN).inspector(store).build();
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
          available(p).setSelectedIndex(0);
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
      assertFalse(Files.exists(store.file()));
      var problem =
          "iso.change.png changed after you selected it. Look at it again, then select it.";
      assertTrue(noted.resultText().contains(problem), noted.resultText());
      SwingTestSignals.awaitState(
          () ->
              available(panel).isSelectionEmpty()
                  && problem.equals(button(panel, "receiptNoteRun").getToolTipText()),
          "the changed render to be deselected with a prompt to look at it again");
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
      available(p).setSelectionInterval(0, 1);
      assertTrue(Buttons.acts(button(p, "receiptNoteRun")));
    });
    try {
      Files.delete(site.resolve(top));
      SwingUtilities.invokeAndWait(() -> button(panel.get(), "receiptNoteRun").doClick(0));
      SwingTestSignals.awaitState(
          () ->
              Buttons.acts(button(panel.get(), "receiptNoteRun"))
                  && selectedPaths(panel.get()).equals(List.of(iso)),
          "a fresh command with the one unchanged image, waiting for another review");
      SwingUtilities.invokeAndWait(() -> {
        var p = panel.get();
        assertEquals(0, starts.get());
        var images = available(p);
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
        for (String name : List.of("Plan", "By", "ByHint", "AvailableRenders", "Run"))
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
            p, CommandFixture.recorded(site, Map.of(selectedPlan, paths)));
        field(p, prefix + "By").setText("inspector");
        var available = available(p);
        available.setSelectionInterval(0, 1);
        assertEquals(2, available.getModel().getSize());
        assertEquals(paths, selectedPaths(p));
        assertTrue(find(p, prefix + "Boundary").isVisible());
        assertTrue(Buttons.acts(button(p, prefix + "Run")));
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

  private static JList<?> available(Container panel) {
    return (JList<?>) find(panel, "receiptNoteAvailableRenders");
  }

  private static List<String> selectedPaths(Container panel) {
    return available(panel).getSelectedValuesList().stream()
        .map(SavedRender.class::cast)
        .map(SavedRender::path)
        .toList();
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
