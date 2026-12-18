package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class ArtifactBrowserTest {

  @ParameterizedTest
  @EnumSource(Theme.class)
  void emptyBrowsersOfferWorkingPlanAndOpenSiteButtons(Theme theme) throws Exception {
    var requested = new ArrayList<String>();
    var browser = new AtomicReference<ArtifactBrowser>();
    var demo = new AtomicReference<ArtifactBrowser>();
    var listingReleased = new CountDownLatch(1);
    var ready = new CountDownLatch(1);
    var actions =
        new org.assemblyengine.studio.actions.ActionContext() {
          public void run(String id) {
            requested.add(id);
          }

          public String commandLine(String id) {
            return null;
          }

          public void status(String text) {}
        };
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var empty =
          new PlanBrowser(
              new PlanBrowser.Backend() {
                public PlanInspection.Discovery discover() {
                  try {
                    assertTrue(listingReleased.await(5, TimeUnit.SECONDS));
                  } catch (InterruptedException e) {
                    throw new AssertionError(e);
                  }
                  return new PlanInspection.Discovery(
                      PlanInspection.DiscoveryStatus.ABSENT,
                      "Plans directory is absent",
                      List.of());
                }

                public PlanInspection.Result inspect(String id) {
                  throw new AssertionError("No plan can be selected");
                }
              });
      browser.set(empty);
      empty.attachActions(actions);
      var create = emptyAction(empty);
      create.addPropertyChangeListener(
          "enabled",
          event -> {
            if (create.isEnabled()) ready.countDown();
          });
      assertFalse(create.isVisible());

      var noSite = new ArtifactBrowser("Plan", null, () -> {});
      demo.set(noSite);
      noSite.attachActions(actions);
      var open = emptyAction(noSite);
      assertEquals("Open site…", open.getText());
      assertTrue(open.isVisible() && open.isEnabled() && open.isFocusable());
      open.doClick();
    });
    try {
      listingReleased.countDown();
      assertTrue(ready.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        var plan = emptyAction(browser.get());
        assertEquals("Create plan…", plan.getText());
        assertTrue(plan.isVisible() && plan.isEnabled() && plan.isFocusable());
        plan.doClick();
        assertEquals(List.of("file.open-site", "plan.again"), requested);
      });
      ArtifactBrowserRefreshTest.capture(browser.get(), theme, "empty");
      ArtifactBrowserRefreshTest.capture(demo.get(), theme, "no-site");
    } finally {
      listingReleased.countDown();
      SwingUtilities.invokeAndWait(() -> {
        browser.get().close();
        demo.get().close();
      });
    }
  }

  public static <T extends java.awt.Component> T named(
      java.awt.Container root, Class<T> type, String name) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child) && name.equals(child.getName())) return type.cast(child);
      if (child instanceof java.awt.Container nested) {
        var found = named(nested, type, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static JButton emptyAction(java.awt.Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof javax.swing.JButton button
          && "planBrowserEmptyAction".equals(button.getName())) {
        org.junit.jupiter.api.Assertions.assertNotNull(
            javax.swing.SwingUtilities.getAncestorOfClass(
                org.assemblyengine.studio.ui.EmptyState.class, button));
        return button;
      }
      if (child instanceof java.awt.Container nested) {
        var found = emptyAction(nested);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void listingOwnsIdsAndRejectsNulls() {
    var source = new ArrayList<>(List.of("first"));
    var listing = new ArtifactBrowser.Listing(source, "Available");
    source.add("second");
    assertEquals(List.of("first"), listing.ids());
    assertThrows(UnsupportedOperationException.class, () -> listing.ids().add("third"));
    assertThrows(NullPointerException.class, () -> new ArtifactBrowser.Listing(null, "Available"));
    assertThrows(
        NullPointerException.class, () -> new ArtifactBrowser.Listing(List.of("first"), null));
    var withNull = new ArrayList<String>();
    withNull.add(null);
    assertThrows(
        NullPointerException.class, () -> new ArtifactBrowser.Listing(withNull, "Available"));
  }
}
