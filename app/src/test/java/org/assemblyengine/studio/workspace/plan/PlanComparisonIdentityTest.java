package org.assemblyengine.studio.workspace.plan;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlanComparisonIdentityTest {
  private static final String FIRST = "p-0000000000000001";
  private static final String LISTED = "p-0000000000000002";
  private static final String REPLACEMENT = "p-0000000000000003";

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aManifestWithAnotherIdRequiresDiscoveryBeforeReview(boolean firstMissing) throws Exception {
    var catalog = new ChangedCatalog(firstMissing);
    var browser =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var panel = new PlanComparisonBrowser(catalog);
          panel.seed(FIRST, LISTED);
          return panel;
        });
    try {
      var retry = onEdt(() -> find(browser, "planComparisonRead", JButton.class));
      var first = onEdt(() -> find(browser, "planComparisonA", JComboBox.class));
      var destination = onEdt(() -> find(browser, "planComparisonB", JComboBox.class));
      awaitState(() -> retry.getText().equals("Retry"), "retry after a changed manifest ID");

      SwingUtilities.invokeAndWait(() -> {
        assertEquals(LISTED, destination.getSelectedItem());
        assertEquals(
            "Wait for Studio to read two different plans.",
            browser.unavailable(PlanComparisonBrowser.APPLY));
        BlockedButtons.assertInert(find(browser, PlanComparisonBrowser.RENDER, JButton.class));
        BlockedButtons.assertInert(find(browser, PlanComparisonBrowser.APPLY, JButton.class));
        assertTrue(
            find(browser, "planComparisonRawDetailsOutput", JTextArea.class)
                .getText()
                .contains("Plan B: " + LISTED + "\nSaved manifest plan ID: " + REPLACEMENT));
        retry.doClick(0);
      });
      awaitState(() -> destination.isEnabled(), "rediscovery of the remaining plans");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(FIRST, first.getSelectedItem());
        assertNull(destination.getSelectedItem());
        assertEquals(REPLACEMENT, destination.getItemAt(2));
      });
      assertEquals(2, catalog.discoveries.get());
      assertEquals(0, catalog.cellComparisons.get());
    } finally {
      SwingUtilities.invokeAndWait(browser::close);
    }
  }

  private static final class ChangedCatalog implements PlanComparisonBrowser.Backend {
    private final boolean firstMissing;
    private final AtomicInteger discoveries = new AtomicInteger();
    private final AtomicInteger cellComparisons = new AtomicInteger();

    ChangedCatalog(boolean firstMissing) {
      this.firstMissing = firstMissing;
    }

    @Override
    public PlanInspection.Discovery discover() {
      String destination = discoveries.incrementAndGet() == 1 ? LISTED : REPLACEMENT;
      return new PlanInspection.Discovery(
          PlanInspection.DiscoveryStatus.AVAILABLE, "Available", List.of(FIRST, destination));
    }

    @Override
    public PlanInspection.Result inspect(String id) {
      if (id.equals(FIRST) && firstMissing)
        return new PlanInspection.Result(PlanInspection.Status.ABSENT, "Manifest is missing", null);
      var manifest =
          new PlanInspection.Manifest(
              id.equals(LISTED) ? REPLACEMENT : id,
              false,
              1,
              new PlanInspection.Provenance("design", "snapshot", "build"),
              List.of("iso"));
      return new PlanInspection.Result(PlanInspection.Status.UNVERIFIED, "Saved details", manifest);
    }

    @Override
    public String cells(
        String from, String to, PlanInspection.Result first, PlanInspection.Result second) {
      cellComparisons.incrementAndGet();
      return "Cell comparison";
    }
  }

  private static <T extends Component> T find(Container root, String name, Class<T> type) {
    if (name.equals(root.getName())) return type.cast(root);
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return type.cast(child);
      if (child instanceof Container container) {
        var nested = find(container, name, type);
        if (nested != null) return nested;
      }
    }
    return null;
  }
}
