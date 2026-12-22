package org.assemblyengine.studio.workspace.plan;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitListSize;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.plan.ArtifactBrowserTest.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.RealRenderFixture;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.RenderPanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanBrowserScreenshotTest {
  private static final String ISO_HASH =
      "280cc2aa1049b57462df7a8ad1fd83ac7820be58823a16759988fd6da59c0889";
  private static final String TOP_HASH =
      "1b72b8e392c61379a8654e01b2c49a2e8adc800e1a4860e4966abb8447d24c3d";

  @TempDir Path temporary;

  @Test
  void detachedStagedPlanShowsCountsAndBothRendersInEveryTheme() throws Exception {
    Path selected = copyStagedPlan();
    copyRenders(selected);
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var browser = openPlan(selected, theme);
      try {
        capture(browser, output, theme, "", () -> assertSummary(browser, selected));

        var tabs = onEdt(() -> WorkspaceTestSupport.component(browser, JTabbedPane.class));
        var renderDetails = onEdt(() -> named(browser, JTextArea.class, "renderDetails"));
        awaitRender(renderDetails, ISO_HASH, () -> openRenderTabWithKeyboard(tabs));
        capture(browser, output, theme, "-iso", () -> assertImageVisible(browser));
        awaitRender(renderDetails, TOP_HASH, () -> views(browser).setSelectedItem("top"));
        capture(browser, output, theme, "-top", () -> assertImageVisible(browser));
      } finally {
        SwingUtilities.invokeAndWait(browser::close);
      }
    }
  }

  @Test
  void changedImageAndOrphanedImagesLeaveThePlanReadable() throws Exception {
    Path selected = copyStagedPlan();
    Path renders = copyRenders(selected);
    var browser = openPlan(selected, Theme.DARK);
    try {
      var renderDetails = onEdt(() -> named(browser, JTextArea.class, "renderDetails"));
      var tabs = onEdt(() -> WorkspaceTestSupport.component(browser, JTabbedPane.class));
      awaitRender(renderDetails, ISO_HASH, () -> tabs.setSelectedIndex(1));
      Files.copy(
          renders.resolve("iso.change.png"),
          renders.resolve("top.change.png"),
          StandardCopyOption.REPLACE_EXISTING);
      awaitText(
          renderDetails,
          text -> text.contains("Render SHA-256 does not match image"),
          () -> views(browser).setSelectedItem("top"),
          "the changed image diagnostic");
      assertFalse(onEdt(() -> named(browser, JButton.class, "renderImageSize").isEnabled()));

      Files.delete(renders.resolve("renders.json"));
      var plans = onEdt(() -> list(browser));
      SwingUtilities.invokeAndWait(plans::clearSelection);
      selectPlan(browser);
      awaitText(
          onEdt(() -> named(browser, JTextArea.class, "renderDetails")),
          text -> text.contains("Render index is absent but other files exist"),
          () -> tabs.setSelectedIndex(1),
          "the orphaned image diagnostic");
      assertFalse(onEdt(() -> named(browser, JButton.class, "renderImageSize").isEnabled()));
      assertTrue(onEdt(() -> details(browser).getText().startsWith("Saved plan ")));
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  @Test
  void refusesIdenticalPlanCopiedOverTheSelectedFolder() throws Exception {
    Path selected = copyStagedPlan();
    copyRenders(selected);
    var browser = openPlan(selected, Theme.DARK);
    try {
      Files.move(selected, temporary.resolve("original-plan"));
      assertEquals(selected, copyStagedPlan());
      copyRenders(selected);

      var tabs = onEdt(() -> WorkspaceTestSupport.component(browser, JTabbedPane.class));
      assertRenderRefusal(browser, "The plan’s files changed.");
      awaitText(
          onEdt(() -> details(browser)),
          text -> text.startsWith("Saved plan "),
          () -> named(browser, JButton.class, "planBrowserRead").doClick(0),
          "the refreshed plan summary");
      awaitRender(
          onEdt(() -> named(browser, JTextArea.class, "renderDetails")),
          ISO_HASH,
          () -> tabs.setSelectedIndex(1));
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  @Test
  void refusesRenderWhenManifestChangesWithoutChangingPlanId() throws Exception {
    Path selected = copyStagedPlan();
    copyRenders(selected);
    var browser = openPlan(selected, Theme.DARK);
    try {
      Path manifest = selected.resolve("manifest.json");
      // The Engine's recorded build is excluded from plan ID computation.
      var modified = Files.getLastModifiedTime(manifest);
      var original = Files.readString(manifest);
      var changed =
          original.replaceFirst("(\"build\":\"sha256:)[0-9a-f]{64}", "$1" + "c".repeat(64));
      assertFalse(changed.equals(original));
      Files.writeString(manifest, changed);
      Files.setLastModifiedTime(manifest, modified);
      assertRenderRefusal(browser, "The saved plan changed.");
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  @Test
  void refusesImageFromAPreviousRenderIndex() throws Exception {
    Path selected = copyStagedPlan();
    Path renders = copyRenders(selected);
    var browser = openPlan(selected, Theme.DARK);
    try {
      var tabs = onEdt(() -> WorkspaceTestSupport.component(browser, JTabbedPane.class));
      var renderDetails = onEdt(() -> named(browser, JTextArea.class, "renderDetails"));
      awaitRender(renderDetails, ISO_HASH, () -> tabs.setSelectedIndex(1));

      Path index = renders.resolve("renders.json");
      Files.writeString(index, Files.readString(index).replace(TOP_HASH, ISO_HASH));
      awaitText(
          renderDetails,
          text -> text.contains("The saved render list changed."),
          () -> views(browser).setSelectedItem("top"),
          "refusal of an image from a replaced render index");
      assertFalse(onEdt(() -> named(browser, JButton.class, "renderImageSize").isEnabled()));
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  @Test
  void dismissalCancelsTheRenderReadAndClearsItsSelection() throws Exception {
    Path selected = copyStagedPlan();
    copyRenders(selected);
    var browser = openPlan(selected, Theme.DARK);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var tabs = WorkspaceTestSupport.component(browser, JTabbedPane.class);
        var viewer = WorkspaceTestSupport.component(browser, RenderPanel.class);
        tabs.setSelectedIndex(1);
        var reading = viewer.refresh();
        assertFalse(reading.isDone());

        browser.closeButton().doClick(0);

        assertTrue(browser.dismissed());
        assertTrue(reading.isDone());
        assertNull(viewer.selectedPlanId());
        assertFalse(named(viewer, JButton.class, "renderImageSize").isEnabled());
      });
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  @Test
  void emptyRenderViewerOffersNoCommand() throws Exception {
    var browser = openPlan(copyStagedPlan(), Theme.DARK);
    try {
      var tabs = onEdt(() -> WorkspaceTestSupport.component(browser, JTabbedPane.class));
      awaitText(
          onEdt(() -> named(browser, JTextArea.class, "renderDetails")),
          text -> text.startsWith("No saved images for this plan."),
          () -> tabs.setSelectedIndex(1),
          "read-only empty state for renders");
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(named(browser, JButton.class, "renderEmptyAction").isVisible());
        assertFalse(named(browser, JButton.class, "planBrowserNext").isVisible());
      });
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  @Test
  void refusesRenderFolderLinkAddedAfterPlanInspection() throws Exception {
    Path selected = copyStagedPlan();
    Path renders = copyRenders(selected);
    var browser = openPlan(selected, Theme.DARK);
    try {
      Path outside = Files.move(renders, temporary.resolve("other-renders"));
      Files.createSymbolicLink(renders, outside);
      assertRenderRefusal(browser, "Symbolic link in renders path");
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  private static void assertRenderRefusal(PlanBrowser browser, String reason) throws Exception {
    var tabs = onEdt(() -> WorkspaceTestSupport.component(browser, JTabbedPane.class));
    awaitText(
        onEdt(() -> named(browser, JTextArea.class, "renderDetails")),
        text -> text.contains(reason),
        () -> tabs.setSelectedIndex(1),
        reason);
    assertFalse(onEdt(() -> named(browser, JButton.class, "renderImageSize").isEnabled()));
  }

  private static void openRenderTabWithKeyboard(JTabbedPane tabs) {
    assertTrue(tabs.isFocusable() && tabs.isEnabledAt(1));
    var key = KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0);
    var binding = tabs.getInputMap(JComponent.WHEN_FOCUSED).get(key);
    assertNotNull(binding);
    var action = tabs.getActionMap().get(binding);
    assertNotNull(action);
    action.actionPerformed(new ActionEvent(tabs, ActionEvent.ACTION_PERFORMED, binding.toString()));
    assertEquals("Renders", tabs.getTitleAt(tabs.getSelectedIndex()));
  }

  private static PlanBrowser openPlan(Path directory, Theme theme) throws Exception {
    var browser =
        onEdt(() -> {
          StudioTheme.install(theme);
          return new PlanBrowser(directory, () -> {});
        });
    awaitListSize(onEdt(() -> list(browser).getModel()), 1);
    selectPlan(browser);
    return browser;
  }

  private static void selectPlan(PlanBrowser browser) throws Exception {
    awaitText(
        onEdt(() -> details(browser)),
        text -> text.startsWith("Saved plan "),
        () -> browser.defaultButton().doClick(),
        "details of the standalone plan");
  }

  private static void awaitRender(JTextArea details, String hash, Runnable select)
      throws Exception {
    awaitText(
        details,
        text ->
            text.contains("PNG SHA-256: sha256:" + hash)
                && text.startsWith("Image format and hash checked."),
        select,
        "checked render " + hash);
  }

  private static void assertSummary(PlanBrowser browser, Path selected) {
    var details = details(browser);
    var text = details.getText();
    assertTrue(text.contains(selected.toAbsolutePath().normalize().toString()), text);
    assertTrue(text.contains("Saved plan " + selected.getFileName()), text);
    assertTrue(text.contains("255 added, 1 replaced\n3 stages, up to 100 cells per stage"), text);
    assertViewport(details);
  }

  private static void assertImageVisible(PlanBrowser browser) {
    var image = named(browser, JComponent.class, "renderImage");
    assertTrue(Buttons.acts(named(browser, JButton.class, "renderImageSize")));
    assertFalse(named(browser, JButton.class, "renderEmptyAction").isVisible());
    assertViewport(image);
  }

  private static void assertViewport(JComponent content) {
    var scroll = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, content);
    assertTrue(scroll.isVisible());
    assertTrue(scroll.getViewport().getWidth() >= 100);
    assertTrue(scroll.getViewport().getHeight() >= 100);
  }

  private static void capture(
      PlanBrowser browser, Path output, Theme theme, String suffix, Runnable check)
      throws Exception {
    var image =
        onEdt(() -> {
          var size = browser.getPreferredSize();
          assertEquals(DialogScaffold.Width.WIDE.pixels(), size.width);
          browser.setSize(size);
          layout(browser);
          check.run();
          var painted = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
          var graphics = painted.createGraphics();
          try {
            browser.printAll(graphics);
          } finally {
            graphics.dispose();
          }
          return painted;
        });
    ImageIO.write(
        image,
        "png",
        output
            .resolve("standalone-plan-" + theme.id() + "-" + image.getWidth() + suffix + ".png")
            .toFile());
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private Path copyStagedPlan() throws Exception {
    Path source =
        Path.of(getClass().getResource("/contracts/plan-directory/staged/.ae/plans").toURI());
    try (var plans = Files.list(source)) {
      source = plans.findFirst().orElseThrow();
    }
    Path selected = temporary.resolve(source.getFileName());
    try (var paths = Files.walk(source)) {
      for (var path : paths.toList()) {
        var target = selected.resolve(source.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectory(target);
        else Files.copy(path, target);
      }
    }
    return selected;
  }

  private Path copyRenders(Path selected) throws Exception {
    var source =
        Path.of(
            getClass()
                .getResource("/contracts/render-live/" + RealRenderFixture.PLAN + "/renders")
                .toURI());
    Path renders = Files.createDirectory(selected.resolve("renders"));
    for (var filename : List.of("iso.change.png", "top.change.png")) {
      Files.copy(source.resolve(filename), renders.resolve(filename));
    }
    // Exercise the detached layout with real render bytes. The index names the staged test plan.
    Files.writeString(
        renders.resolve("renders.json"),
        Files.readString(source.resolve("renders.json"))
            .replace(RealRenderFixture.PLAN, selected.getFileName().toString()));
    return renders;
  }

  private static JList<?> list(ArtifactBrowser panel) {
    return WorkspaceTestSupport.component(panel, JList.class);
  }

  private static JTextArea details(Container root) {
    return named(root, JTextArea.class, "planBrowserDetails");
  }

  private static JComboBox<?> views(Container root) {
    return named(root, JComboBox.class, "renderViews");
  }
}
