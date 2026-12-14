package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.HierarchyEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.RealRenderFixture;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Disclosure;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanPaneTest {
  private static final String PLAN = RealRenderFixture.PLAN;
  @TempDir Path site;

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  void materialNamesStayDistinctInADockedPlanFromTheRealEngine(Theme theme) throws Exception {
    var fixture = EarthworksPlanFixture.create(site);
    var root = fixture.site();
    var id = fixture.planId();
    var result = PlanInspection.inspect(root, id);
    var catalogue = SiteArtifacts.read(root);
    assertEquals(PlanCells.Status.AVAILABLE, result.cells().status());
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
        pane.records.showRecords(catalogue, java.util.Map.of(), id, id);
        var rows = (JList<?>) find(pane, "planRecords");
        var row = rows.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
        assertTrue(row.getAccessibleName().contains("Has block changes"));
        pane.showMaterial();
        return null;
      });
      capture(pane, 240, 540, "r13-plan-material-" + theme.id());
      edt(() -> {
        var table = (javax.swing.JTable) find(pane, "planMaterialBlocks");
        assertEquals(2, table.getRowCount());
        var displayed = new java.util.HashSet<String>();
        for (int row = 0; row < table.getRowCount(); row++) {
          var cell = (JLabel) table.prepareRenderer(table.getCellRenderer(row, 0), row, 0);
          var full = (String) table.getValueAt(row, 0);
          assertEquals(full, cell.getToolTipText());
          assertEquals(full, cell.getAccessibleContext().getAccessibleName());
          assertTrue(full.endsWith(cell.getText().replace("…", "")) && cell.getText().length() > 1);
          assertTrue(displayed.add(cell.getText()), "Each block ID must look different");
        }
        var newer = new SiteArtifacts.Plan(id, Instant.now().plusSeconds(1), false, true);
        pane.records.showRecords(
            new SiteArtifacts.Snapshot(List.of(newer), List.of()), java.util.Map.of(), id, id);
        var rows = (JList<?>) find(pane, "planRecords");
        var row = rows.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
        assertTrue(row.getAccessibleName().contains("Cells not read"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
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

  @Test
  void noSelectedPlanOnlyOffersPlanningWhenItIsNext() throws Exception {
    var requested = new java.util.ArrayList<String>();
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
            new org.assemblyengine.studio.actions.ActionContext() {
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
        var create = (JButton) find(pane, "selectedPlanCreate");
        assertNull(find(pane, "selectedPlanSelect"));
        assertTrue(create.isVisible() && create.isEnabled());
        assertNotNull(
            SwingUtilities.getAncestorOfClass(
                org.assemblyengine.studio.ui.EmptyState.class, create));
        create.doClick();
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
        assertFalse(((JButton) find(pane, "renderPlan")).isEnabled());
        ((JButton) find(pane, "renderPlan")).doClick();
        assertNull(requested.get());
        pane.clearPlan();
        assertNull(pane.selectedPlanId());
        assertFalse(((JButton) find(pane, "renderPlan")).isEnabled());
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
      var plan =
          inspected(
              new PlanCells.Cell(
                  0, 0, 0, PlanCells.Kind.CLEAR, null, List.of(), List.of(), null, null));
      edt(() -> pane.showPlan(PLAN, plan, metadata)).get(5, TimeUnit.SECONDS);
      edt(() -> {
        var summary = (JTextArea) find(pane, "selectedPlanSummary");
        var date = (JLabel) find(pane, "selectedPlanDate");
        var design = (JTextArea) find(pane, "selectedPlanDesign");
        assertTrue(date.getText().contains("Nov 2026"));
        assertEquals(
            "No completed Apply receipt found",
            ((JLabel) find(pane, "selectedPlanState")).getText());
        assertTrue(summary.getText().contains("0 writes, 1 clears"));
        assertEquals("Matches current design", design.getText());
        assertFalse(design.getParent().isVisible());
        assertEquals("Summary", tabs(pane).getTitleAt(tabs(pane).getSelectedIndex()));
        assertFalse(summary.getText().contains("World snapshot"));
        assertEquals(PLAN, ((JLabel) find(pane, "selectedPlanTitle")).getToolTipText());
        assertEquals("p-1ff8f4e3", ((JLabel) find(pane, "selectedPlanTitle")).getText());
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
        ((JButton) find(pane, "renderPlan")).doClick();
        ((JButton) find(pane, "applyPlan")).doClick();
        assertEquals(PLAN, rendered.get());
        assertEquals(PLAN, applied.get());
        pane.setActionAvailability("Choose assets first.", "Plan has changed.");
        for (String name : List.of("renderPlan", "applyPlan")) {
          assertFalse(((JButton) find(pane, name)).isEnabled());
          assertNotNull(((JButton) find(pane, name)).getToolTipText());
        }
        assertNull(find(pane, "renderSelectedPlan"), "The action row has the only Render button");
        pane.showMaterial();
        assertEquals("Material", tabs(pane).getTitleAt(tabs(pane).getSelectedIndex()));
        pane.clearPlan();
        for (String name : List.of("renderPlan", "applyPlan"))
          assertFalse(((JButton) find(pane, name)).isEnabled());
        return null;
      });
    } finally {
      edt(() -> {
        pane.close();
        return null;
      });
    }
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

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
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
          return new MaterialPanel(input -> {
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
            return org.assemblyengine.studio.artifacts.PlanMaterials.summarize(input);
          });
        });
    var initial = edt(() -> panel.showPlan(cells));
    assertTrue(started.await(5, TimeUnit.SECONDS));
    edt(() -> {
      var action = (JButton) find(panel, "materialCountAction");
      assertEquals("plan.cancel-materials", action.getActionCommand());
      action.doClick(0);
      assertEquals("Stopped counting cells in this plan.", panel.text());
      assertEquals("plan.retry-materials", action.getActionCommand());
      action.doClick(0);
      return null;
    });
    assertTrue(interrupted.await(5, TimeUnit.SECONDS));
    initial.get(5, TimeUnit.SECONDS);
    long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (edt(panel::canCancel) && System.nanoTime() < limit) Thread.sleep(5);
    assertEquals(2, runs.get());
    assertTrue(edt(panel::text).contains("Cells to write: 0"));
    assertFalse(edt(panel::canRetry));
  }

  @Test
  void planPaneWithAndWithoutRendersAndPreviewRenderCardInEveryTheme() throws Exception {
    for (var theme : Theme.values()) {
      for (boolean populated : new boolean[] {false, true}) {
        Path selectedSite = site.resolve(theme.id() + "-" + populated);
        if (populated) publishRender(selectedSite);
        var opened = new AtomicReference<String>();
        var pane =
            edt(() -> {
              StudioTheme.install(theme);
              var panel = new PlanPane(selectedSite, id -> {});
              panel.renders().onOpen((view, image) -> opened.set(view + "." + image));
              panel.onApply(id -> {});
              panel.records.showRecords(
                  new org.assemblyengine.studio.artifacts.SiteArtifacts.Snapshot(
                      List.of(
                          new org.assemblyengine.studio.artifacts.SiteArtifacts.Plan(
                              PLAN, Instant.parse("2026-11-17T12:00:00Z"), false, true)),
                      List.of()),
                  java.util.Map.of(),
                  PLAN,
                  PLAN);
              return panel;
            });
        try {
          edt(() ->
                  pane.showPlan(
                      PLAN,
                      inspected(),
                      new PlanPane.Metadata(
                          ArtifactDate.fileTime(Instant.parse("2026-11-17T12:00:00Z")),
                          PlanPane.ApplyReceipt.NOT_FOUND,
                          "Matches current design")))
              .get(5, TimeUnit.SECONDS);
          assertEquals(populated, edt(() -> pane.renders().isVisible()));
          for (int width : new int[] {320, 480}) {
            capture(
                pane,
                width,
                640,
                "plan-pane-" + (populated ? "renders" : "empty") + "-" + theme.id());
            edt(() -> {
              var list = (javax.swing.JList<?>) find(pane, "planRecords");
              var viewport = (javax.swing.JViewport) list.getParent();
              assertTrue(list.getWidth() > 0 && list.getWidth() <= viewport.getExtentSize().width);
              ((JToggleButton) find(pane, "planDetailsDisclosure")).doClick();
              return null;
            });
            capture(
                pane,
                width,
                640,
                "plan-pane-details-" + (populated ? "renders-" : "empty-") + theme.id());
            edt(() -> {
              ((JToggleButton) find(pane, "planDetailsDisclosure")).doClick();
              return null;
            });
            if (populated)
              edt(() -> {
                var thumbnail = (JButton) find(pane, "renderOpen:iso.change.png");
                assertNotNull(thumbnail.getIcon());
                // The view's name fits under the picture whole; the action is in its name.
                assertEquals("Isometric", thumbnail.getText());
                assertTrue(
                    thumbnail
                        .getAccessibleContext()
                        .getAccessibleName()
                        .startsWith("Open render: isometric"));
                opened.set(null);
                thumbnail.doClick();
                assertEquals("iso.change", opened.get());
                return null;
              });
            edt(() -> {
              pane.showMaterial();
              return null;
            });
            capture(pane, width, 640, "plan-material-" + theme.id());
            edt(() -> {
              tabs(pane).setSelectedIndex(0);
              return null;
            });
          }
        } finally {
          edt(() -> {
            pane.close();
            return null;
          });
        }
      }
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
        assertTrue(edt(() -> ((JButton) find(preview, "renderImageSize")).isEnabled()));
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
              java.util.Map.of(),
              PLAN,
              PLAN);
          assertFalse(planRecordDescription(panel).contains("Ready to apply"));
          return panel;
        });
    try {
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      edt(() -> {
        var apply = (JButton) find(pane, "applyPlan");
        assertFalse(apply.isEnabled());
        assertTrue(apply.getToolTipText().contains("no cells"));
        apply.doClick();
        assertTrue(planRecordDescription(pane).contains("No cells"));
        assertTrue(
            ((JTextArea) find(pane, "selectedPlanSummary"))
                .getText()
                .contains("0 writes, 0 clears"));
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// A plan a finished Apply holds is not offered for Apply again: the summary says which Apply
  /// wrote it, and the next step is to roll it back. Once rolled back, Apply opens for it again.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  void aPlanAnApplyHoldsOffersRollBackInPlaceOfApply(Theme theme) throws Exception {
    var pane = renderPane(theme, id -> {});
    var holding = new String[] {"r-000000000001"};
    var rolledBack = new java.util.ArrayList<String>();
    var applied = new java.util.ArrayList<String>();
    try {
      edt(() -> {
        pane.onApply(applied::add);
        pane.onRollBack(rolledBack::add);
        pane.applied(id -> id.equals(PLAN) ? holding[0] : null);
        pane.attachActions(
            new org.assemblyengine.studio.actions.ActionContext() {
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
        assertFalse(apply.isEnabled());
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
        assertTrue(apply.isEnabled());
        assertNull(pane.applyReason(PLAN, null));
        assertFalse(next.getParent().isVisible());
        apply.doClick();
        assertEquals(List.of(PLAN), applied);
        // A staged plan an earlier Apply stopped partway through says so beside an open Apply.
        String partway =
            "An earlier Apply stopped partway: 1 of 2 stages are applied on sandbox. Apply"
                + " sends the rest.";
        pane.stoppedPartway(id -> id.equals(PLAN) ? partway : null);
        assertTrue(apply.isEnabled());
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
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  void aDesignAlreadyInTheWorldIsSaidToBe(Theme theme) throws Exception {
    var pane = renderPane(theme, id -> {});
    try {
      edt(() -> {
        pane.onApply(id -> fail("A plan with nothing to apply offers no Apply"));
        // Create plan… is a command the pane could offer next, so its absence is the pane's.
        pane.attachActions(
            new org.assemblyengine.studio.actions.ActionContext() {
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
        pane.records.showRecords(
            new SiteArtifacts.Snapshot(
                List.of(
                    new SiteArtifacts.Plan(
                        PLAN, Instant.parse("2026-11-17T12:00:00Z"), false, true)),
                List.of()),
            java.util.Map.of(),
            PLAN,
            PLAN);
        return null;
      });
      // An empty plan alone is not said to be in the world: the run that made it must have said so.
      edt(() -> pane.showPlan(PLAN, inspectedDesign(6, false))).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertEquals(
            "This plan has no cells to apply.",
            ((JTextArea) find(pane, "selectedPlanApplyReason")).getText());
        return null;
      });
      var inPlace =
          new org.assemblyengine.studio.contracts.EngineFinding(
              "AE5007",
              "nothing_written",
              "platform wrote nothing: nothing_written.",
              null,
              null,
              null,
              "platform");
      var world = new PlanList.World[] {new PlanList.World(PlanList.World.Kind.CURRENT, null)};
      edt(() -> {
        pane.planFindings(id -> id.equals(PLAN) ? List.of(inPlace) : List.of());
        pane.world(id -> id.equals(PLAN), id -> world[0]);
        return null;
      });
      edt(() -> pane.showPlan(PLAN, inspectedDesign(6, false))).get(5, TimeUnit.SECONDS);
      capture(pane, 320, 360, "plan-design-in-world-" + theme.id());
      edt(() -> {
        var reason = (JTextArea) find(pane, "selectedPlanApplyReason");
        assertEquals(PlanPane.IN_WORLD, reason.getText());
        assertTrue(reason.isVisible());
        assertFalse(((JButton) find(pane, "applyPlan")).isEnabled());
        assertFalse(find(pane, "selectedPlanNext").getParent().isVisible(), "nothing to do next");
        assertTrue(planRecordDescription(pane).contains(PlanList.IN_WORLD));
        return null;
      });
      // A Roll back after the snapshot was fetched: the plan no longer says the design is in the
      // world, in its row or its summary, and the next step is to fetch the world again.
      var rollback =
          new SiteArtifacts.Receipt(
              "r-000000000002",
              "p-93eac92c8fbfeb59",
              "rollback",
              "done",
              "sandbox",
              Instant.parse("2026-11-17T12:05:00Z"),
              2579397L);
      edt(() -> {
        world[0] = new PlanList.World(PlanList.World.Kind.CHANGED, rollback);
        pane.updateMetadata(
            new PlanPane.Metadata(
                "Confirmed", PlanPane.ApplyReceipt.NOT_FOUND, "Matches the design."));
        return null;
      });
      capture(pane, 320, 360, "plan-design-world-changed-" + theme.id());
      edt(() -> {
        var reason = (JTextArea) find(pane, "selectedPlanApplyReason");
        assertEquals(
            "This plan has no cells to apply. Roll back r-2 changed the world after this"
                + " plan's world snapshot was fetched. Fetch the world again to see what it"
                + " holds now.",
            reason.getText());
        assertFalse(reason.getText().contains("already in the world"));
        assertFalse(((JButton) find(pane, "applyPlan")).isEnabled());
        var next = (JButton) find(pane, "selectedPlanNext");
        assertEquals("Fetch world…", next.getText());
        assertTrue(next.getParent().isVisible());
        assertTrue(planRecordDescription(pane).contains(PlanList.WORLD_CHANGED));
        assertFalse(planRecordDescription(pane).contains(PlanList.IN_WORLD));
        // The toolbar's Apply asks the same rule and gets the same reason.
        assertEquals(reason.getText(), pane.applyReason(PLAN, null));
        assertEquals(reason.getText(), pane.applyReason(PLAN, "Choose an engine first."));
        return null;
      });
      // The site now uses another snapshot: neither "in the world" nor "world changed".
      edt(() -> {
        world[0] = new PlanList.World(PlanList.World.Kind.OTHER_SNAPSHOT, null);
        pane.updateMetadata(
            new PlanPane.Metadata(
                "Confirmed", PlanPane.ApplyReceipt.NOT_FOUND, "Matches the design."));
        assertEquals(
            "This plan has no cells to apply.",
            ((JTextArea) find(pane, "selectedPlanApplyReason")).getText());
        assertTrue(planRecordDescription(pane).contains(PlanList.OUT_OF_DATE));
        world[0] = new PlanList.World(PlanList.World.Kind.CURRENT, null);
        pane.updateMetadata(
            new PlanPane.Metadata(
                "Confirmed", PlanPane.ApplyReceipt.NOT_FOUND, "Matches the design."));
        return null;
      });
      // A plan that releases an element changes the index, so it is not said to be in the world.
      // With no cells it still has that to apply, and with cells in place it says what a rename
      // does to them.
      edt(() -> pane.showPlan(PLAN, inspectedDesign(6, true))).get(5, TimeUnit.SECONDS);
      capture(pane, 320, 360, "plan-design-renamed-" + theme.id());
      edt(() -> {
        assertEquals(
            org.assemblyengine.studio.cli.PlanEvents.RENAMED,
            ((JTextArea) find(pane, "selectedPlanApplyReason")).getText());
        assertTrue(((JButton) find(pane, "applyPlan")).isEnabled());
        assertNull(pane.applyReason(PLAN, null));
        assertFalse(find(pane, "selectedPlanNext").getParent().isVisible());
        return null;
      });
      edt(() -> {
        pane.planFindings(id -> List.of());
        pane.world(id -> false, id -> world[0]);
        return null;
      });
      edt(() -> pane.showPlan(PLAN, inspectedDesign(0, false))).get(5, TimeUnit.SECONDS);
      edt(() -> {
        assertEquals(
            "This plan has no cells to apply.",
            ((JTextArea) find(pane, "selectedPlanApplyReason")).getText());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  /// The summary has room for the sentence that the site uses another snapshot, at the width of a
  /// narrow Plan pane too, with the buttons still below it.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  void theSummarySaysWhenTheSiteUsesAnotherSnapshot(Theme theme) throws Exception {
    var pane = renderPane(theme, id -> {});
    try {
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      var made = Instant.now().minus(2, java.time.temporal.ChronoUnit.HOURS);
      var used = made.plus(9, java.time.temporal.ChronoUnit.MINUTES);
      String text =
          SnapshotAge.planLine(
              new CommandFlow.Inputs("a".repeat(64), null),
              new StoredInputs.Stored("a".repeat(64), "manifest", made),
              new CommandFlow.Inputs("b".repeat(64), null),
              new StoredInputs.Stored("b".repeat(64), "manifest", used));
      assertTrue(text.endsWith("Create a new plan to compare the design with it."), text);
      var ran = new java.util.ArrayList<String>();
      var refusal = new String[1];
      edt(() -> {
        pane.attachActions(
            new org.assemblyengine.studio.actions.ActionContext() {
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
          var again = (javax.swing.JButton) find(pane, "selectedPlanAgain");
          var row = again.getParent();
          assertTrue(row.isVisible() && again.isEnabled());
          assertEquals("Create plan…", again.getText());
          assertTrue(row.getY() >= line.getY() + line.getHeight());
          assertTrue(again.getWidth() >= again.getPreferredSize().width, "the label is whole");
          var actions = find(pane, "selectedPlanActions");
          assertTrue(actions.getY() >= row.getY() + row.getHeight(), "the buttons are below it");
          return null;
        });
      }
      edt(() -> {
        var again = (javax.swing.JButton) find(pane, "selectedPlanAgain");
        again.doClick(0);
        assertEquals(List.of("plan.again"), ran);
        // An older plan whose site has a current newest plan offers that plan.
        pane.snapshot("The newest plan, p-12345678, was made from it.", "go.newest-plan");
        assertTrue(again.getParent().isVisible());
        assertEquals("Open newest plan", again.getText());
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
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  void theSummaryOffersToRestartAStoppedEngineUnderWhatIsOutOfDate(Theme theme) throws Exception {
    var pane = renderPane(theme, id -> {});
    try {
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      var made = Instant.now().minus(2, java.time.temporal.ChronoUnit.HOURS);
      var used = made.plus(9, java.time.temporal.ChronoUnit.MINUTES);
      String text =
          SnapshotAge.planLine(
                  new CommandFlow.Inputs("a".repeat(64), null),
                  new StoredInputs.Stored("a".repeat(64), "manifest", made),
                  new CommandFlow.Inputs("b".repeat(64), null),
                  new StoredInputs.Stored("b".repeat(64), "manifest", used))
              + " "
              + WorkspaceView.PLAN_NEEDS_ENGINE;
      var ran = new java.util.ArrayList<String>();
      edt(() -> {
        pane.attachActions(
            new org.assemblyengine.studio.actions.ActionContext() {
              public void run(String id) {
                ran.add(id);
              }

              public String commandLine(String id) {
                return "";
              }

              public void status(String status) {}

              public String unavailableReason(String id) {
                return id.equals("plan.again") ? WorkspaceView.PLAN_NEEDS_ENGINE : null;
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
          var restart = (javax.swing.JButton) find(pane, "selectedPlanAgain");
          var row = restart.getParent();
          assertTrue(row.isVisible() && restart.isEnabled());
          assertEquals("Restart engine", restart.getText());
          assertEquals("language.restart", restart.getClientProperty("studio.actionId"));
          assertTrue(row.getY() >= line.getY() + line.getHeight());
          assertTrue(restart.getWidth() >= restart.getPreferredSize().width, "the label is whole");
          var actions = find(pane, "selectedPlanActions");
          assertTrue(actions.getY() >= row.getY() + row.getHeight(), "the buttons are below it");
          return null;
        });
      }
      edt(() -> {
        ((javax.swing.JButton) find(pane, "selectedPlanAgain")).doClick(0);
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
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  void theSummarySaysAConfirmationBesideTheRecordedSnapshot(Theme theme) throws Exception {
    var pane = renderPane(theme, id -> {});
    try {
      edt(() -> pane.showPlan(PLAN, inspected())).get(5, TimeUnit.SECONDS);
      var made = Instant.now().minus(2, java.time.temporal.ChronoUnit.HOURS);
      var confirmedAt = made.plus(30, java.time.temporal.ChronoUnit.MINUTES);
      var plan =
          new org.assemblyengine.studio.artifacts.SiteArtifacts.Plan(
              PLAN, made, false, true, "a".repeat(64), null);
      var used = new CommandFlow.Inputs("b".repeat(64), null);
      var again =
          new org.assemblyengine.studio.settings.SiteState.Planned(
              PLAN, "f".repeat(64), confirmedAt.toEpochMilli(), "b".repeat(64), null);
      String confirmation = SnapshotAge.confirmation(plan, again, used);
      String text =
          SnapshotAge.planLine(
              new StoredInputs.Stored("a".repeat(64), "manifest", made),
              confirmation,
              CommandFlowFacts.lastMadeFrom(plan, again),
              new StoredInputs.Stored("b".repeat(64), "manifest", confirmedAt),
              used,
              new StoredInputs.Stored("b".repeat(64), "manifest", confirmedAt),
              null);
      assertEquals(
          "World snapshot file modified "
              + org.assemblyengine.studio.ui.Dates.format(made)
              + ". Confirmed "
              + org.assemblyengine.studio.ui.Dates.format(confirmedAt)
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
          var actions = find(pane, "selectedPlanActions");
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
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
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
        pane.records.showRecords(catalogue, java.util.Map.of(), null, PLAN);
        var rows = (JList<?>) find(pane, "planRecords");
        var row = rows.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
        assertTrue(row.getAccessibleName().contains("Design match not checked"));
        pane.records.otherInputs(PLAN, "Older snapshot", sentence);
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
              (JLabel)
                  ((java.awt.BorderLayout) row.getLayout())
                      .getLayoutComponent(java.awt.BorderLayout.EAST);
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
                      new java.awt.event.MouseEvent(
                          owner,
                          java.awt.event.MouseEvent.MOUSE_MOVED,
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
        pane.records.otherInputs(null, "", "");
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
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  @SuppressWarnings("unchecked")
  void aRolledBackPlanSaysSoAndWhen(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> {});
        });
    try {
      var when = Instant.parse("2026-12-09T23:23:00Z");
      var catalogue =
          new SiteArtifacts.Snapshot(
              List.of(new SiteArtifacts.Plan(PLAN, when, false, true)),
              List.of(
                  new SiteArtifacts.Receipt(
                      "r-000000000002", PLAN, "rollback", "done", "sandbox", when.plusSeconds(60)),
                  new SiteArtifacts.Receipt(
                      "r-000000000001", PLAN, "apply", "rolled_back", "sandbox", when)));
      var seen =
          java.util.Map.of(
              "r-000000000002", new ArtifactDate(when.plusSeconds(90), "Seen by Studio"));
      var sentence = PlanList.rolledBack(PlanList.rollbackOf(catalogue, PLAN), seen);
      assertEquals(
          "Rolled back by receipt r-2, seen by Studio "
              + org.assemblyengine.studio.ui.Dates.format(when.plusSeconds(90))
              + ".",
          sentence);
      edt(() -> {
        pane.records.showRecords(catalogue, seen, null, PLAN);
        return null;
      });
      // A plan with cells, as a rolled back plan has: an empty one reads as nothing to apply.
      var cells = new java.util.ArrayList<PlanCells.Cell>();
      for (int x = 0; x < 4; x++)
        cells.add(
            new PlanCells.Cell(
                x, 64, 0, PlanCells.Kind.WRITE, null, List.of(), List.of(), null, null));
      // Not out of date, it can be applied again, and the row and the summary both say so: the
      // same plan id comes back when the same design is planned on the same snapshot.
      // While Apply would not open, as while Studio looks for the engine, nothing says it can be
      // applied again: it said so beside a disabled Apply.
      edt(() -> {
        pane.records.applicable(id -> false);
        var owner = (JList<Object>) find(pane, "planRecords");
        assertEquals(PlanList.ROLLED_BACK, planChip(owner).getText());
        var name = planRowName(owner);
        assertTrue(name.endsWith(". " + sentence), name);
        assertFalse(name.contains("reapply") || name.contains("applied again"), name);
        return null;
      });
      // Nor while its manifest can't be read or records blocking findings, though the pane has
      // not read the plan's files to say why Apply would refuse.
      edt(() -> {
        pane.records.applicable(id -> true);
        pane.records.showRecords(
            new SiteArtifacts.Snapshot(
                List.of(new SiteArtifacts.Plan(PLAN, when, false, false)),
                catalogue.receipts(),
                catalogue.server()),
            seen,
            null,
            PLAN);
        var owner = (JList<Object>) find(pane, "planRecords");
        assertEquals(PlanList.ROLLED_BACK, planChip(owner).getText());
        var name = planRowName(owner);
        assertFalse(name.contains("reapply") || name.contains("applied again"), name);
        pane.records.showRecords(catalogue, seen, null, PLAN);
        return null;
      });
      assertEquals(
          sentence, PlanList.rolledBack(PlanList.rollbackOf(catalogue, PLAN), seen, false));
      var again = PlanList.rolledBack(PlanList.rollbackOf(catalogue, PLAN), seen, true);
      assertEquals(sentence + " It can be applied again.", again);
      edt(() -> {
        // Apply would open, as the row and the summary say: the picture shows them together.
        pane.onApply(id -> {});
        pane.setActionAvailability(null, null);
        pane.records.applicable(id -> true);
        return null;
      });
      edt(() ->
              pane.showPlan(
                  PLAN,
                  inspected(cells.toArray(PlanCells.Cell[]::new)),
                  new PlanPane.Metadata(
                      "File modified", PlanPane.ApplyReceipt.ROLLED_BACK, "", again)))
          .get(5, TimeUnit.SECONDS);
      // 215 is the Plan pane of the reported window, where the row has least room.
      for (int width : new int[] {215, 320}) {
        capture(pane, width, 420, "plan-rolled-back-" + theme.id());
        edt(() -> {
          var owner = (JList<Object>) find(pane, "planRecords");
          var status = planChip(owner);
          assertEquals(
              owner.getWidth() < 250 ? PlanList.CAN_REAPPLY : PlanList.ROLLED_BACK_AGAIN,
              status.getText());
          assertChipWhole(owner, status);
          var name = planRowName(owner);
          assertTrue(name.endsWith(". " + again), name);
          var line = (JTextArea) find(pane, "selectedPlanRolledBack");
          assertEquals(again, line.getText());
          // On show with the counts, not under the collapsed Details.
          for (java.awt.Component c = line; c != pane; c = c.getParent())
            assertTrue(c.isVisible(), "the sentence is hidden by " + c);
          assertEquals("Rolled back", ((JLabel) find(pane, "selectedPlanState")).getText());
          assertTrue(((JButton) find(pane, "applyPlan")).isEnabled());
          return null;
        });
      }
      // Out of date takes priority: after an edit the row said "Rolled back" while the render
      // said the design changed.
      edt(() -> {
        pane.records.outOfDate(id ->
            id.equals(PLAN)
                ? new PlanList.Late(PlanList.OUT_OF_DATE, PlanOutOfDate.DESIGN.sentence())
                : null);
        pane.updateMetadata(
            new PlanPane.Metadata(
                "File modified", PlanPane.ApplyReceipt.ROLLED_BACK, "", sentence));
        return null;
      });
      capture(pane, 320, 420, "plan-rolled-back-out-of-date-" + theme.id());
      edt(() -> {
        var owner = (JList<Object>) find(pane, "planRecords");
        assertEquals(PlanList.OUT_OF_DATE, planChip(owner).getText());
        var name = planRowName(owner);
        assertTrue(
            name.endsWith(", Out of date. " + PlanOutOfDate.DESIGN.sentence() + " " + sentence),
            name);
        assertEquals(sentence, ((JTextArea) find(pane, "selectedPlanRolledBack")).getText());
        return null;
      });

      // Applied again, the plan reads as applied and the sentence goes.
      var applied =
          new SiteArtifacts.Snapshot(
              List.of(new SiteArtifacts.Plan(PLAN, when, true, true)), catalogue.receipts());
      assertNull(PlanList.rollbackOf(applied, PLAN));
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static JLabel planChip(JList<Object> owner) {
    var row =
        (Container)
            owner
                .getCellRenderer()
                .getListCellRendererComponent(
                    owner, owner.getModel().getElementAt(0), 0, false, false);
    return (JLabel)
        ((java.awt.BorderLayout) row.getLayout()).getLayoutComponent(java.awt.BorderLayout.EAST);
  }

  private static String planRowName(JList<Object> owner) {
    return owner
        .getCellRenderer()
        .getListCellRendererComponent(owner, owner.getModel().getElementAt(0), 0, false, false)
        .getAccessibleContext()
        .getAccessibleName();
  }

  // The chip is wide enough for its words: a narrow pane shortens them rather than cutting them.
  private static void assertChipWhole(JList<Object> owner, JLabel chip) {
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
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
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
        pane.records.showRecords(catalogue, java.util.Map.of(), null, null);
        return null;
      });
      for (int width : new int[] {215, 320}) {
        capture(pane, width, 300, "plan-status-narrow-" + theme.id());
        edt(() -> {
          var owner = (JList<Object>) find(pane, "planRecords");
          var texts = new java.util.ArrayList<String>();
          for (int index = 0; index < owner.getModel().getSize(); index++) {
            var row =
                (Container)
                    owner
                        .getCellRenderer()
                        .getListCellRendererComponent(
                            owner, owner.getModel().getElementAt(index), index, false, false);
            var chip =
                (JLabel)
                    ((java.awt.BorderLayout) row.getLayout())
                        .getLayoutComponent(java.awt.BorderLayout.EAST);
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
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
  @SuppressWarnings("unchecked")
  void receiptRowsNameTheirKindInTheEnginesWords(Theme theme) throws Exception {
    var pane =
        edt(() -> {
          StudioTheme.install(theme);
          return new PlanPane(site, id -> fail("No plan selected"));
        });
    try {
      var when = Instant.parse("2026-12-09T02:51:00Z");
      var catalogue =
          new SiteArtifacts.Snapshot(
              List.of(new SiteArtifacts.Plan(PLAN, when, true, true)),
              List.of(
                  new SiteArtifacts.Receipt(
                      "r-000000000002", PLAN, "rollback", "done", "sandbox", when.plusSeconds(60)),
                  new SiteArtifacts.Receipt(
                      "r-000000000001", PLAN, "apply", "rolled_back", "sandbox", when)));
      edt(() -> {
        pane.records.showRecords(catalogue, java.util.Map.of(), PLAN, PLAN);
        return null;
      });
      // 215 is the Plan pane of the reported window, where the row has least room.
      for (int width : new int[] {215, 320}) {
        capture(pane, width, 380, "plan-receipt-kinds-" + theme.id());
        edt(() -> {
          var owner = (JList<Object>) find(pane, "planRecords");
          // The plan's own row says it was applied in words that fit the width it has.
          var planRow =
              (Container)
                  owner
                      .getCellRenderer()
                      .getListCellRendererComponent(
                          owner, owner.getModel().getElementAt(0), 0, false, false);
          var applied =
              (JLabel)
                  ((java.awt.BorderLayout) planRow.getLayout())
                      .getLayoutComponent(java.awt.BorderLayout.EAST);
          assertEquals(owner.getWidth() < 250 ? "Applied" : "Apply recorded", applied.getText());
          planRow.setSize(owner.getWidth(), owner.getFixedCellHeight());
          planRow.doLayout();
          assertTrue(
              applied.getWidth()
                  >= applied.getFontMetrics(applied.getFont()).stringWidth(applied.getText())
                      + applied.getInsets().left
                      + applied.getInsets().right,
              "at " + owner.getWidth() + " px the row cuts the plan's status short");
          assertTrue(
              planRow.getAccessibleContext().getAccessibleName().endsWith(", Apply recorded"));
          var shown = new java.util.ArrayList<String>();
          for (int index = 1; index <= 2; index++) {
            var row =
                (Container)
                    owner
                        .getCellRenderer()
                        .getListCellRendererComponent(
                            owner, owner.getModel().getElementAt(index), index, false, false);
            var detail =
                (JLabel)
                    ((java.awt.BorderLayout) row.getLayout())
                        .getLayoutComponent(java.awt.BorderLayout.EAST);
            row.setSize(owner.getWidth(), owner.getFixedCellHeight());
            row.doLayout();
            var kind = index == 1 ? "Roll back" : "Apply";
            assertEquals(kind + " · sandbox", detail.getText());
            // The kind is read whole however narrow the row: only the server is cut short.
            int needed =
                detail.getFontMetrics(detail.getFont()).stringWidth(kind) + detail.getInsets().left;
            assertTrue(
                detail.getWidth() >= needed,
                "at " + owner.getWidth() + " px the row cuts off " + kind);
            shown.add(row.getAccessibleContext().getAccessibleName());
          }
          assertTrue(shown.get(0).startsWith("Receipt r-000000000002, Roll back, "), shown.get(0));
          assertTrue(shown.get(0).endsWith(", sandbox"), shown.get(0));
          assertTrue(shown.get(1).startsWith("Receipt r-000000000001, Apply, "), shown.get(1));
          assertTrue(
              owner
                  .getToolTipText(
                      new java.awt.event.MouseEvent(
                          owner,
                          java.awt.event.MouseEvent.MOUSE_MOVED,
                          0,
                          0,
                          5,
                          owner.getCellBounds(1, 1).y + 2,
                          0,
                          false))
                  .endsWith(". Kind in the receipt: rollback"));
          return null;
        });
      }
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @SuppressWarnings("unchecked")
  private static String planRecordDescription(PlanPane pane) {
    var owner = (JList<Object>) find(pane, "planRecords");
    var row =
        owner
            .getCellRenderer()
            .getListCellRendererComponent(owner, owner.getModel().getElementAt(0), 0, true, false);
    return row.getAccessibleContext().getAccessibleName();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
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

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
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
        assertTrue(thumbnail.isEnabled());
        assertFalse(pane.renders().canRetrySavedRenders());
        return null;
      });
      capture(pane, 320, 360, "plan-pane-render-reopened-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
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
        assertTrue(headline.getText().startsWith("Studio couldn't open"));
        assertFalse(headline.getText().contains(image.reason()));
        openRenderDetails(pane, "renderDetails:" + rendered.filename(), image.reason());
        return null;
      });
      capture(pane, 320, 420, "plan-pane-render-invalid-image-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.EnumSource(Theme.class)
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
        owner.submitBatch(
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

  private static void capture(javax.swing.JComponent panel, int width, int height, String name)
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
