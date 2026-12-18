package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Defaults choose what a mutation form starts with, and never touch a review in flight.
class MutationDefaultsTest {
  private static final String PLAN_A = "p-aaaaaaaaaaaaaaaa";
  private static final String PLAN_B = "p-bbbbbbbbbbbbbbbb";
  private static final String RECEIPT = "r-000000000002";
  @TempDir Path temp;
  // A servers file is machine-local and never in the site, so it has a folder of its own.
  @TempDir Path machine;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void missingPlansOfferAWorkingPlanButtonWithoutReviewingOrApplying() throws Exception {
    var requested = new java.util.ArrayList<String>();
    var servers =
        java.nio.file.Files.writeString(
            machine.resolve("servers.json"),
            """
            {"main":{"key":"abc","port":25565,"sandbox":true,"sites":["%s"]}}
            """
                .formatted(temp.toAbsolutePath().normalize()));
    var missing =
        CommandTestHooks.loadDefaults(
            temp,
            null,
            null,
            null,
            null,
            org.assemblyengine.studio.settings.SiteState.empty()
                .withServers(servers, "main", null));
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          panel((mode, engine, site, config, server, id) -> {
            throw new AssertionError("Choosing Plan must not review or apply");
          });
      try {
        panel.attachActions(
            new org.assemblyengine.studio.actions.ActionContext() {
              public void run(String id) {
                requested.add(id);
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}
            });
        panel.refreshDefaults(missing);
        var plan = (JButton) named(panel, "mutationNext");
        assertEquals("Create plan…", plan.getText());
        assertTrue(plan.isVisible() && plan.isEnabled());
        assertFalse(((JButton) named(panel, "mutationSubmit")).isEnabled());
        plan.doClick();
        assertEquals(List.of("plan.again"), requested);
      } finally {
        panel.close();
      }
    });
  }

  private CommandDefaults defaults(String plan, String server) {
    return defaults(plan, server, List.of(PLAN_A, PLAN_B));
  }

  private CommandDefaults defaults(String plan, String server, List<String> plans) {
    return new CommandFixture(temp)
        .plans(plans, plan)
        .receipts(List.of(RECEIPT, "r-000000000001"), RECEIPT)
        .rollback(List.of(RECEIPT))
        .servers(machine.resolve("servers.json"), List.of("sandbox", "other"), server)
        .build();
  }

  private MutationPanel panel(MutationPanel.Capture capture) {
    return new MutationPanel(
        temp,
        null,
        new MutationRuns(),
        MutationReview.Mode.APPLY,
        WorkspaceEngine.fixed(new Engine(Path.of("/stand-in-engine/ae"))),
        capture);
  }

  /// A component by name. The review and the run button take turns as the primary, so the one that
  /// is not in the button row is asked of the panel.
  private static Component named(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = named(container, name);
        if (found != null) return found;
      }
    }
    return root instanceof MutationPanel panel ? panel.button(name) : null;
  }

  private static String text(Container root, String name) {
    return ((JTextField) named(root, name)).getText();
  }

  @Test
  void theFirstPlanServerAndFileFillApplyAndRollBackUsesAnApplyReceipt() throws Exception {
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] = panel((mode, engine, site, config, server, id) -> null);
      panel[0].refreshDefaults(defaults(PLAN_B, "sandbox"));
      assertEquals(PLAN_B, text(panel[0], "mutationArtifact"));
      assertEquals("sandbox", text(panel[0], "mutationServer"));
      assertEquals(
          machine.resolve("servers.json").toString(), text(panel[0], "mutationConfiguration"));
      assertNull(named(panel[0], "mutationMode"));
      var rollback =
          new MutationPanel(
              temp,
              null,
              new MutationRuns(),
              MutationReview.Mode.ROLLBACK,
              WorkspaceEngine.fixed(new Engine(Path.of("/stand-in-engine/ae"))),
              MutationReview::capture);
      try {
        rollback.refreshDefaults(defaults(PLAN_B, "sandbox"));
        assertEquals(RECEIPT, text(rollback, "mutationArtifact"));
      } finally {
        rollback.close();
      }
      panel[0].close();
    });
  }

  @Test
  void losingTheSelectedPlanRequiresAnotherExplicitChoice() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var apply = panel((mode, engine, site, config, server, id) -> null);
      try {
        apply.refreshDefaults(defaults(PLAN_A, "sandbox"));
        assertEquals(PLAN_A, text(apply, "mutationArtifact"));
        var remaining = defaults(PLAN_B, "sandbox", List.of(PLAN_B));
        apply.refreshDefaults(remaining);
        apply.refreshDefaults(remaining);
        assertEquals("", text(apply, "mutationArtifact"));
        assertFalse(((JButton) named(apply, "mutationReview")).isEnabled());

        var picker = (javax.swing.JComboBox<?>) named(apply, "mutationArtifactPicker");
        picker.setSelectedItem(PLAN_B);
        apply.refreshDefaults(remaining);
        assertEquals(PLAN_B, text(apply, "mutationArtifact"));
        assertTrue(((JButton) named(apply, "mutationReview")).isEnabled());
      } finally {
        apply.close();
      }
    });
  }

  @Test
  void aReviewInFlightKeepsItsInputsWhenDefaultsRefresh() throws Exception {
    var captured = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var arguments = new AtomicReference<List<Object>>();
    var panel = new MutationPanel[1];
    SwingUtilities.invokeAndWait(() -> {
      panel[0] =
          panel((mode, engine, site, config, server, id) -> {
            arguments.set(List.of(mode, site, config, server, id));
            captured.countDown();
            release.await();
            return null;
          });
      panel[0].refreshDefaults(defaults(PLAN_A, "sandbox"));
      ((JButton) named(panel[0], "mutationReview")).doClick();
    });
    try {
      assertTrue(captured.await(5, TimeUnit.SECONDS));
      assertEquals(
          List.of(
              MutationReview.Mode.APPLY,
              temp.toAbsolutePath().normalize(),
              machine.resolve("servers.json").toAbsolutePath().normalize(),
              "sandbox",
              PLAN_A),
          arguments.get());
      SwingUtilities.invokeAndWait(() -> {
        panel[0].refreshDefaults(defaults(PLAN_B, "other"));
        assertEquals(PLAN_A, text(panel[0], "mutationArtifact"));
        assertEquals("sandbox", text(panel[0], "mutationServer"));
        var ack = (JCheckBox) named(panel[0], "mutationAcknowledgement");
        assertFalse(ack.isEnabled());
        assertFalse(((JButton) named(panel[0], "mutationSubmit")).isEnabled());
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(panel[0]::close);
    }
  }
}
