package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.HierarchyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.PlanMaterials;
import org.assemblyengine.studio.artifacts.RealRenderFixture;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandFlowFacts;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.assemblyengine.studio.workspace.command.PlanOutOfDate;
import org.assemblyengine.studio.workspace.command.SnapshotAge;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.worldchange.EarthworksPlanFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class PlanPaneTest {
  private static final String PLAN = RealRenderFixture.PLAN;
  private static final Instant PLAN_MODIFIED = Instant.parse("2026-11-17T12:00:00Z");
  @TempDir Path site;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsStagingAndDistinctMaterialsForAnEnginePlan(Theme theme) throws Exception {
    var fixture = EarthworksPlanFixture.create(site, "5");
    var root = fixture.site();
    var id = fixture.planId();
    var result = PlanInspection.inspect(root, id);
    var catalogue = SiteArtifacts.read(root);
    assertEquals(PlanCells.Status.AVAILABLE, result.cells().status());
    assertEquals(new PlanInspection.Staging(8, 5), result.manifest().staging().orElseThrow());
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(root, plan -> fail("No plan run"));
        });
    try {
      var metadata = new PlanPane.Metadata("File date", PlanPane.ApplyReceipt.NOT_FOUND, "Current");
      edt(() -> pane.showPlan(id, result, metadata, SiteArtifacts.planModified(root, id)))
          .get(10, TimeUnit.SECONDS);
      edt(() -> {
        // A command can finish and its cells can be read before the catalogue publishes it.
        showComparedPlan(pane, catalogue, id, PlanDesignMatch.CONFIRMED);
        var rows = (JList<?>) find(pane, "planRecords");
        var row = rows.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
        assertTrue(row.getAccessibleName().contains("Has block changes"));
        return null;
      });
      capture(pane, 240, 240, "staged-plan-summary-" + theme.id());
      edt(() -> {
        assertVisibleStaging(pane);
        pane.showMaterial();
        return null;
      });
      capture(pane, 240, 540, "staged-plan-material-" + theme.id());
      edt(() -> {
        var table = (JTable) find(pane, "planMaterialBlocks");
        assertEquals(2, table.getRowCount());
        var displayed = new HashSet<String>();
        for (int row = 0; row < table.getRowCount(); row++) {
          var cell = (JLabel) table.prepareRenderer(table.getCellRenderer(row, 0), row, 0);
          var full = (String) table.getValueAt(row, 0);
          assertEquals(full, cell.getToolTipText());
          assertEquals(full, cell.getAccessibleContext().getAccessibleName());
          assertTrue(full.endsWith(cell.getText().replace("…", "")) && cell.getText().length() > 1);
          assertTrue(displayed.add(cell.getText()), "Each block ID must look different");
        }
        var newer = new SiteArtifacts.Plan(id, Instant.now().plusSeconds(1), false, true);
        showComparedPlan(
            pane, new SiteArtifacts.Snapshot(List.of(newer), List.of()), id, PlanDesignMatch.DATES);
        var rows = (JList<?>) find(pane, "planRecords");
        var row = rows.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
        assertTrue(row.getAccessibleName().contains("Cells not read"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static void assertVisibleStaging(PlanPane pane) throws Exception {
    // The counts are figures that read as their sentence, and the text under them says the rest.
    assertEquals("40 writes, 0 clears", counts(pane));
    var summary = (JTextArea) find(pane, "selectedPlanSummary");
    assertEquals("8 stages, up to 5 cells per stage", summary.getText());
    assertEquals(summary.getText(), summary.getAccessibleContext().getAccessibleName());
    var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, summary);
    assertNotNull(viewport);
    var bounds =
        SwingUtilities.convertRectangle(summary.getParent(), summary.getBounds(), viewport);
    assertTrue(
        viewport.getVisibleRect().contains(bounds), "The summary must fit without scrolling");
    var end = summary.modelToView2D(summary.getDocument().getLength());
    assertTrue(summary.getVisibleRect().contains(end.getBounds()));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void paintsTheEmptyPlanPane(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> fail("No plan selected"));
        });
    try {
      capture(pane, 320, 380, "plan-none-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// With a saved plan listed above it and none chosen, the empty state points to the list rather
  /// than saying plans will appear, and says so again once the list is empty.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void theEmptyStateAsksForAChoiceWhenPlansAreListed(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> {});
        });
    var listed =
        new SiteArtifacts.Snapshot(
            List.of(new SiteArtifacts.Plan("plan-a", Instant.EPOCH, false, true)), List.of());
    try {
      edt(() -> {
        var hint = (JLabel) find(pane, "selectedPlanEmptyHint");
        assertEquals(PlanPane.NO_PLANS, hint.getText());
        pane.records.showRecords(listed, Map.of(), null);
        assertTrue(pane.records.isVisible());
        assertEquals(PlanPane.CHOOSE_PLAN, hint.getText());
        return null;
      });
      edt(() -> {
        pane.showHistory();
        return null;
      });
      capture(pane, 320, 380, "plan-history-" + theme.id());
      edt(() -> {
        pane.showSummary();
        return null;
      });
      edt(() -> {
        pane.records.showRecords(new SiteArtifacts.Snapshot(List.of(), List.of()), Map.of(), null);
        assertEquals(PlanPane.NO_PLANS, ((JLabel) find(pane, "selectedPlanEmptyHint")).getText());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// The lead's heading opens the pane at the content inset the Site and Inspector panes use, so
  /// switching between the tabs leaves their first lines on the same row.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void theLeadOpensAtTheSharedPaneInset(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> {});
        });
    try {
      edt(() -> {
        pane.lead(new PlanLead.State("The design has changes to plan.", null, null));
        return null;
      });
      edt(() -> {
        pane.setSize(320, 380);
        layout(pane);
        assertNull(labelled(pane.planLead(), "Current design"));
        var heading = (JLabel) find(pane, "selectedPlanTitle");
        assertEquals("No plan yet", heading.getText());
        var at = SwingUtilities.convertPoint(heading.getParent(), heading.getLocation(), pane);
        assertEquals(PaneContent.inset(), at.x, "leading inset");
        assertEquals(PaneContent.inset(), at.y, "top inset");
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void noSelectedPlanOnlyOffersPlanningWhenItIsNext() throws Exception {
    var requested = new ArrayList<String>();
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var pane =
          new PlanPane(
              site,
              id -> {
                throw new AssertionError("No plan selected");
              });
      try {
        pane.attachActions(
            new ActionContext() {
              public void run(String id) {
                requested.add(id);
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}

              public boolean primaryCommand(String id) {
                return id.equals("plan.again");
              }
            });
        pane.lead(new PlanLead.State("Create a plan for the current design.", null, "plan.again"));
        var create = (JButton) find(pane, "selectedPlanCreate");
        assertNull(find(pane, "selectedPlanSelect"));
        assertFalse(create.isVisible(), "the header has the step");
        var step = (JButton) find(pane, "planLeadStep");
        assertTrue(step.isVisible() && Buttons.acts(step));
        assertNotNull(SwingUtilities.getAncestorOfClass(PlanLead.class, step));
        step.doClick();
        pane.showMaterial();
        assertNull(find(pane, "materialEmptyAction"));
        assertEquals(List.of("plan.again"), requested);
        assertNull(pane.selectedPlanId());
      } finally {
        pane.close();
      }
      return null;
    });
  }

  @Test
  void aPlanWithNoSavedImagesOpensRenderForTheFullSelectedPlan() throws Exception {
    var requested = new AtomicReference<String>();
    var pane =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new PlanPane(site, requested::set);
        });
    try {
      edt(() -> pane.showPlan(PLAN, inspectedClear())).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertEquals(PLAN, pane.selectedPlanId());
        assertFalse(pane.renders().isVisible());
        assertTrue(
            ((JTextArea) find(pane, "recordedMaterialCounts"))
                .getText()
                .contains("Cells to write: 0"));
        ((JButton) find(pane, "renderPlan")).doClick();
        assertEquals(PLAN, requested.get());
        requested.set(null);
        pane.showReceipt(new ReceiptSummary(id -> {}, id -> {}, id -> {}));
        BlockedButtons.assertInert((JButton) find(pane, "renderPlan"));
        ((JButton) find(pane, "renderPlan")).doClick();
        assertNull(requested.get());
        pane.clearPlan();
        assertNull(pane.selectedPlanId());
        BlockedButtons.assertInert((JButton) find(pane, "renderPlan"));
        assertThrows(IllegalArgumentException.class, () -> pane.showPlan("p-0000", inspected()));
        var other =
            new PlanInspection.Result(
                PlanInspection.Status.UNVERIFIED,
                "Inspected",
                new PlanInspection.Manifest(
                    "p-0000000000000002",
                    false,
                    0,
                    new PlanInspection.Provenance("model", "snapshot", "build"),
                    List.of("iso")));
        assertThrows(IllegalArgumentException.class, () -> pane.showPlan(PLAN, other));
        return null;
      });
    } finally {
      edt(() -> {
        pane.close();
        return null;
      });
    }
  }

  @Test
  void readableHeaderDisclosesDetailsAndOpensParentConfirmationsWithoutRunningCommands()
      throws Exception {
    var rendered = new AtomicReference<String>();
    var applied = new AtomicReference<String>();
    var pane =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var view = new PlanPane(site, rendered::set);
          view.onApply(applied::set);
          return view;
        });
    try {
      var metadata =
          new PlanPane.Metadata(
              "Confirmed 17 Nov 2026, 12:00",
              PlanPane.ApplyReceipt.NOT_FOUND,
              "Matches current design");
      edt(() -> pane.showPlan(PLAN, inspectedClear(), metadata)).get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        assertReadableHeaderAndDetails(pane);
        assertMetadataUpdatePreservesDetails(pane, metadata);
        assertPlanActions(pane, rendered, applied);
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static final String CURRENT = "p-0000000000000002";

  @ParameterizedTest
  @EnumSource(Theme.class)
  void withNoPlanTheHeaderStillHoldsApplyAndRenderBlockedWithTheReason(Theme theme)
      throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> {});
        });
    try {
      edt(() -> {
        pane.lead(
            new PlanLead.State("Create a plan for the current design.", "sandbox", "plan.again"));
        return null;
      });
      capture(pane, 320, 380, "plan-header-no-plan-" + theme.id());
      edt(() -> {
        assertEquals("No plan yet", ((JLabel) find(pane, "selectedPlanTitle")).getText());
        for (var name : List.of("applyPlan", "renderPlan")) {
          var button = (JButton) find(pane, name);
          assertTrue(button.isVisible());
          assertFalse(Buttons.acts(button));
          assertEquals("Create a plan first.", button.getToolTipText());
          assertNotNull(SwingUtilities.getAncestorOfClass(PlanLead.class, button));
        }
        assertEquals("Apply sends this plan to sandbox.", pane.planLead().destination());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theCurrentPlanHasItsActionsInTheHeaderWithinTheVisiblePane(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          var view = new PlanPane(site, id -> {});
          view.onApply(id -> {});
          return view;
        });
    try {
      var metadata =
          new PlanPane.Metadata(
              "Confirmed 17 Nov 2026, 12:00",
              PlanPane.ApplyReceipt.NOT_FOUND,
              "Matches current design");
      edt(() -> pane.showPlan(PLAN, inspectedClear(), metadata)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        pane.lead(new PlanLead.State("The design matches this plan.", "sandbox", null, PLAN));
        return null;
      });
      capture(pane, 320, 380, "plan-header-ready-" + theme.id());
      edt(() -> {
        var apply = (JButton) find(pane, "applyPlan");
        assertNotNull(SwingUtilities.getAncestorOfClass(PlanLead.class, apply));
        var bounds = SwingUtilities.convertRectangle(apply.getParent(), apply.getBounds(), pane);
        assertTrue(new java.awt.Rectangle(0, 0, 320, 380).contains(bounds), "visible unscrolled");
        assertTrue(apply.isVisible() && Buttons.acts(apply));
        assertFalse(pane.planLead().showCurrent().getParent().getParent().isVisible());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void anEarlierPlanSaysSoAndOffersTheCurrentOne(Theme theme) throws Exception {
    var dispatched = new ArrayList<String>();
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          var view = new PlanPane(site, id -> {});
          view.attachActions(
              new ActionContext() {
                public void run(String id) {
                  dispatched.add(id);
                }

                public String commandLine(String id) {
                  return null;
                }

                public void status(String text) {}
              });
          return view;
        });
    try {
      var metadata =
          new PlanPane.Metadata(
              "Confirmed 17 Nov 2026, 12:00",
              PlanPane.ApplyReceipt.NOT_FOUND,
              "The design changed after this plan.");
      edt(() -> {
        pane.lead(new PlanLead.State("The design matches a newer plan.", null, null, CURRENT));
        return null;
      });
      edt(() -> pane.showPlan(PLAN, inspectedClear(), metadata)).get(5, TimeUnit.SECONDS);
      capture(pane, 320, 380, "plan-header-earlier-" + theme.id());
      edt(() -> {
        assertTrue(find(pane, "planLeadEarlier").isVisible());
        assertEquals("The design changed after this plan.", pane.planLead().sentence());
        var link = (JButton) find(pane, "planLeadShowCurrent");
        link.doClick();
        assertEquals(List.of("go.newest-plan"), dispatched);
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aReceiptHidesApplyAndRenderAndTurnsOffMaterial(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> {});
        });
    try {
      edt(() -> {
        pane.lead(new PlanLead.State("The design matches a newer plan.", "sandbox", null, CURRENT));
        var summary = new ReceiptSummary(id -> {}, id -> {}, id -> {});
        summary.loading(
            new SiteArtifacts.Receipt(
                "r-00000000000000a1", PLAN, "apply", "done", "local", Instant.EPOCH));
        pane.showReceipt(summary);
        return null;
      });
      capture(pane, 320, 380, "plan-header-receipt-" + theme.id());
      edt(() -> {
        // The header's title is what names a receipt as a receipt, now that the summary has no
        // line of its own saying so.
        assertEquals("Receipt r-a1", ((JLabel) find(pane, "selectedPlanTitle")).getText());
        assertEquals(
            "r-00000000000000a1",
            ((JLabel) find(pane, "selectedPlanTitle")).getToolTipText(),
            "the full ID is the tooltip");
        assertFalse(find(pane, "planLeadEarlier").isVisible(), "a receipt is not an earlier plan");
        assertFalse(find(pane, "applyPlan").isVisible());
        assertFalse(find(pane, "renderPlan").isVisible());
        assertFalse(tabs(pane).isEnabledAt(1));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void choosingInHistoryShowsTheSummaryTab() throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(Theme.LIGHT);
          return new PlanPane(site, id -> {});
        });
    try {
      var chosen = new ArrayList<String>();
      var listed =
          new SiteArtifacts.Snapshot(
              List.of(new SiteArtifacts.Plan(PLAN, Instant.EPOCH, false, true)), List.of());
      edt(() -> {
        pane.onSelection(chosen::add, chosen::add);
        pane.records.showRecords(listed, Map.of(), null);
        tabs(pane).setSelectedIndex(2);
        return null;
      });
      edt(() -> {
        assertEquals("History", tabs(pane).getTitleAt(tabs(pane).getSelectedIndex()));
        ((JList<?>) find(pane, "planRecords")).setSelectedIndex(0);
        assertEquals(List.of(PLAN), chosen, "the row reached the caller");
        assertEquals("Summary", tabs(pane).getTitleAt(tabs(pane).getSelectedIndex()));
        pane.showHistory();
        assertEquals("History", tabs(pane).getTitleAt(tabs(pane).getSelectedIndex()));
        pane.showSummary();
        assertEquals("Summary", tabs(pane).getTitleAt(tabs(pane).getSelectedIndex()));
        pane.showHistory();
        assertEquals("History", tabs(pane).getTitleAt(tabs(pane).getSelectedIndex()));
        assertNotNull(find(pane, "planHistoryCompare"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void theStateChipLeavesWithThePlanItDescribes() throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(Theme.LIGHT);
          return new PlanPane(site, id -> {});
        });
    try {
      var metadata =
          new PlanPane.Metadata(
              "Confirmed 17 Nov 2026, 12:00", PlanPane.ApplyReceipt.NOT_FOUND, "");
      edt(() -> pane.showPlan(PLAN, inspectedClear(), metadata)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertNotNull(find(pane, "selectedPlanState"));
        var summary = new ReceiptSummary(id -> {}, id -> {}, id -> {});
        summary.loading(
            new SiteArtifacts.Receipt(
                "r-00000000000000a1", PLAN, "apply", "done", "local", Instant.EPOCH));
        pane.showReceipt(summary);
        assertNull(find(pane, "selectedPlanState"), "a receipt has no plan chip");
        pane.clearPlan();
        assertNull(find(pane, "selectedPlanState"), "no plan has no chip");
        return null;
      });
      edt(() -> pane.showPlan(PLAN, inspectedClear(), metadata)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertNotNull(find(pane, "selectedPlanState"), "choosing a plan again brings it back");
        pane.clearPlan();
        assertNull(find(pane, "selectedPlanState"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "The design has unsaved changes.",
        "Checking the design against this plan.",
        "The design has newer files.",
        "Waiting for the design to be solved."
      })
  void anEarlierPlanIsNamedAsSuchWhileNoPlanMatchesTheDesign(String sentence) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(Theme.LIGHT);
          return new PlanPane(site, id -> {});
        });
    try {
      var metadata =
          new PlanPane.Metadata(
              "Confirmed 17 Nov 2026, 12:00", PlanPane.ApplyReceipt.NOT_FOUND, "");
      // No plan matches the design, so the standing has no current id, and the newest plan stands
      // in for it.
      var state =
          PlanNotices.leadState(
              new PlanFreshness.CurrentDesignPlan(null, sentence, "plan.again"),
              "sandbox",
              "plan.again",
              CURRENT);
      assertEquals(CURRENT, state.currentId());
      edt(() -> {
        pane.lead(state);
        return null;
      });
      edt(() -> pane.showPlan(PLAN, inspectedClear(), metadata)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertTrue(find(pane, "planLeadEarlier").isVisible(), sentence);
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static void assertReadableHeaderAndDetails(PlanPane pane) {
    var summary = (JTextArea) find(pane, "selectedPlanSummary");
    var date = (JLabel) find(pane, "selectedPlanDate");
    var design = (JTextArea) find(pane, "selectedPlanDesign");
    assertTrue(date.getText().contains("Nov 2026"));
    assertEquals(
        "No completed Apply receipt found", ((JLabel) find(pane, "selectedPlanState")).getText());
    assertEquals("0 writes, 1 clears", counts(pane));
    assertTrue(summary.getText().isEmpty(), "the counts say everything the summary has");
    assertEquals("Matches current design", design.getText());
    assertFalse(design.getParent().isVisible());
    assertEquals("Summary", tabs(pane).getTitleAt(tabs(pane).getSelectedIndex()));
    assertFalse(summary.getText().contains("World snapshot"));
    assertEquals(PLAN, ((JLabel) find(pane, "selectedPlanTitle")).getToolTipText());
    assertEquals("Plan p-1ff8f4e3", ((JLabel) find(pane, "selectedPlanTitle")).getText());
    var disclosure = (JToggleButton) find(pane, "planDetailsDisclosure");
    var details = (JTextArea) find(pane, "selectedPlanDetails");
    assertFalse(details.getParent().isVisible());
    disclosure.doClick();
    assertTrue(details.getParent().isVisible());
    assertTrue(design.getParent().isVisible());
    assertEquals("snapshot", ((JLabel) find(pane, "selectedPlanSnapshot")).getToolTipText());
    pane.setSize(320, 600);
    layout(pane);
    assertTrue(find(pane, "applyPlan").isVisible());
    var renderButton = find(pane, "renderPlan");
    assertEquals(StudioTheme.px("control-height-compact"), renderButton.getHeight());
  }

  private static void assertMetadataUpdatePreservesDetails(
      PlanPane pane, PlanPane.Metadata metadata) {
    var design = (JTextArea) find(pane, "selectedPlanDesign");
    var details = (JTextArea) find(pane, "selectedPlanDetails");
    String materialCounts = ((JTextArea) find(pane, "recordedMaterialCounts")).getText();
    String fullDetails = details.getText();
    pane.updateMetadata(
        new PlanPane.Metadata(
            metadata.dateLabel(),
            PlanPane.ApplyReceipt.RECORDED,
            "Design changed since this plan"));
    assertEquals("Apply recorded", ((JLabel) find(pane, "selectedPlanState")).getText());
    assertEquals("Design changed since this plan", design.getText());
    assertTrue(find(pane, "applyPlan").isVisible());
    assertNull(find(pane, "applyAgain"));
    assertEquals(materialCounts, ((JTextArea) find(pane, "recordedMaterialCounts")).getText());
    assertEquals(fullDetails, details.getText());
  }

  private static void assertPlanActions(
      PlanPane pane, AtomicReference<String> rendered, AtomicReference<String> applied) {
    ((JButton) find(pane, "renderPlan")).doClick();
    ((JButton) find(pane, "applyPlan")).doClick();
    assertEquals(PLAN, rendered.get());
    assertEquals(PLAN, applied.get());
    pane.setActionAvailability("Choose assets first.", "Plan has changed.");
    for (String name : List.of("renderPlan", "applyPlan")) {
      BlockedButtons.assertInert((JButton) find(pane, name));
      assertNotNull(((JButton) find(pane, name)).getToolTipText());
    }
    assertNull(find(pane, "renderSelectedPlan"), "The action row has the only Render button");
    pane.showMaterial();
    assertEquals("Material", tabs(pane).getTitleAt(tabs(pane).getSelectedIndex()));
    pane.clearPlan();
    for (String name : List.of("renderPlan", "applyPlan"))
      BlockedButtons.assertInert((JButton) find(pane, name));
  }

  private static JTabbedPane tabs(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof JTabbedPane tabs) return tabs;
      if (child instanceof Container nested) {
        var found = tabs(nested);
        if (found != null) return found;
      }
    }
    return null;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void planReadFailureShowsOnlyThePlainProblemUntilDetailsOpen(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> fail("Should not render"));
        });
    String exact = "Cannot read plan: java.io.IOException: unmounted folder";
    try {
      edt(() ->
              pane.showPlan(
                  PLAN, new PlanInspection.Result(PlanInspection.Status.UNREADABLE, exact, null)))
          .get(5, TimeUnit.SECONDS);
      edt(() -> {
        var summary = (JTextArea) find(pane, "selectedPlanApplyReason");
        assertEquals("Studio couldn’t read this plan.", summary.getText());
        var details = (JToggleButton) find(pane, "selectedPlanProblemDetails");
        assertFalse(details.isSelected());
        assertTrue(pane.retryReadAvailable());
        details.doClick(0);
        var output = (JTextArea) find(pane, "selectedPlanProblemDetailsOutput");
        assertEquals(exact, output.getText());
        assertEquals(
            "edit.copy",
            ((JButton) find(pane, "selectedPlanProblemDetailsCopy")).getActionCommand());
        return null;
      });
      capture(pane, 340, 620, "plan-read-failed-details-" + theme.id());
      edt(() ->
              pane.showPlan(
                  PLAN,
                  new PlanInspection.Result(PlanInspection.Status.UNREADABLE, "Not a file", null)))
          .get(5, TimeUnit.SECONDS);
      assertFalse(edt(pane::retryReadAvailable));
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void cancellingMaterialCountsInterruptsTheWorkerAndRetryKeepsTheSamePlan() throws Exception {
    var started = new CountDownLatch(1);
    var interrupted = new CountDownLatch(1);
    var runs = new AtomicInteger();
    var cells = inspected().cells();
    var panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return InspectorTestHooks.material(input -> {
            assertSame(cells, input);
            if (runs.incrementAndGet() == 1) {
              started.countDown();
              try {
                new CountDownLatch(1).await();
                throw new AssertionError("Count was not interrupted");
              } catch (InterruptedException stopped) {
                interrupted.countDown();
              }
            }
            return PlanMaterials.summarize(input);
          });
        });
    var retryFinished = new CountDownLatch(1);
    var initial = edt(() -> panel.showPlan(cells));
    assertTrue(started.await(5, TimeUnit.SECONDS));
    edt(() -> {
      var action = (JButton) find(panel, "materialCountAction");
      assertEquals("plan.cancel-materials", action.getActionCommand());
      action.doClick(0);
      assertEquals("Stopped counting cells in this plan.", InspectorTestHooks.text(panel));
      assertEquals("plan.retry-materials", action.getActionCommand());
      panel.onStateChanged(() -> {
        if (!panel.canCancel()) retryFinished.countDown();
      });
      action.doClick(0);
      return null;
    });
    assertTrue(interrupted.await(5, TimeUnit.SECONDS));
    initial.get(5, TimeUnit.SECONDS);
    assertTrue(retryFinished.await(5, TimeUnit.SECONDS), "Retried material counts did not finish");
    assertEquals(2, runs.get());
    assertTrue(edt(() -> InspectorTestHooks.text(panel)).contains("Cells to write: 0"));
    assertFalse(edt(panel::canRetry));
  }

  @Test
  void planPaneWithAndWithoutRendersAndPreviewRenderCardInEveryTheme() throws Exception {
    for (var theme : Theme.values()) {
      capturePlanPane(theme, false);
      capturePlanPane(theme, true);
      capturePreviewRenderCard(theme);
    }
  }

  private void capturePlanPane(Theme theme, boolean hasRenders) throws Exception {
    Path selectedSite = site.resolve(theme.id() + "-" + hasRenders);
    if (hasRenders) publishRender(selectedSite);
    var opened = new AtomicReference<String>();
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          var panel = new PlanPane(selectedSite, id -> {});
          panel.renders().onOpen((view, image) -> opened.set(view + "." + image));
          panel.onApply(id -> {});
          showListedPlan(panel);
          return panel;
        });
    try {
      edt(() ->
              pane.showPlan(
                  PLAN,
                  inspected(),
                  new PlanPane.Metadata(
                      ArtifactDate.fileTime(PLAN_MODIFIED),
                      PlanPane.ApplyReceipt.NOT_FOUND,
                      "Matches current design")))
          .get(5, TimeUnit.SECONDS);
      assertEquals(hasRenders, edt(() -> pane.renders().isVisible()));
      String variant = hasRenders ? "renders" : "empty";
      for (int width : new int[] {320, 480}) {
        capture(pane, width, 640, "plan-pane-" + variant + "-" + theme.id());
        SwingUtilities.invokeAndWait(() -> {
          var list = (JList<?>) find(pane, "planRecords");
          var viewport = (JViewport) list.getParent();
          assertTrue(list.getWidth() > 0 && list.getWidth() <= viewport.getExtentSize().width);
          ((JToggleButton) find(pane, "planDetailsDisclosure")).doClick();
        });
        capture(pane, width, 640, "plan-pane-details-" + variant + "-" + theme.id());
        SwingUtilities.invokeAndWait(() -> {
          ((JToggleButton) find(pane, "planDetailsDisclosure")).doClick();
          if (hasRenders) assertIsometricThumbnailOpensSavedRender(pane, opened);
          pane.showMaterial();
        });
        capture(pane, width, 640, "plan-material-" + theme.id());
        SwingUtilities.invokeAndWait(() -> tabs(pane).setSelectedIndex(0));
      }
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static void showListedPlan(PlanPane pane) {
    showComparedPlan(
        pane,
        new SiteArtifacts.Snapshot(
            List.of(new SiteArtifacts.Plan(PLAN, PLAN_MODIFIED, false, true)), List.of()),
        PLAN,
        PlanDesignMatch.DATES);
  }

  private static void showComparedPlan(
      PlanPane pane, SiteArtifacts.Snapshot catalog, String id, PlanDesignMatch match) {
    var facts =
        new CommandFlow.Facts(
            List.of(), false, id, false, CommandFlow.Inputs.UNKNOWN, Map.of(id, match));
    pane.records.showRecords(catalog, Map.of(), id);
    pane.records.showFreshness(
        new PlanFreshness(facts, catalog, null, CommandFlow.Inputs.UNKNOWN), false);
  }

  private static void assertIsometricThumbnailOpensSavedRender(
      PlanPane pane, AtomicReference<String> opened) {
    var thumbnail = (JButton) find(pane, "renderOpen:iso.change.png");
    assertNotNull(thumbnail.getIcon());
    // The label identifies the view. The accessible name also identifies the action.
    assertEquals("Isometric", thumbnail.getText());
    assertTrue(
        thumbnail.getAccessibleContext().getAccessibleName().startsWith("Open render: isometric"));
    opened.set(null);
    thumbnail.doClick();
    assertEquals("iso.change", opened.get());
  }

  private void capturePreviewRenderCard(Theme theme) throws Exception {
    Path previewSite = site.resolve("preview-" + theme.id());
    var preview =
        edt(() -> {
          var pane = new View3dPane(new TestScene(), text -> {});
          pane.renders().onNextStep(() -> {}, () -> {}, "Engine settings", () -> {});
          pane.renders().useSite(previewSite);
          pane.setMode(ViewMode.RENDER);
          return pane;
        });
    try {
      edt(() -> preview.renders().showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      capture(preview, 640, 480, "render-card-empty-" + theme.id());
      publishRender(previewSite);
      edt(() -> preview.renders().refresh()).get(5, TimeUnit.SECONDS);
      assertTrue(edt(() -> Buttons.acts((JButton) find(preview, "renderImageSize"))));
      assertTrue(
          edt(() ->
              ((JTextArea) find(preview, "renderDetails")).getText().contains("PNG SHA-256:")));
      capture(preview, 640, 480, "render-card-populated-" + theme.id());
      edt(() -> {
        preview.renders().designChanged(true, null);
        return null;
      });
      capture(preview, 460, 480, "render-card-out-of-date-" + theme.id());
      capture(preview, 300, 480, "render-card-out-of-date-" + theme.id());
    } finally {
      edt(() -> {
        preview.close();
        return null;
      });
    }
  }

  @Test
  void emptyCurrentPlanNeverOffersApplyOrClaimsReadiness() throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var panel = new PlanPane(site, id -> {});
          panel.onApply(id -> fail("An empty plan should not offer Apply"));
          panel.records.showRecords(
              new SiteArtifacts.Snapshot(
                  List.of(
                      new SiteArtifacts.Plan(
                          PLAN, Instant.parse("2026-11-17T12:00:00Z"), false, true)),
                  List.of()),
              Map.of(),
              PLAN);
          assertFalse(planRecordDescription(panel).contains("Ready to apply"));
          return panel;
        });
    try {
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      edt(() -> {
        var apply = (JButton) find(pane, "applyPlan");
        BlockedButtons.assertInert(apply);
        assertTrue(apply.getToolTipText().contains("no cells"));
        apply.doClick();
        assertTrue(planRecordDescription(pane).contains("No cells"));
        assertEquals("0 writes, 0 clears", counts(pane));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// A plan a finished Apply holds is not offered for Apply again: the summary says which Apply
  /// wrote it, and the next step is to roll it back. Once rolled back, Apply opens for it again.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aPlanAnApplyHoldsOffersRollBackInPlaceOfApply(Theme theme) throws Exception {
    var pane = renderPane(theme, id -> {});
    var holding = new String[] {"r-000000000001"};
    var rolledBack = new ArrayList<String>();
    var applied = new ArrayList<String>();
    try {
      edt(() -> {
        pane.onApply(applied::add);
        pane.onRollBack(rolledBack::add);
        pane.applied(id -> id.equals(PLAN) ? holding[0] : null);
        pane.attachActions(
            new ActionContext() {
              public void run(String id) {
                fail("The roll back is of the plan's own receipt: " + id);
              }

              public String commandLine(String id) {
                return "";
              }

              public void status(String status) {}

              public String unavailableReason(String id) {
                return null;
              }

              public boolean primaryCommand(String id) {
                return false;
              }
            });
        return null;
      });
      var write =
          new PlanCells.Cell(
              0, 64, 0, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, null);
      edt(() -> pane.showPlan(PLAN, inspected(write))).get(5, TimeUnit.SECONDS);
      capture(pane, 320, 360, "plan-applied-" + theme.id());
      edt(() -> {
        var apply = (JButton) find(pane, "applyPlan");
        var reason = (JTextArea) find(pane, "selectedPlanApplyReason");
        BlockedButtons.assertInert(apply);
        assertEquals(
            "Apply r-1 wrote this plan to the world. Roll back to undo it, or create a new plan"
                + " for the next change.",
            reason.getText());
        assertTrue(reason.isVisible());
        assertEquals(reason.getText(), apply.getToolTipText());
        // The toolbar and the Apply command ask the same rule.
        assertEquals(reason.getText(), pane.applyReason(PLAN, null));
        var next = (JButton) find(pane, "selectedPlanNext");
        assertTrue(next.getParent().isVisible());
        assertEquals("Roll back…", next.getText());
        next.doClick();
        assertEquals(List.of(PLAN), rolledBack);
        holding[0] = null;
        pane.updateMetadata(
            new PlanPane.Metadata(
                "Confirmed", PlanPane.ApplyReceipt.ROLLED_BACK, "Matches the design."));
        assertTrue(Buttons.acts(apply));
        assertNull(pane.applyReason(PLAN, null));
        assertFalse(next.getParent().isVisible());
        apply.doClick();
        assertEquals(List.of(PLAN), applied);
        // A staged plan an earlier Apply stopped partway through says so beside an open Apply.
        String partway =
            "An earlier Apply stopped partway: 1 of 2 stages are applied on sandbox. Apply"
                + " sends the rest.";
        pane.stoppedPartway(id -> id.equals(PLAN) ? partway : null);
        assertTrue(Buttons.acts(apply));
        assertEquals(partway, reason.getText());
        assertTrue(reason.isVisible());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// After an Apply and a fetch the plan of the same design writes nothing, and the engine gives a
  /// warning on each element. The pane says the design is already in the world, as a result, with
  /// no next step offered; a plan of no elements, or one that releases some, is not that.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aDesignAlreadyInTheWorldIsSaidToBe(Theme theme) throws Exception {
    var pane = renderPane(theme, id -> {});
    try {
      SwingUtilities.invokeAndWait(() -> offerApplyAndCreatePlan(pane));
      edt(() -> pane.showPlan(PLAN, inspectedDesign(6, false))).get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> assertNoCellsToApply(pane));

      var world =
          new AtomicReference<>(new PlanHistory.World(PlanHistory.World.Kind.CURRENT, null));
      SwingUtilities.invokeAndWait(() -> {
        pane.planFindings((id, version) ->
            id.equals(PLAN) ? PlanEvidence.Findings.ALL_IN_PLACE : PlanEvidence.Findings.NONE);
        pane.world((id, version) -> world.get());
        pane.refreshPlanRows();
        refreshWorldSummary(pane);
      });
      capture(pane, 320, 360, "plan-design-in-world-" + theme.id());
      SwingUtilities.invokeAndWait(() -> assertDesignInWorld(pane));

      var rollback =
          new SiteArtifacts.Receipt(
              "r-000000000002",
              "p-93eac92c8fbfeb59",
              "rollback",
              "done",
              "sandbox",
              PLAN_MODIFIED.plusSeconds(300),
              2579397L);
      SwingUtilities.invokeAndWait(() -> {
        world.set(new PlanHistory.World(PlanHistory.World.Kind.CHANGED, rollback));
        refreshWorldSummary(pane);
      });
      capture(pane, 320, 360, "plan-design-world-changed-" + theme.id());
      SwingUtilities.invokeAndWait(() -> assertRollbackRequiresFetch(pane));

      SwingUtilities.invokeAndWait(() -> {
        world.set(new PlanHistory.World(PlanHistory.World.Kind.OTHER_SNAPSHOT, null));
        refreshWorldSummary(pane);
        assertNoCellsToApply(pane);
        assertTrue(planRecordDescription(pane).contains(PlanList.OUT_OF_DATE));
        world.set(new PlanHistory.World(PlanHistory.World.Kind.CURRENT, null));
        refreshWorldSummary(pane);
      });
      assertRenameIsApplicable(pane, theme);

      SwingUtilities.invokeAndWait(
          () -> pane.planFindings((id, version) -> PlanEvidence.Findings.NONE));
      edt(() -> pane.showPlan(PLAN, inspectedDesign(0, false))).get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> assertNoCellsToApply(pane));
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static void offerApplyAndCreatePlan(PlanPane pane) {
    pane.onApply(id -> fail("A plan with nothing to apply offers no Apply"));
    // Make Create plan available so the test can verify when the pane omits that next step.
    pane.attachActions(
        new ActionContext() {
          public void run(String id) {}

          public String commandLine(String id) {
            return "";
          }

          public void status(String status) {}

          public String unavailableReason(String id) {
            return null;
          }

          public boolean primaryCommand(String id) {
            return id.equals("plan.again");
          }
        });
    showListedPlan(pane);
  }

  private static void refreshWorldSummary(PlanPane pane) {
    pane.updateMetadata(
        new PlanPane.Metadata("Confirmed", PlanPane.ApplyReceipt.NOT_FOUND, "Matches the design."));
  }

  private static void assertNoCellsToApply(PlanPane pane) {
    assertEquals(
        "This plan has no cells to apply.",
        ((JTextArea) find(pane, "selectedPlanApplyReason")).getText());
  }

  private static void assertDesignInWorld(PlanPane pane) {
    var reason = (JTextArea) find(pane, "selectedPlanApplyReason");
    assertEquals(PlanEvidence.IN_WORLD, reason.getText());
    assertTrue(reason.isVisible());
    BlockedButtons.assertInert((JButton) find(pane, "applyPlan"));
    BlockedButtons.assertInert((JButton) find(pane, "renderPlan"));
    assertFalse(find(pane, "selectedPlanNext").getParent().isVisible(), "nothing to do next");
    assertTrue(planRecordDescription(pane).contains(PlanList.IN_WORLD));
  }

  private static void assertRollbackRequiresFetch(PlanPane pane) {
    String reason = ((JTextArea) find(pane, "selectedPlanApplyReason")).getText();
    assertEquals(
        "This plan has no cells to apply. Roll back r-2 changed the world after this"
            + " plan’s world snapshot was fetched. Fetch the world again to see what it"
            + " holds now.",
        reason);
    assertFalse(reason.contains("already in the world"));
    BlockedButtons.assertInert((JButton) find(pane, "applyPlan"));
    var next = (JButton) find(pane, "selectedPlanNext");
    assertEquals("Fetch world…", next.getText());
    assertTrue(next.getParent().isVisible());
    assertTrue(planRecordDescription(pane).contains(PlanList.WORLD_CHANGED));
    assertFalse(planRecordDescription(pane).contains(PlanList.IN_WORLD));
    // The toolbar uses the same reason, even if its engine check would also block Apply.
    assertEquals(reason, pane.applyReason(PLAN, null));
    assertEquals(reason, pane.applyReason(PLAN, "Choose an engine first."));
  }

  private static void assertRenameIsApplicable(PlanPane pane, Theme theme) throws Exception {
    // Releasing an element changes the index even when the plan has no cells to write.
    edt(() -> pane.showPlan(PLAN, inspectedDesign(6, true))).get(5, TimeUnit.SECONDS);
    capture(pane, 320, 360, "plan-design-renamed-" + theme.id());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          PlanEvents.RENAMED, ((JTextArea) find(pane, "selectedPlanApplyReason")).getText());
      assertTrue(Buttons.acts((JButton) find(pane, "applyPlan")));
      assertNull(pane.applyReason(PLAN, null));
      assertFalse(find(pane, "selectedPlanNext").getParent().isVisible());
    });
  }

  /// The summary has room for the sentence that the site uses another snapshot, at the width of a
  /// narrow Plan pane too, with the buttons still below it.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void theSummarySaysWhenTheSiteUsesAnotherSnapshot(Theme theme) throws Exception {
    var pane = renderPane(theme, id -> {});
    try {
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      var made = Instant.now().minus(2, ChronoUnit.HOURS);
      var used = made.plus(9, ChronoUnit.MINUTES);
      String text =
          CommandTestHooks.planLine(
              new CommandFlow.Inputs("a".repeat(64), null),
              CommandTestHooks.stored("a".repeat(64), "manifest", made),
              new CommandFlow.Inputs("b".repeat(64), null),
              CommandTestHooks.stored("b".repeat(64), "manifest", used));
      assertTrue(text.endsWith("Create a new plan to compare the design with it."), text);
      var ran = new ArrayList<String>();
      var refusal = new String[1];
      edt(() -> {
        pane.attachActions(
            new ActionContext() {
              public void run(String id) {
                ran.add(id);
              }

              public String commandLine(String id) {
                return "";
              }

              public void status(String status) {}

              public String unavailableReason(String id) {
                return id.equals("plan.again") ? refusal[0] : null;
              }
            });
        pane.snapshot(text, "plan.again");
        return null;
      });
      for (int width : new int[] {215, 320}) {
        capture(pane, width, 420, "plan-snapshot-moved-on-" + theme.id());
        edt(() -> {
          var line = (JTextArea) find(pane, "selectedPlanSnapshotLine");
          assertEquals(text, line.getText());
          assertTrue(line.isVisible());
          assertEquals(line.getPreferredSize().height, line.getHeight(), "the line is whole");
          // The sentence says to create a new plan, and the command is right under it.
          var again = (JButton) find(pane, "selectedPlanAgain");
          var row = again.getParent();
          assertTrue(row.isVisible() && Buttons.acts(again));
          assertEquals("Create plan…", again.getText());
          assertTrue(row.getY() >= line.getY() + line.getHeight());
          assertTrue(again.getWidth() >= again.getPreferredSize().width, "the label is whole");
          var actions = find(pane, "selectedPlanPreviewActions");
          assertTrue(actions.getY() >= row.getY() + row.getHeight(), "the buttons are below it");
          return null;
        });
      }
      edt(() -> {
        var again = (JButton) find(pane, "selectedPlanAgain");
        again.doClick(0);
        assertEquals(List.of("plan.again"), ran);
        pane.snapshot("Review plan p-12345678.", "go.newest-plan");
        assertTrue(again.getParent().isVisible());
        assertEquals("Show current plan", again.getText());
        again.doClick(0);
        assertEquals(List.of("plan.again", "go.newest-plan"), ran);
        // With nothing that would work, there is no button to sit disabled under the text.
        pane.snapshot(text, null);
        assertFalse(again.getParent().isVisible());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// With the engine stopped the plan cannot be made again. The summary says so after what is out
  /// of date, whole at the pane's narrowest, and the button under it starts the engine.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void theSummaryOffersToRestartAStoppedEngineUnderWhatIsOutOfDate(Theme theme) throws Exception {
    var pane = renderPane(theme, id -> {});
    try {
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      var made = Instant.now().minus(2, ChronoUnit.HOURS);
      var used = made.plus(9, ChronoUnit.MINUTES);
      String text =
          CommandTestHooks.planLine(
                  new CommandFlow.Inputs("a".repeat(64), null),
                  CommandTestHooks.stored("a".repeat(64), "manifest", made),
                  new CommandFlow.Inputs("b".repeat(64), null),
                  CommandTestHooks.stored("b".repeat(64), "manifest", used))
              + " "
              + PlanSource.PLAN_NEEDS_ENGINE;
      var ran = new ArrayList<String>();
      edt(() -> {
        pane.attachActions(
            new ActionContext() {
              public void run(String id) {
                ran.add(id);
              }

              public String commandLine(String id) {
                return "";
              }

              public void status(String status) {}

              public String unavailableReason(String id) {
                return id.equals("plan.again") ? PlanSource.PLAN_NEEDS_ENGINE : null;
              }
            });
        pane.snapshot(text, "language.restart");
        return null;
      });
      for (int width : new int[] {215, 320}) {
        capture(pane, width, 460, "plan-snapshot-engine-stopped-" + theme.id());
        edt(() -> {
          var line = (JTextArea) find(pane, "selectedPlanSnapshotLine");
          assertEquals(text, line.getText());
          assertTrue(line.isVisible());
          assertEquals(line.getPreferredSize().height, line.getHeight(), "the line is whole");
          assertTrue(line.getX() >= 0 && line.getX() + line.getWidth() <= pane.getWidth());
          var restart = (JButton) find(pane, "selectedPlanAgain");
          var row = restart.getParent();
          assertTrue(row.isVisible() && Buttons.acts(restart));
          assertEquals("Restart engine", restart.getText());
          assertEquals("language.restart", restart.getClientProperty("studio.actionId"));
          assertTrue(row.getY() >= line.getY() + line.getHeight());
          assertTrue(restart.getWidth() >= restart.getPreferredSize().width, "the label is whole");
          var actions = find(pane, "selectedPlanPreviewActions");
          assertTrue(actions.getY() >= row.getY() + row.getHeight(), "the buttons are below it");
          return null;
        });
      }
      edt(() -> {
        ((JButton) find(pane, "selectedPlanAgain")).doClick(0);
        assertEquals(List.of("language.restart"), ran);
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// Create plan gave this plan again for the snapshot the site uses now. The summary names the
  /// snapshot the manifest records and says the confirmation after it, whole at the pane's
  /// narrowest, with no Create plan button since nothing is out of date.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void theSummarySaysAConfirmationBesideTheRecordedSnapshot(Theme theme) throws Exception {
    var pane = renderPane(theme, id -> {});
    try {
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      var made = Instant.now().minus(2, ChronoUnit.HOURS);
      var confirmedAt = made.plus(30, ChronoUnit.MINUTES);
      var plan = new SiteArtifacts.Plan(PLAN, made, false, true, "a".repeat(64), null);
      var used = new CommandFlow.Inputs("b".repeat(64), null);
      var again =
          new SiteState.Planned(
              PLAN, "f".repeat(64), confirmedAt.toEpochMilli(), "b".repeat(64), null);
      String confirmation = CommandTestHooks.snapshotConfirmation(plan, again, used);
      String text =
          SnapshotAge.planLine(
              CommandTestHooks.stored("a".repeat(64), "manifest", made),
              confirmation,
              CommandFlowFacts.lastMadeFrom(plan, again),
              CommandTestHooks.stored("b".repeat(64), "manifest", confirmedAt),
              used,
              CommandTestHooks.stored("b".repeat(64), "manifest", confirmedAt),
              null);
      assertEquals(
          "World snapshot file modified "
              + Dates.format(made)
              + ". Confirmed "
              + Dates.format(confirmedAt)
              + ": Create plan gave this same plan for the world snapshot the site uses now.",
          text);
      edt(() -> {
        pane.snapshot(text, null);
        return null;
      });
      for (int width : new int[] {215, 320}) {
        capture(pane, width, 420, "plan-snapshot-confirmed-" + theme.id());
        edt(() -> {
          var line = (JTextArea) find(pane, "selectedPlanSnapshotLine");
          assertEquals(text, line.getText());
          assertTrue(line.isVisible());
          assertEquals(line.getPreferredSize().height, line.getHeight(), "the line is whole");
          assertTrue(line.getX() >= 0 && line.getX() + line.getWidth() <= pane.getWidth());
          assertFalse(find(pane, "selectedPlanAgain").getParent().isVisible());
          var actions = find(pane, "selectedPlanPreviewActions");
          assertTrue(actions.getY() >= line.getY() + line.getHeight(), "the buttons are below it");
          return null;
        });
      }
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// A plan whose design still matches but whose world snapshot is no longer the one in use says
  /// that in its row, in place of a remark about the design.
  @ParameterizedTest
  @EnumSource(Theme.class)
  @SuppressWarnings("unchecked")
  void aPlanRowSaysWhenItWasMadeFromAnOlderSnapshot(Theme theme) throws Exception {
    String sentence = "This plan was made from an older world snapshot than the site uses now.";
    Path site = Path.of("src/test/resources/contracts/plan-directory/one-box").toRealPath();
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> fail("No plan selected"));
        });
    try {
      var catalogue =
          new SiteArtifacts.Snapshot(
              List.of(
                  new SiteArtifacts.Plan(PLAN, Instant.parse("2026-12-09T02:51:00Z"), false, true)),
              List.of());
      edt(() -> {
        pane.records.showRecords(catalogue, Map.of(), PLAN);
        var rows = (JList<?>) find(pane, "planRecords");
        var row = rows.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
        assertTrue(row.getAccessibleName().contains("Design match not checked"));
        pane.records.showFreshness(
            PlanOutOfDateTest.withOlderSnapshot(catalogue, PLAN, PlanDesignMatch.DATES), false);
        assertTrue(row.getAccessibleName().endsWith(". " + sentence), row.getAccessibleName());
        assertFalse(row.getAccessibleName().contains("Design match"));
        return null;
      });
      // 215 is the Plan pane of the reported window, where the row has least room.
      for (int width : new int[] {215, 320}) {
        capture(pane, width, 380, "plan-row-older-snapshot-" + theme.id());
        edt(() -> {
          var owner = (JList<Object>) find(pane, "planRecords");
          var row =
              (Container)
                  owner
                      .getCellRenderer()
                      .getListCellRendererComponent(
                          owner, owner.getModel().getElementAt(0), 0, false, false);
          var chip =
              (JLabel) ((BorderLayout) row.getLayout()).getLayoutComponent(BorderLayout.EAST);
          assertEquals(owner.getWidth() < 250 ? "Out of date" : "Older snapshot", chip.getText());
          row.setSize(owner.getWidth(), owner.getFixedCellHeight());
          row.doLayout();
          var insets = chip.getInsets();
          int needed =
              chip.getFontMetrics(chip.getFont()).stringWidth(chip.getText())
                  + insets.left
                  + insets.right;
          assertTrue(
              chip.getWidth() >= needed,
              "at " + owner.getWidth() + " px the row cuts the marker short");
          // The short marker stands for a sentence, which the tooltip gives whole.
          assertTrue(
              owner
                  .getToolTipText(
                      new MouseEvent(
                          owner,
                          MouseEvent.MOUSE_MOVED,
                          0,
                          0,
                          5,
                          owner.getCellBounds(0, 0).y + 2,
                          0,
                          false))
                  .endsWith(". " + sentence));
          return null;
        });
      }
      edt(() -> {
        pane.records.showFreshness(
            new PlanFreshness(CommandFlow.Facts.EMPTY, catalogue, null, CommandFlow.Inputs.UNKNOWN),
            false);
        var rows = (JList<?>) find(pane, "planRecords");
        var row = rows.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
        assertTrue(row.getAccessibleName().contains("Design match not checked"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// A plan whose Apply was rolled back says so in its row and its summary, with the receipt and
  /// the time, rather than reading as a plan nobody has applied.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aRolledBackPlanSaysSoAndWhen(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> {});
        });
    try {
      var when = Instant.parse("2026-12-09T23:23:00Z");
      var catalogue = catalogueWithRollback(new SiteArtifacts.Plan(PLAN, when, false, true));
      var seenAt = when.plusSeconds(90);
      var seen = Map.of("r-000000000002", CommandTestHooks.artifactDate(seenAt, "Seen by Studio"));
      var rollback = PlanHistory.rollbackOf(catalogue, PLAN);
      var sentence = PlanList.rolledBack(rollback, seen);
      assertEquals(
          "Rolled back by receipt r-2, seen by Studio " + Dates.format(seenAt) + ".", sentence);
      SwingUtilities.invokeAndWait(
          () -> assertUnavailableApplyHasNoReapplyOffer(pane, catalogue, seen, sentence));
      assertEquals(sentence, PlanList.rolledBack(rollback, seen, false));
      var again = PlanList.rolledBack(rollback, seen, true);
      assertEquals(sentence + " It can be applied again.", again);

      showPlanThatCanBeReapplied(pane, again);
      for (int width : new int[] {215, 320}) {
        capture(pane, width, 420, "plan-rolled-back-" + theme.id());
        SwingUtilities.invokeAndWait(() -> assertReapplyOffer(pane, again));
      }
      assertDesignDifferenceTakesPriority(pane, catalogue, seen, theme, sentence);

      var applied = catalogueWithRollback(new SiteArtifacts.Plan(PLAN, when, true, true));
      assertNull(PlanHistory.rollbackOf(applied, PLAN));
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static SiteArtifacts.Snapshot catalogueWithRollback(SiteArtifacts.Plan plan) {
    return new SiteArtifacts.Snapshot(
        List.of(plan),
        List.of(
            new SiteArtifacts.Receipt(
                "r-000000000002",
                plan.id(),
                "rollback",
                "done",
                "sandbox",
                plan.modified().plusSeconds(60)),
            new SiteArtifacts.Receipt(
                "r-000000000001", plan.id(), "apply", "rolled_back", "sandbox", plan.modified())));
  }

  private static void assertUnavailableApplyHasNoReapplyOffer(
      PlanPane pane,
      SiteArtifacts.Snapshot catalogue,
      Map<String, ArtifactDate> seen,
      String sentence) {
    pane.records.showRecords(catalogue, seen, PLAN);
    pane.records.applicable(id -> false);
    var owner = (JList<?>) find(pane, "planRecords");
    assertEquals(PlanList.ROLLED_BACK, planChip(owner).getText());
    var name = planRowName(owner);
    assertTrue(name.endsWith(". " + sentence), name);
    assertFalse(name.contains("reapply") || name.contains("applied again"), name);

    // Catalogue evidence can rule out Apply before the pane reads the manifest.
    pane.records.applicable(id -> true);
    var plan = catalogue.plans().getFirst();
    pane.records.showRecords(
        new SiteArtifacts.Snapshot(
            List.of(new SiteArtifacts.Plan(PLAN, plan.modified(), false, false)),
            catalogue.receipts(),
            catalogue.server()),
        seen,
        PLAN);
    assertEquals(PlanList.ROLLED_BACK, planChip(owner).getText());
    name = planRowName(owner);
    assertFalse(name.contains("reapply") || name.contains("applied again"), name);
    pane.records.showRecords(catalogue, seen, PLAN);
  }

  private static void showPlanThatCanBeReapplied(PlanPane pane, String sentence) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      pane.onApply(id -> {});
      pane.setActionAvailability(null, null);
      pane.records.applicable(id -> true);
    });
    // A rolled-back plan needs saved writes for the Summary to offer Apply again.
    var cells =
        IntStream.range(0, 4)
            .mapToObj(x ->
                new PlanCells.Cell(
                    x, 64, 0, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, null))
            .toArray(PlanCells.Cell[]::new);
    edt(() ->
            pane.showPlan(
                PLAN,
                inspected(cells),
                new PlanPane.Metadata(
                    "File modified", PlanPane.ApplyReceipt.ROLLED_BACK, "", sentence)))
        .get(5, TimeUnit.SECONDS);
  }

  private static void assertReapplyOffer(PlanPane pane, String sentence) {
    var owner = (JList<?>) find(pane, "planRecords");
    var status = planChip(owner);
    assertEquals(
        owner.getWidth() < 250 ? PlanList.CAN_REAPPLY : PlanList.ROLLED_BACK_AGAIN,
        status.getText());
    assertChipWhole(owner, status);
    var name = planRowName(owner);
    assertTrue(name.endsWith(". " + sentence), name);
    var line = (JTextArea) find(pane, "selectedPlanRolledBack");
    assertEquals(sentence, line.getText());
    // The sentence belongs with the counts and must stay visible when Details is collapsed.
    for (Component component = line; component != pane; component = component.getParent())
      assertTrue(component.isVisible(), "the sentence is hidden by " + component);
    assertEquals("Rolled back", ((JLabel) find(pane, "selectedPlanState")).getText());
    assertTrue(Buttons.acts((JButton) find(pane, "applyPlan")));
  }

  private static void assertDesignDifferenceTakesPriority(
      PlanPane pane,
      SiteArtifacts.Snapshot catalogue,
      Map<String, ArtifactDate> seen,
      Theme theme,
      String sentence)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var facts =
          new CommandFlow.Facts(
              List.of(),
              false,
              PLAN,
              false,
              CommandFlow.Inputs.UNKNOWN,
              Map.of(PLAN, PlanDesignMatch.CHANGED));
      pane.records.showRecords(catalogue, seen, PLAN);
      pane.records.showFreshness(
          new PlanFreshness(facts, catalogue, null, CommandFlow.Inputs.UNKNOWN), false);
      pane.updateMetadata(
          new PlanPane.Metadata("File modified", PlanPane.ApplyReceipt.ROLLED_BACK, "", sentence));
    });
    capture(pane, 320, 420, "plan-rolled-back-out-of-date-" + theme.id());
    SwingUtilities.invokeAndWait(() -> {
      var owner = (JList<?>) find(pane, "planRecords");
      assertEquals("Design differs", planChip(owner).getText());
      var name = planRowName(owner);
      assertTrue(
          name.endsWith(", Design differs. " + PlanOutOfDate.DESIGN.sentence() + " " + sentence),
          name);
      assertEquals(sentence, ((JTextArea) find(pane, "selectedPlanRolledBack")).getText());
    });
  }

  private static <E> Container renderedRow(JList<E> owner, int index, boolean selected) {
    return (Container)
        owner
            .getCellRenderer()
            .getListCellRendererComponent(
                owner, owner.getModel().getElementAt(index), index, selected, false);
  }

  private static JLabel rowDetail(Container row) {
    return (JLabel) ((BorderLayout) row.getLayout()).getLayoutComponent(BorderLayout.EAST);
  }

  private static JLabel planChip(JList<?> owner) {
    return rowDetail(renderedRow(owner, 0, false));
  }

  private static String planRowName(JList<?> owner) {
    return renderedRow(owner, 0, false).getAccessibleContext().getAccessibleName();
  }

  // The chip fits at both widths, using shorter text when space is limited.
  private static void assertChipWhole(JList<?> owner, JLabel chip) {
    var row = chip.getParent();
    row.setSize(owner.getWidth(), owner.getFixedCellHeight());
    row.doLayout();
    var insets = chip.getInsets();
    assertTrue(
        chip.getWidth()
            >= chip.getFontMetrics(chip.getFont()).stringWidth(chip.getText())
                + insets.left
                + insets.right,
        "at " + owner.getWidth() + " px the row cuts off " + chip.getText());
  }

  /// In the narrowest Plan pane each status chip says a shorter word whole, not its long words cut
  /// short, as "Plan needs atte…" and "Design match n…" were.
  @ParameterizedTest
  @EnumSource(Theme.class)
  @SuppressWarnings("unchecked")
  void narrowRowsShortenTheirStatusInsteadOfCuttingItOff(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> {});
        });
    try {
      var when = Instant.parse("2026-12-09T02:51:00Z");
      var catalogue =
          new SiteArtifacts.Snapshot(
              List.of(
                  new SiteArtifacts.Plan("p-4f764bf3aaaaaaaa", when, false, true),
                  new SiteArtifacts.Plan("p-929367e3bbbbbbbb", when.plusSeconds(60), false, false)),
              List.of());
      edt(() -> {
        pane.records.showRecords(catalogue, Map.of(), null);
        return null;
      });
      for (int width : new int[] {215, 320}) {
        capture(pane, width, 300, "plan-status-narrow-" + theme.id());
        edt(() -> {
          var owner = (JList<Object>) find(pane, "planRecords");
          var texts = new ArrayList<String>();
          for (int index = 0; index < owner.getModel().getSize(); index++) {
            var row =
                (Container)
                    owner
                        .getCellRenderer()
                        .getListCellRendererComponent(
                            owner, owner.getModel().getElementAt(index), index, false, false);
            var chip =
                (JLabel) ((BorderLayout) row.getLayout()).getLayoutComponent(BorderLayout.EAST);
            row.setSize(owner.getWidth(), owner.getFixedCellHeight());
            row.doLayout();
            texts.add(chip.getText());
            assertTrue(
                chip.getWidth()
                    >= chip.getFontMetrics(chip.getFont()).stringWidth(chip.getText())
                        + chip.getInsets().left
                        + chip.getInsets().right,
                "at " + owner.getWidth() + " px the row cuts off " + chip.getText());
            var name = row.getAccessibleContext().getAccessibleName();
            assertTrue(
                name.endsWith(", Plan needs attention")
                    || name.endsWith(", Design match not checked"),
                name);
          }
          assertTrue(
              texts.contains(owner.getWidth() < 250 ? "Blocked" : "Plan needs attention"),
              texts.toString());
          return null;
        });
      }
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// An apply and the rollback of it are told apart in the list, by the engine's word for each.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void receiptRowsNameTheirKindInTheEnginesWords(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> fail("No plan selected"));
        });
    try {
      var when = Instant.parse("2026-12-09T02:51:00Z");
      var catalogue = catalogueWithRollback(new SiteArtifacts.Plan(PLAN, when, true, true));
      SwingUtilities.invokeAndWait(() -> pane.records.showRecords(catalogue, Map.of(), PLAN));
      for (int width : new int[] {215, 320}) {
        capture(pane, width, 380, "plan-receipt-kinds-" + theme.id());
        SwingUtilities.invokeAndWait(() -> {
          var owner = (JList<?>) find(pane, "planRecords");
          assertAppliedPlanRow(owner);
          String rollback = assertReceiptRow(owner, 1, "Roll back");
          String apply = assertReceiptRow(owner, 2, "Apply");
          assertTrue(rollback.startsWith("Receipt r-000000000002, Roll back, "), rollback);
          assertTrue(rollback.endsWith(", sandbox"), rollback);
          assertTrue(apply.startsWith("Receipt r-000000000001, Apply, "), apply);
          var hover =
              new MouseEvent(
                  owner,
                  MouseEvent.MOUSE_MOVED,
                  0,
                  0,
                  5,
                  owner.getCellBounds(1, 1).y + 2,
                  0,
                  false);
          assertTrue(owner.getToolTipText(hover).endsWith(". Kind in the receipt: rollback"));
        });
      }
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static void assertAppliedPlanRow(JList<?> owner) {
    var row = renderedRow(owner, 0, false);
    var applied = rowDetail(row);
    assertEquals(owner.getWidth() < 250 ? "Applied" : "Apply recorded", applied.getText());
    assertChipWhole(owner, applied);
    assertTrue(row.getAccessibleContext().getAccessibleName().endsWith(", Apply recorded"));
  }

  private static String assertReceiptRow(JList<?> owner, int index, String kind) {
    var row = renderedRow(owner, index, false);
    var detail = rowDetail(row);
    row.setSize(owner.getWidth(), owner.getFixedCellHeight());
    row.doLayout();
    assertEquals(kind + " · sandbox", detail.getText());
    // The action fits at narrow widths even if only part of the server name can be shown.
    int needed =
        detail.getFontMetrics(detail.getFont()).stringWidth(kind) + detail.getInsets().left;
    assertTrue(
        detail.getWidth() >= needed, "at " + owner.getWidth() + " px the row cuts off " + kind);
    return row.getAccessibleContext().getAccessibleName();
  }

  private static String planRecordDescription(PlanPane pane) {
    var owner = (JList<?>) find(pane, "planRecords");
    return renderedRow(owner, 0, true).getAccessibleContext().getAccessibleName();
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aSavedRenderFailureOffersTheRenderFormAndExactPreviewFinding(Theme theme) throws Exception {
    var path = site.resolve(".ae/plans").resolve(PLAN).resolve("renders/renders.json");
    Files.createDirectories(path.getParent());
    Files.writeString(
        path,
        ("{\"images\":[{\"failed\":{\"cause\":\"missing_assets\",\"code\":\"AE4005\","
                + "\"message\":\"The assets archive is missing.\"},\"image\":\"change\",\"view\":\"iso\"}],"
                + "\"plan_id\":\"%s\"}")
            .formatted(PLAN));
    var saved = RenderInspection.inspect(site, PLAN);
    assertEquals(RenderInspection.Status.UNVERIFIED, saved.status(), saved.reason());
    var formPlan = new AtomicReference<String>();
    var finding = new AtomicReference<String>();
    var pane = renderPane(theme, formPlan::set);
    edt(() -> {
      pane.renders().onOpen((view, image) -> finding.set(view + "." + image));
      return null;
    });
    try {
      edt(() -> pane.showPlan(PLAN, inspectedClear())).get(5, TimeUnit.SECONDS);
      capture(pane, 320, 360, "plan-pane-render-failed-" + theme.id());
      edt(() -> {
        var form = (JButton) find(pane, "renderRetry:iso.change.png");
        var preview = (JButton) find(pane, "renderOpen:iso.change.png");
        assertEquals("Render…", form.getText());
        assertEquals("plan.render", form.getActionCommand());
        assertEquals("Open render finding", preview.getText());
        assertEquals(
            "Render details",
            ((JToggleButton) find(pane, "renderDetails:iso.change.png"))
                .getAccessibleContext()
                .getAccessibleName());
        assertEquals(
            "Plan details",
            ((JToggleButton) find(pane, "planDetailsDisclosure"))
                .getAccessibleContext()
                .getAccessibleName());
        form.doClick();
        assertEquals(PLAN, formPlan.get());
        assertNull(finding.get());
        preview.doClick();
        assertEquals("iso.change", finding.get());
        openRenderDetails(
            pane,
            "renderDetails:iso.change.png",
            "AE4005 (missing_assets)\nThe assets archive is missing.");
        return null;
      });
      capture(pane, 320, 420, "plan-pane-render-failed-details-" + theme.id());
      edt(() -> {
        var name = "renderDetails:iso.change.png";
        var copy = (JButton) find(pane, name + "Copy");
        var output = (JTextArea) find(pane, name + "Output");
        copy.doClick();
        assertEquals(output.getText(), output.getSelectedText());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void pendingMarkerRetryReadsLocalFilesWithoutOpeningRender(Theme theme) throws Exception {
    Path marker = Files.createFile(RealRenderFixture.install(site).resolve(".pending"));
    var pane = renderPane(theme, id -> fail("Retry must not open the Render form"));
    try {
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertEquals(
            "The saved renders are not ready to open.",
            ((JTextArea) find(pane, "renderListProblem")).getText());
        assertNull(find(pane, "renderProgress"));
        assertNull(find(pane, "stopRenderRun"));
        assertNull(find(pane, "renderOpen:iso.change.png"));
        assertTrue(pane.renders().canRetrySavedRenders());
        return null;
      });
      capture(pane, 320, 360, "plan-pane-render-pending-" + theme.id());
      Files.delete(marker);
      var reread = new CompletableFuture<Void>();
      edt(() -> {
        var retry = (JButton) find(pane, "retrySavedRenders");
        assertEquals("Retry", retry.getText());
        assertEquals("plan.retry-renders", retry.getActionCommand());
        var action = Actions.get(retry.getActionCommand());
        assertEquals("Retry saved renders", action.name());
        assertNull(action.command());
        retry.addHierarchyListener(event -> {
          if ((event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0)
            SwingUtilities.invokeLater(() -> reread.complete(null));
        });
        retry.doClick();
        return null;
      });
      reread.get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertNull(find(pane, "renderListProblem"));
        assertNull(find(pane, "retrySavedRenders"));
        var thumbnail = (JButton) find(pane, "renderOpen:iso.change.png");
        assertNotNull(thumbnail.getIcon());
        assertTrue(Buttons.acts(thumbnail));
        assertFalse(pane.renders().canRetrySavedRenders());
        return null;
      });
      capture(pane, 320, 360, "plan-pane-render-reopened-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void savedRenderFaultsKeepDiagnosticsInCopyableDetails(Theme theme) throws Exception {
    var directory = RealRenderFixture.install(site);
    var index = directory.resolve("renders.json");
    var originalIndex = Files.readString(index);
    Files.writeString(index, "{not JSON");
    var pane = renderPane(theme, id -> fail("Inspecting files must not open the Render form"));
    try {
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      captureListFault(pane, theme, "invalid-list", RenderInspection.Status.MALFORMED);
      Files.delete(index);
      Files.createSymbolicLink(index, directory.resolve("outside.json"));
      edt(pane::refreshRenders).get(5, TimeUnit.SECONDS);
      captureListFault(pane, theme, "refused-list", RenderInspection.Status.REFUSED);
      Files.delete(index);
      Files.createDirectory(index);
      edt(pane::refreshRenders).get(5, TimeUnit.SECONDS);
      captureListFault(pane, theme, "unreadable-list", RenderInspection.Status.UNREADABLE);
      Files.delete(index);
      Files.writeString(index, originalIndex);
      var rendered =
          (RenderInspection.Rendered) RenderInspection.inspect(site, PLAN).entries().getFirst();
      Files.write(directory.resolve(rendered.filename()), new byte[] {1, 2, 3});
      var image = RenderImage.read(site, PLAN, rendered);
      assertEquals(RenderImage.Status.MALFORMED, image.status());
      edt(pane::refreshRenders).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertNull(find(pane, "renderListProblem"));
        var headline = (JTextArea) find(pane, "renderTileProblem:" + rendered.filename());
        assertTrue(headline.getText().startsWith("Studio couldn’t open"));
        assertFalse(headline.getText().contains(image.reason()));
        openRenderDetails(pane, "renderDetails:" + rendered.filename(), image.reason());
        return null;
      });
      capture(pane, 320, 420, "plan-pane-render-invalid-image-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void stopTargetsOnlyTheTrackedRenderForThisPlan(Theme theme) throws Exception {
    Files.createFile(RealRenderFixture.install(site).resolve(".pending"));
    var owner = new LocalCommandRuns();
    var started = new CountDownLatch(1);
    var stopped = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var commands =
        List.of(
            RenderGeneration.invocation(
                site.resolve("ae"), site, PLAN, "assets.zip", "iso", "change"),
            RenderGeneration.invocation(
                site.resolve("ae"), site, PLAN, "assets.zip", "top", "change"));
    var run =
        CommandTestHooks.submitBatch(
            owner,
            "renderAll",
            commands,
            new LocalCommandRuns.BatchRun() {
              public List<Invocation> invocations() {
                return commands;
              }

              public RenderBatch.Result run(LocalCommandRuns.Entry entry) {
                started.countDown();
                try {
                  if (!release.await(10, TimeUnit.SECONDS))
                    throw new AssertionError("Render not released");
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                  throw new AssertionError(e);
                }
                return new RenderBatch.Result(List.of(), entry.cancellationRequested(), false);
              }

              public void cancel() {
                stopped.countDown();
              }
            },
            15000,
            () -> null);
    var pane = renderPane(theme, id -> fail("Stop must not open the Render form"));
    try {
      assertTrue(started.await(5, TimeUnit.SECONDS));
      edt(() -> {
        pane.renders().activeRun(run);
        return null;
      });
      edt(() -> pane.renders().showPlan("p-0000000000000001")).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertFalse(pane.renders().canStopRender());
        assertNull(find(pane, "stopRenderRun"));
        return null;
      });
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      capture(pane, 320, 360, "plan-pane-render-running-" + theme.id());
      edt(() -> {
        assertTrue(pane.renders().canStopRender());
        assertNull(find(pane, "retrySavedRenders"));
        var stop = (JButton) find(pane, "stopRenderRun");
        assertEquals("plan.stop-render", stop.getActionCommand());
        var action = Actions.get(stop.getActionCommand());
        assertEquals("Stop render", action.name());
        assertNull(action.command());
        stop.doClick();
        assertFalse(pane.renders().canStopRender());
        assertNull(find(pane, "stopRenderRun"));
        return null;
      });
      assertTrue(stopped.await(5, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @Test
  void clickingAMovedCameraTileOpensTheMovedCameraImageInThePanel() throws Exception {
    Path dir = Files.createDirectories(site.resolve(".ae/plans").resolve(PLAN).resolve("renders"));
    try (var input = getClass().getResourceAsStream("/contracts/render/camera-view.json")) {
      Files.writeString(
          dir.resolve("renders.json"),
          new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
              .replace("p-5160af9d302b9546", PLAN));
    }
    Files.write(dir.resolve("iso.after.png"), new byte[] {1});
    Files.write(dir.resolve("iso.after.camera.png"), new byte[] {2});
    var shown = new AtomicReference<RenderInspection.Rendered>();
    var pane = renderPane(Theme.DARK, id -> {});
    var panel =
        edt(() ->
            new org.assemblyengine.studio.ui.RenderPanel(
                new org.assemblyengine.studio.ui.RenderPanel.Backend() {
                  public RenderInspection.Result inspect(String id) {
                    return RenderInspection.inspect(site, id);
                  }

                  public org.assemblyengine.studio.artifacts.RenderImage.Result image(
                      String id, RenderInspection.Rendered entry) {
                    shown.set(entry);
                    return new org.assemblyengine.studio.artifacts.RenderImage.Result(
                        org.assemblyengine.studio.artifacts.RenderImage.Status.UNVERIFIED,
                        "Image unverified",
                        new BufferedImage(16, 9, BufferedImage.TYPE_INT_RGB));
                  }
                },
                id -> {}));
    try {
      edt(() -> {
        pane.renders()
            .onOpen(
                org.assemblyengine.studio.workspace.RenderOpening.opener(
                    Runnable::run, () -> {}, () -> panel));
        return null;
      });
      edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
      edt(() -> pane.showPlan(PLAN, inspectedClear())).get(5, TimeUnit.SECONDS);
      edt(() -> {
        ((JButton) find(pane, "renderOpen:iso.after.camera.png")).doClick();
        return null;
      });
      long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (!edt(
          () ->
              shown.get() != null
                  && shown.get().camera() != null
                  && ((JTextArea) find(panel, "renderDetails"))
                      .getText()
                      .contains("Moved camera"))) {
        if (System.nanoTime() > end) fail("The moved-camera image was not opened");
        Thread.sleep(10);
      }
    } finally {
      edt(() -> {
        panel.close();
        return null;
      });
    }
  }

  private PlanPane renderPane(Theme theme, Consumer<String> form) throws Exception {
    return edt(() -> {
      StudioTheme.install(theme);
      var pane = new PlanPane(site, form);
      pane.renders().onOpen((view, image) -> fail("Unexpected preview navigation"));
      return pane;
    });
  }

  private void captureListFault(
      PlanPane pane, Theme theme, String state, RenderInspection.Status status) throws Exception {
    var result = RenderInspection.inspect(site, PLAN);
    assertEquals(status, result.status());
    edt(() -> {
      var headline = (JTextArea) find(pane, "renderListProblem");
      assertFalse(headline.getText().contains(result.reason()));
      assertNotNull(find(pane, "retrySavedRenders"));
      openRenderDetails(pane, "renderListDetails", result.reason());
      return null;
    });
    capture(pane, 320, 420, "plan-pane-render-" + state + "-" + theme.id());
  }

  private static void openRenderDetails(PlanPane pane, String name, String expected) {
    var toggle = (JToggleButton) find(pane, name);
    var section = (Disclosure) SwingUtilities.getAncestorOfClass(Disclosure.class, toggle);
    if (!section.content().isVisible()) toggle.doClick();
    assertTrue(section.content().isVisible());
    var output = (JTextArea) find(pane, name + "Output");
    assertEquals(expected, output.getText());
    assertFalse(output.isEditable());
    var copy = (JButton) find(pane, name + "Copy");
    assertEquals("edit.copy", copy.getActionCommand());
  }

  private static PlanInspection.Result inspectedDesign(int elements, boolean releases) {
    return new PlanInspection.Result(
        PlanInspection.Status.UNVERIFIED,
        "Saved plan read. This does not check the current world.",
        new PlanInspection.Manifest(
            PLAN,
            false,
            elements,
            new PlanInspection.Provenance("model", "snapshot", "build"),
            List.of("iso", "top"),
            releases),
        new PlanCells.Result(PlanCells.Status.AVAILABLE, "Saved plan cells.", List.of()));
  }

  private static PlanInspection.Result inspected(PlanCells.Cell... cells) {
    return new PlanInspection.Result(
        PlanInspection.Status.UNVERIFIED,
        "Saved plan read. This does not check the current world.",
        new PlanInspection.Manifest(
            PLAN,
            false,
            0,
            new PlanInspection.Provenance("model", "snapshot", "build"),
            List.of("iso", "top")),
        new PlanCells.Result(PlanCells.Status.AVAILABLE, "Saved plan cells.", List.of(cells)));
  }

  private static PlanInspection.Result inspectedClear() {
    return inspected(
        new PlanCells.Cell(0, 0, 0, PlanCells.Kind.CLEAR, null, List.of(), List.of(), null, null));
  }

  private static void publishRender(Path site) throws Exception {
    RealRenderFixture.install(site);
  }

  private static <T> T edt(Callable<T> task) throws Exception {
    var result = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        result.set(task.call());
      } catch (RuntimeException e) {
        throw e;
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    });
    return result.get();
  }

  /// The plan's counts as a screen reader hears them.
  private static String counts(PlanPane pane) {
    return find(pane, "selectedPlanFigures").getAccessibleContext().getAccessibleName();
  }

  private static void capture(JComponent panel, int width, int height, String name)
      throws Exception {
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    edt(() -> {
      panel.setSize(width, height);
      layout(panel);
      var graphics = image.createGraphics();
      panel.printAll(graphics);
      graphics.dispose();
      return null;
    });
    var out = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(out);
    ImageIO.write(image, "png", out.resolve(name + "-" + width + ".png").toFile());
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static JLabel labelled(Container root, String text) {
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label && text.equals(label.getText())) return label;
      if (child instanceof Container nested) {
        var found = labelled(nested, text);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
