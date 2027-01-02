package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The Plan pane says how the last Apply of the plan it shows ended.
class PlanResultTest {
  private static final Path SITE = Path.of("..", "demo", "sites", "neotrains-east");
  private static final String APPLIED = "p-b2c9f0a440a1e064";
  private static final String OTHER = "p-6078b9ce6df0ac89";
  private static final WorldChangeResult DIFFERS =
      new WorldChangeResult(
          APPLIED,
          Banner.Kind.WARN,
          "Applied, but 3 cells differ",
          "The world was read again after the command, and some of what was checked does not match."
              + " Open the check in Run for the cells.",
          "view.runs",
          "Open Run");

  private static final WorldChangeResult CHECKED =
      new WorldChangeResult(
          APPLIED, Banner.Kind.INFO, "Applied and checked", "The world matches.", null, null);

  private static Component named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested && named(nested, name) != null)
        return named(nested, name);
    }
    return null;
  }

  private static ActionContext recording(List<String> dispatched) {
    return new ActionContext() {
      public void run(String id) {
        dispatched.add(id);
      }

      public String commandLine(String id) {
        return null;
      }

      public void status(String text) {}
    };
  }

  private static void layout(Container part) {
    part.doLayout();
    for (var child : part.getComponents()) if (child instanceof Container next) layout(next);
  }

  @Test
  void theOfferFollowsThePlanPutAwayWhateverTheResult() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new PlanPane(SITE, plan -> {});
      var dispatched = new ArrayList<String>();
      pane.attachActions(recording(dispatched));
      pane.showPlan(APPLIED, PlanInspection.inspect(SITE, APPLIED));
      var compare = (JButton) named(pane, "selectedPlanComparison");
      var row = compare.getParent();
      assertFalse(row.isVisible());

      pane.comparisonPutAway(APPLIED);
      assertTrue(row.isVisible(), "a plan closed from the bar has no build result");
      assertEquals("Show comparison", compare.getText());
      compare.doClick(0);
      assertEquals(List.of("scene.toggle-plan"), dispatched);

      pane.result(
          new WorldChangeResult(
              OTHER, Banner.Kind.INFO, "Rolled back", "The world matches.", null, null));
      assertTrue(row.isVisible(), "the last result is about another plan");
      pane.showPlan(OTHER, PlanInspection.inspect(SITE, OTHER));
      assertFalse(row.isVisible(), "the comparison put away is another plan's");
      pane.showPlan(APPLIED, PlanInspection.inspect(SITE, APPLIED));
      assertTrue(row.isVisible());

      pane.comparisonPutAway(null);
      assertFalse(row.isVisible());
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theResultShowsWithThePlanItIsAboutAndNoOther(Theme theme) throws Exception {
    var image = new BufferedImage(320, 640, BufferedImage.TYPE_INT_ARGB);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var pane = new PlanPane(SITE, plan -> {});
      var dispatched = new ArrayList<String>();
      pane.attachActions(recording(dispatched));
      pane.showPlan(APPLIED, PlanInspection.inspect(SITE, APPLIED));
      var row = named(pane, "selectedPlanResult");
      assertFalse(row.isVisible());

      pane.result(DIFFERS);
      assertTrue(row.isVisible());
      var step = (JButton) named(pane, "selectedPlanResultStep");
      assertEquals("Open Run", step.getText());
      step.doClick();
      assertEquals(List.of("view.runs"), dispatched);
      pane.setSize(image.getWidth(), image.getHeight());
      for (int pass = 0; pass < 3; pass++) layout(pane);
      assertTrue(row.getHeight() > 0);
      var graphics = image.createGraphics();
      pane.printAll(graphics);
      graphics.dispose();

      pane.showPlan(OTHER, PlanInspection.inspect(SITE, OTHER));
      assertFalse(row.isVisible(), "the result is about another plan");
      pane.showPlan(APPLIED, PlanInspection.inspect(SITE, APPLIED));
      assertTrue(row.isVisible());
      pane.result(null);
      assertFalse(row.isVisible());
    });
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    ImageIO.write(
        image, "png", output.resolve("plan-result-differs-" + theme.id() + ".png").toFile());
  }
}
