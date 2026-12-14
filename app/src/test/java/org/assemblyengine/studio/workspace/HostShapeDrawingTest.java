package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CellRun;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostShapeDrawingTest {
  @TempDir Path site;

  @ParameterizedTest
  @ValueSource(
      strings = {
        "add",
        "redraw-top",
        "redraw-scene",
        "redraw-side",
        "height",
        "points-ridge",
        "points-hill",
        "level",
        "footprint",
        "footprint-default",
        "footprint-mouse",
        "footprint-typed",
        "footprint-redraw"
      })
  void cancelNeverPrintsAndKeepingPrintsOneWholeMemberWithOneUndo(String operation)
      throws Exception {
    boolean footprint = operation.startsWith("footprint");
    boolean footprintRedraw = operation.equals("footprint-redraw");
    boolean footprintLevel = footprint && !operation.equals("footprint");
    boolean chooseDefault = operation.equals("footprint-default");
    boolean chooseMouse = operation.equals("footprint-mouse");
    boolean chooseTyped = operation.equals("footprint-typed");
    boolean append = operation.equals("add") || footprint && !footprintRedraw;
    boolean level = operation.equals("level");
    boolean redraw = operation.startsWith("redraw") || footprintRedraw;
    boolean heightOnly = operation.equals("height");
    boolean appendPoints = operation.startsWith("points-");
    String pointShape = appendPoints ? operation.substring("points-".length()) : null;
    boolean closedPoints = "hill".equals(pointShape);
    var mode =
        switch (operation) {
          case "redraw-top",
              "footprint",
              "footprint-default",
              "footprint-mouse",
              "footprint-typed",
              "footprint-redraw" ->
              ViewMode.PLAN;
          case "redraw-side", "height" -> ViewMode.ELEVATION;
          default -> ViewMode.SCENE;
        };
    var file = site.resolve("valid.ae");
    String box = "{ min = [0,0,0] max = [2,3,4] }";
    String first =
        "{ box = " + box + " step = 4 width = 16.5 shape = contour slope = 1/3 face = west }";
    String second = "{ box = " + box + " step = 4 shape = axis }";
    String original =
        "# untouched comment\nterrace explicit { rows = ["
            + first
            + ", "
            + second
            + (appendPoints
                ? "] shape = " + pointShape + " points = [[2,4,4],[3,4,7],[7,4,8]] }\n"
                : "] }\n");
    long minZ = mode == ViewMode.ELEVATION ? 0 : mode == ViewMode.PLAN ? 2 : 3;
    long maxZ = mode == ViewMode.ELEVATION ? 4 : mode == ViewMode.PLAN ? 3 : 7;
    String redrawn = "{ min = [1,0," + minZ + "] max = [7,3," + maxZ + "] }";
    long newBottom = -1, newTop = mode == ViewMode.PLAN ? 6 : 4;
    String heightChanged =
        "{ min = [1," + newBottom + "," + minZ + "] max = [7," + newTop + "," + maxZ + "] }";
    String newBox =
        footprint ? "{ min = [0,-4,2] max = [7,8,4] }" : "{ min = [1,2,3] max = [7,8,9] }";
    String addedLevel = chooseMouse ? "2" : chooseTyped ? "6" : "3/2";
    String printed =
        append
            ? original.replace("] }\n", ", { box = " + newBox + " step = " + addedLevel + " }] }\n")
            : appendPoints
                ? original.replace(
                    "[7,4,8]]", closedPoints ? "[7,4,8],[4,4,6]]" : "[7,4,8],[4,4,6],[8,4,6]]")
                : original.replace(
                    second,
                    level
                        ? second.replace("step = 4", "step = 6")
                        : second.replace(
                            box,
                            redraw
                                ? redrawn
                                : heightOnly ? "{ min = [0,-1,0] max = [2,4,4] }" : newBox));
    Files.writeString(file, original);
    var prints = new ArrayList<Map<String, Object>>();
    var recorded =
        new RecordedServe(
            Path.of(System.getProperty("studio.root", "..")).resolve("fixtures/record-fields"));
    var channel =
        new ServeChannel() {
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            if (method.equals("ae/tool/list"))
              return CompletableFuture.completedFuture(Map.of("tools", List.of()));
            if (method.equals("ae/workspace/settings"))
              return CompletableFuture.completedFuture(
                  Map.of(
                      "compile",
                      1L,
                      "snapshot",
                      "0".repeat(64),
                      "stale",
                      false,
                      "versions",
                      Map.of(),
                      "groups",
                      List.of()));
            if (method.equals("ae/workspace/print")) {
              prints.add(params);
              var next = prints.size() == 1 ? printed : printed.replace(redrawn, heightChanged);
              var document = new LinkedHashMap<String, Object>();
              document.put("uri", file.toUri().toString());
              document.put("version", null);
              return CompletableFuture.completedFuture(
                  Map.of(
                      "compile",
                      1L,
                      "snapshot",
                      "0".repeat(64),
                      "stale",
                      false,
                      "versions",
                      Map.of(),
                      "text",
                      next,
                      "edit",
                      Map.of(
                          "documentChanges",
                          List.of(
                              Map.of(
                                  "textDocument",
                                  document,
                                  "edits",
                                  List.of(
                                      Map.of(
                                          "range",
                                          Map.of(
                                              "start",
                                              Map.of("line", 0L, "character", 0L),
                                              "end",
                                              Map.of("line", 2L, "character", 0L)),
                                          "newText",
                                          next)))))));
            }
            if (!method.equals("ae/workspace/members")) throw new AssertionError(method);
            var value = redraw && !prints.isEmpty() ? prints.getLast().get("value") : null;
            return recorded
                .request(method, params)
                .thenApply(reply ->
                    withStepLevel(
                        reply, value, pointShape, footprint, footprintLevel, chooseDefault));
          }

          public boolean notify(String method, Map<String, Object> params, Object key) {
            throw new AssertionError(method);
          }

          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return () -> {};
          }
        };
    var fallback = new UnavailableLanguageServer();
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "elements" ->
                          List.of(
                              new LanguageServer.Element(
                                  "explicit",
                                  "terrace",
                                  "fixture.records",
                                  "valid.ae",
                                  1,
                                  1,
                                  null));
                      default -> method.invoke(fallback, args);
                    });
    var panel = new ToolPanel[1];
    var inspector = new ElementInspector[1];
    var view = new View3dPane[1];
    var host = new HostShapeDrawing[1];
    var loaded = new CompletableFuture<Void>();
    var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var refreshed = new CompletableFuture<Void>();
    var heightApplied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var refusal = new AtomicReference<String>();
    var reported = new AtomicReference<String>();
    var actions = new SiteActions();
    var context =
        new ActionContext() {
          public void run(String id) {
            if (id.equals("inspector.changeHeight")) panel[0].changeRedrawnHeight();
            else if (id.startsWith("tools.")) panel[0].run(id);
          }

          public String commandLine(String id) {
            return null;
          }

          public void status(String message) {
            reported.set(message);
          }

          public String unavailableReason(String id) {
            return id.startsWith("tools.") ? panel[0].unavailableReason(id) : null;
          }
        };
    var shapes = new ElementShapes();
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        view[0] = new View3dPane(new TestScene(), ignored -> {});
        view[0].setSize(420, 280);
        view[0].moveTo(new Camera(4, 0, 5, Math.toRadians(145), Math.toRadians(30), 30));
        view[0].useSlices(
            new SliceSource() {
              public Optional<Extent> extent() {
                return Optional.of(new Extent(-2, -4, -2, 12, 8, 12));
              }

              public int nearest(Plane plane, int middle) {
                return 2;
              }

              public Slice slice(Plane plane, int at, int limit) {
                return new Slice(
                    List.of(
                        new CellRun(
                            chooseMouse ? 3 : 0,
                            2,
                            chooseMouse ? 5 : 2,
                            1,
                            CellRun.Kind.WRITE,
                            List.of("explicit"),
                            "minecraft:stone")),
                    false);
              }

              public void onChange(Runnable listener) {}
            });
        view[0].setMode(mode);
        panel[0] =
            new ToolPanel(
                language,
                channel,
                actions,
                context,
                view[0],
                path -> original,
                (edit, done) -> fail("No worker edit"));
        panel[0].layer().siteBounds(new Span(new Point(-2, -4, -2), new Point(12, 8, 12)));
        var selection = new ElementSelection();
        inspector[0] =
            new ElementInspector(
                language,
                new SchematicView(),
                selection,
                new WorkspaceClient(channel),
                (edit, done) ->
                    CompletableFuture.supplyAsync(() ->
                            new WorkspaceEditApplier(site, path -> Optional.empty()).apply(edit))
                        .thenAccept(outcome ->
                            SwingUtilities.invokeLater(() -> {
                              done.accept(outcome);
                              (prints.size() == 1 ? applied : heightApplied).complete(outcome);
                            })),
                ignored -> {});
        inspector[0].onMembers(selected -> {
          panel[0].select(selected);
          if (selected != null) {
            shapes.rebuild(
                selected.members(),
                (m, singular) ->
                    m.name().equals("points")
                        ? "Points"
                        : footprint ? (singular ? "Pad" : "Pads") : (singular ? "Row" : "Rows"),
                MemberPresentation.from(selected.members())::levelFields);
            loaded.complete(null);
            if (prints.size() == 1) refreshed.complete(null);
          }
        });
        host[0] =
            new HostShapeDrawing(
                panel[0], shapes, inspector[0], refusal::get, (member, row, field) -> null);
        selection.select("explicit");
      });
      loaded.get(5, TimeUnit.SECONDS);
      var id = new ElementShapes.ShapeId("rows", 1, "box");
      SwingUtilities.invokeAndWait(() -> {
        var drawing = host[0];
        var session = panel[0].session();
        refusal.set("Decide the open review first.");
        assertEquals(refusal.get(), drawing.pickReason(id));
        assertEquals(refusal.get(), drawing.addReason("rows"));
        refusal.set(null);
        var selected = panel[0].selection();
        panel[0].select(
            new ElementInspector.MemberSelection(selected.target(), selected.members(), true));
        assertNotNull(drawing.pickReason(id));
        panel[0].select(selected);
        for (int step = 0; step < 4; step++) {
          drawing.add("rows");
          if (step >= 1) session.addCell(new Point(1, 2, 3));
          if (step >= 2) session.addCell(new Point(7, 8, 9));
          if (step == 3) session.setHeight(8, true);
          assertNotNull(session.hostDraft());
          press(view[0], KeyEvent.VK_ESCAPE);
          assertNull(session.hostDraft(), "Escape cancels at box step " + step);
          assertTrue(prints.isEmpty());
        }
        drawing.redraw(id);
        session.addCell(new Point(1, 2, 3));
        press(view[0], KeyEvent.VK_BACK_SPACE);
        assertTrue(session.drawing().isEmpty());
        assertNotNull(session.hostDraft());
        press(view[0], KeyEvent.VK_ESCAPE);
      });
      SwingUtilities.invokeAndWait(() -> {
        var session = panel[0].session();
        if (level) {
          var height = new ElementShapes.LevelId("rows", 1, "step");
          assertNull(host[0].pickLevelReason(height));
          host[0].pickLevel(height);
          assertEquals("Pick step level", session.hostDraft().title());
          press(view[0], KeyEvent.VK_ESCAPE);
          assertNull(session.hostDraft());
          assertTrue(prints.isEmpty());
          host[0].pickLevel(height);
          panel[0].run("tools.draw");
          var field = find(view[0], JTextField.class, "Y in blocks");
          assertNotNull(find(view[0], JButton.class, "Set step level"));
          field.setText("6");
          field.postActionEvent();
          return;
        }
        if (heightOnly) {
          assertNull(host[0].changeHeightReason(id));
          host[0].changeHeight(id);
          assertEquals("Update Row 2", session.hostDraft().finishLabel());
          assertNotNull(session.backReason());
          press(canvas(view[0]), KeyEvent.VK_UP);
          press(canvas(view[0]), KeyEvent.VK_DOWN, InputEvent.SHIFT_DOWN_MASK);
          press(canvas(view[0]), KeyEvent.VK_ENTER);
          return;
        }
        if (appendPoints) {
          var points = new ElementShapes.ShapeId("points", -1, null);
          var preview = view[0];
          assertNull(host[0].addPointReason(points));
          if (closedPoints) {
            host[0].redraw(points);
            pick(preview, 4, 4, 6);
            assertNotNull(session.unavailableReason("commit"), "Redraw needs a new polygon.");
            press(canvas(preview), KeyEvent.VK_ESCAPE);
          }
          host[0].addPoint(points);
          assertEquals(closedPoints, shapes.currentShape().orElseThrow().closed());
          assertNotNull(session.unavailableReason("commit"));
          var prompt = findAfterLayout(preview, DrawingPrompt.class, null).getAccessibleContext();
          assertEquals("Point 4 · Add point after 7, 4, 8", prompt.getAccessibleName());
          pick(preview, 4, 4, 6);
          assertEquals("Point 5 · Add point (Points)", prompt.getAccessibleName());
          assertNull(session.unavailableReason("commit"), "One new point is enough to append.");
          assertAppendClosure(preview, closedPoints);
          pick(preview, 8, 4, 6);
          assertEquals("Point 6 · Add point (Points)", prompt.getAccessibleName());
          press(canvas(preview), KeyEvent.VK_BACK_SPACE);
          assertEquals("Point 5 · Add point (Points)", prompt.getAccessibleName());
          assertEquals(List.of(new Point(4, 4, 6)), session.drawing());
          press(canvas(preview), KeyEvent.VK_ESCAPE);
          assertTrue(prints.isEmpty());
          host[0].addPoint(points);
          pick(preview, 4, 4, 6);
          if (!closedPoints) pick(preview, 8, 4, 6);
          assertTrue(prints.isEmpty());
          press(canvas(preview), KeyEvent.VK_ENTER);
          return;
        }
        if (footprint && !footprintRedraw) {
          var preview = view[0];
          var component = canvas(preview);
          int stages = footprintLevel ? 3 : 2;
          String firstHeading = "Step 1 of " + stages + " · First corner · Add pad";
          String opposite = "Step 2 of " + stages + " · Opposite corner · Add pad";
          for (int attempt = 0; attempt < 2; attempt++) {
            host[0].add("rows");
            var prompt = findAfterLayout(preview, DrawingPrompt.class, null);
            assertEquals(firstHeading, prompt.getAccessibleContext().getAccessibleName());
            pick(preview, 7, 2, 4);
            assertEquals(opposite, prompt.getAccessibleContext().getAccessibleName());
            pick(preview, 0, 2, 2);
            assertFalse(session.heightStep());
            assertNull(find(preview, javax.swing.JPanel.class, "Box height"));
            if (footprintLevel) {
              assertEquals(
                  chooseDefault
                      ? "Step 3 of 3 · Pick pad level · Add pad · default 3/2"
                      : "Step 3 of 3 · Pick pad level · Add pad",
                  prompt.getAccessibleContext().getAccessibleName());
              if (chooseDefault) {
                assertTrue(
                    find(preview, JButton.class, "Add pad at level 3/2 (default)").isEnabled());
              } else {
                var finish = find(preview, JButton.class, "Add pad");
                assertFalse(finish.isEnabled(), "Second corner does not also pick a level");
                assertTrue(finish.getToolTipText().contains("No ground is loaded"));
                press(component, KeyEvent.VK_ENTER);
                assertTrue(prints.isEmpty());
              }
              if (chooseTyped) {
                press(component, KeyEvent.VK_TAB);
                var field = findAfterLayout(preview, JTextField.class, "Y in blocks");
                assertNotNull(field);
                assertNotNull(find(preview, JButton.class, "Set pad level"));
                field.setText("6");
                field.postActionEvent();
              } else if (chooseMouse) {
                pick(preview, 3, 2, 5);
                assertEquals(2, session.footprintY(), "The picked level is Y, not X or Z");
              }
              String finish =
                  "Add pad at level " + addedLevel + (chooseDefault ? " (default)" : "");
              assertTrue(find(preview, JButton.class, finish).isEnabled());
            } else {
              assertEquals(opposite, prompt.getAccessibleContext().getAccessibleName());
              assertTrue(find(preview, JButton.class, "Add pad").isEnabled());
            }
            assertTrue(prints.isEmpty(), "Drafting does not write");
            if (attempt == 0) {
              press(component, KeyEvent.VK_BACK_SPACE);
              assertEquals(opposite, prompt.getAccessibleContext().getAccessibleName());
              pick(preview, 0, 2, 2);
              if (chooseMouse || chooseTyped)
                assertFalse(
                    find(preview, JButton.class, "Add pad").isEnabled(),
                    "Back clears the picked level");
              press(component, KeyEvent.VK_ESCAPE);
              assertTrue(prints.isEmpty());
              assertNull(session.hostDraft());
            }
          }
          press(component, KeyEvent.VK_ENTER);
          return;
        }
        if (append) host[0].add("rows");
        else host[0].redraw(id);
        assertEquals(
            append ? "Add row" : footprintRedraw ? "Redraw (Pad 2)" : "Redraw (Row 2)",
            session.hostDraft().title());
        if (redraw) {
          if (footprintRedraw) {
            var prompt = findAfterLayout(view[0], DrawingPrompt.class, null);
            assertFalse(prompt.getAccessibleContext().getAccessibleDescription().contains("kept"));
          }
          pick(view[0], 1, 0, 3);
          assertEquals(1, session.drawing().size(), "First click reaches the drawing");
          press(canvas(view[0]), KeyEvent.VK_ENTER);
          assertTrue(prints.isEmpty(), "Return cannot finish with only one corner");
          assertNotNull(session.hostDraft());
          assertTrue(prints.isEmpty());
          pick(view[0], 7, mode == ViewMode.ELEVATION ? 3 : 0, mode == ViewMode.PLAN ? 2 : 7);
          assertEquals(2, session.drawing().size(), "Second click drafts the footprint");
          assertTrue(prints.isEmpty(), "Only the finish action prints");
          var finishTarget =
              operation.equals("redraw-side")
                  ? find(findAfterLayout(view[0], DrawingPrompt.class, null), JButton.class, null)
                  : canvas(view[0]);
          press(finishTarget, KeyEvent.VK_ENTER);
        } else {
          session.addCell(new Point(1, 2, 3));
          session.addCell(new Point(7, 8, 9));
          session.setHeight(8, true);
          session.commit();
        }
      });
      var outcome =
          assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(5, TimeUnit.SECONDS));
      assertEquals(1, prints.size());
      var request = prints.getFirst();
      if (appendPoints) {
        assertEquals("points", request.get("member"));
        var points =
            new ArrayList<>(
                List.of(
                    List.of(2L, 4L, 4L),
                    List.of(3L, 4L, 7L),
                    List.of(7L, 4L, 8L),
                    List.of(4L, 4L, 6L)));
        if (!closedPoints) points.add(List.of(8L, 4L, 6L));
        assertEquals(points, request.get("value"));
        assertEquals(printed, Files.readString(file));
        assertTrue(outcome.undo().isEmpty());
        assertEquals(original, Files.readString(file));
        return;
      }
      assertEquals("rows", request.get("member"));
      assertEquals("0".repeat(64), request.get("snapshot"));
      var rows = Json.array(request.get("value"));
      var old = Map.of("min", List.of(0L, 0L, 0L), "max", List.of(2L, 3L, 4L));
      var replacement =
          redraw
              ? Map.of("min", List.of(1L, 0L, minZ), "max", List.of(7L, 3L, maxZ))
              : heightOnly
                  ? Map.of("min", List.of(0L, -1L, 0L), "max", List.of(2L, 4L, 4L))
                  : footprint
                      // The new box takes the Y extent of the box already in the list, not the
                      // site's -4 to 8.
                      ? Map.of("min", List.of(0L, 0L, 2L), "max", List.of(7L, 3L, 4L))
                      : Map.of("min", List.of(1L, 2L, 3L), "max", List.of(7L, 8L, 9L));
      assertEquals(
          Map.of(
              "box", old, "step", "4", "width", "16.5", "shape", "contour", "slope", "1/3", "face",
              "west"),
          rows.getFirst());
      assertEquals(append ? 3 : 2, rows.size());
      assertEquals(
          Map.of(
              "box",
              append || level ? old : replacement,
              "step",
              level ? "6" : "4",
              "shape",
              "axis"),
          rows.get(1));
      if (append) assertEquals(Map.of("box", replacement, "step", addedLevel), rows.getLast());
      assertEquals(printed, Files.readString(file));
      if (footprintLevel && append)
        assertEquals(
            "Pad 3 added at level "
                + addedLevel
                + ". "
                + org.assemblyengine.studio.actions.Actions.designUndoHint(),
            reported.get());
      if (footprintRedraw)
        SwingUtilities.invokeAndWait(() -> {
          assertFalse(panel[0].session().hasRedrawHeightOffer());
          assertNotNull(host[0].changeHeightReason(id));
        });
      if (redraw && !footprintRedraw) {
        SwingUtilities.invokeAndWait(inspector[0]::refresh);
        refreshed.get(5, TimeUnit.SECONDS);
        SwingUtilities.invokeAndWait(() -> {
          var preview = view[0];
          var component = canvas(preview);
          var session = panel[0].session();
          assertTrue(session.hasRedrawHeightOffer());
          layoutAll(preview);
          if (mode == ViewMode.PLAN) {
            var button = find(preview, JButton.class, "Change height");
            click(preview, button, button.getWidth() / 2, button.getHeight() / 2);
            layoutAll(preview);
            var inset = find(preview, javax.swing.JPanel.class, "Box height");
            dragTopEdge(preview, inset);
            assertEquals(5, session.drawing().getLast().y());
          } else {
            press(component, KeyEvent.VK_H);
          }
          press(component, KeyEvent.VK_UP);
          press(component, KeyEvent.VK_DOWN, InputEvent.SHIFT_DOWN_MASK);
          assertEquals(newTop, session.drawing().getLast().y());
          assertEquals(newBottom, session.drawing().getFirst().y());
          if (mode == ViewMode.PLAN) {
            layoutAll(preview);
            var status = find(preview, DrawingPrompt.class, null).getAccessibleContext();
            assertEquals("Change height (Row 2)", status.getAccessibleName());
            assertTrue(status.getAccessibleDescription().contains("Box top Y 6"));
            assertFalse(status.getAccessibleDescription().contains("Viewing layer"));
            var layer = find(preview, javax.swing.JSlider.class, "Layer Y");
            assertNotNull(layer);
            assertEquals(preview.sliceView().layerY(), layer.getValue());
            press(component, KeyEvent.VK_TAB);
            var heightField = find(preview, JTextField.class, "Y in blocks");
            assertNotNull(heightField);
            assertNotNull(find(preview, JButton.class, "Set height"));
            heightField.setText(Long.toString(newTop));
            heightField.postActionEvent();
            assertEquals(1, prints.size(), "Enter in the field does not finish the drawing");
          }
          press(component, KeyEvent.VK_ENTER);
        });
        var adjusted =
            assertInstanceOf(
                WorkspaceEditApplier.Applied.class, heightApplied.get(5, TimeUnit.SECONDS));
        assertEquals(2, prints.size());
        var row = Json.object(Json.array(prints.getLast().get("value")).get(1));
        assertEquals(
            Map.of("min", List.of(1L, newBottom, minZ), "max", List.of(7L, newTop, maxZ)),
            row.get("box"));
        assertEquals(printed.replace(redrawn, heightChanged), Files.readString(file));
        assertTrue(adjusted.undo().isEmpty());
        assertEquals(printed, Files.readString(file));
      }
      assertTrue(outcome.undo().isEmpty());
      assertEquals(original, Files.readString(file));
      assertTrue(outcome.redo().isEmpty());
      assertEquals(printed, Files.readString(file));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        inspector[0].dispose();
        panel[0].close();
        view[0].close();
        actions.close();
      });
    }
  }

  private static Object withStepLevel(
      Object response,
      Object updatedValue,
      String pointShape,
      boolean footprint,
      boolean footprintLevel,
      boolean chooseDefault) {
    var result = new LinkedHashMap<>(Json.object(response));
    var members =
        Json.array(result.get("members")).stream()
            .map(payload -> {
              var member = new LinkedHashMap<>(Json.object(payload));
              if ("rows".equals(member.get("name"))) {
                if (footprint) {
                  member.put("label", "Pads");
                  member.put("singular", "Pad");
                }
                var fields =
                    Json.array(member.get("fields")).stream()
                        .map(raw -> {
                          var field = new LinkedHashMap<>(Json.object(raw));
                          if (footprint && "box".equals(field.get("name")))
                            field.put("footprint", true);
                          if ("step".equals(field.get("name"))) {
                            if (!footprint || footprintLevel) {
                              field.put("coordinate", "y");
                              field.put("label", footprint ? "Pad level" : "Step level");
                            }
                            if (!footprint || !footprintLevel || chooseDefault) {
                              field.put("presence", "optional");
                              field.put("default", "3/2");
                            }
                          }
                          return field;
                        })
                        .toList();
                member.put("fields", fields);
                if (updatedValue != null) member.put("value", updatedValue);
              }
              return member;
            })
            .toList();
    var all = new ArrayList<Map<String, Object>>(members);
    if (pointShape != null) {
      var range =
          Map.of(
              "start", Map.of("line", 1L, "character", 15L),
              "end", Map.of("line", 1L, "character", 16L));
      var shape = new LinkedHashMap<String, Object>();
      shape.put("name", "shape");
      shape.put("type", "CHOICE");
      shape.put("presence", "required");
      shape.put("words", List.of("hill", "ridge"));
      shape.put("fields", null);
      shape.put("value", pointShape);
      shape.put("range", range);
      all.add(shape);
      var points = new LinkedHashMap<String, Object>();
      points.put("name", "points");
      points.put("type", "POSITIONS");
      points.put("presence", "required");
      points.put("words", null);
      points.put("fields", null);
      points.put("value", List.of(List.of(2L, 4L, 4L), List.of(3L, 4L, 7L), List.of(7L, 4L, 8L)));
      points.put("range", range);
      points.put("closedWhen", Map.of("member", "shape", "words", List.of("hill")));
      all.add(points);
    }
    result.put("members", all);
    return result;
  }

  private static Component canvas(View3dPane preview) {
    return preview.mode() == ViewMode.SCENE ? preview : preview.sliceView();
  }

  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  private static <T extends Component> T find(Container root, Class<T> type, String name) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (type.isInstance(child)
          && (name == null || name.equals(child.getAccessibleContext().getAccessibleName())))
        return type.cast(child);
      if (child instanceof Container container) {
        var nested = find(container, type, name);
        if (nested != null) return nested;
      }
    }
    return null;
  }

  private static <T extends Component> T findAfterLayout(
      Container root, Class<T> type, String name) {
    layoutAll(root);
    return find(root, type, name);
  }

  private static void pick(View3dPane preview, int x, int y, int z) {
    layoutAll(preview);
    var surface = canvas(preview);
    double[] pixel;
    DrawingPrompt prompt = find(preview, DrawingPrompt.class, null);
    if (surface == preview) {
      pixel = scenePixel(preview, x, y, z);
      if (prompt != null) {
        var overlay =
            SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), preview);
        if (overlay.contains(pixel[0], pixel[1])) {
          // The strip is docked to the bottom edge of the preview, so the free scene is above it.
          preview.pan(0, overlay.y - StudioTheme.px("space-4") - pixel[1]);
          pixel = scenePixel(preview, x, y, z);
        }
      }
    } else {
      var slice = preview.sliceView();
      pixel = slice.placementPixel(x, y, z);
      java.awt.Rectangle overlay = null;
      if (prompt != null) {
        overlay = SwingUtilities.convertRectangle(prompt.getParent(), prompt.getBounds(), surface);
        var drawing = slice.drawingBounds();
        if (overlay.contains(pixel[0], pixel[1]) || !drawing.contains(pixel[0], pixel[1])) {
          slice.panBy(0, clearY(drawing, overlay) - pixel[1]);
          pixel = slice.placementPixel(x, y, z);
        }
      }
      var at = SwingUtilities.convertPoint(surface, (int) pixel[0], (int) pixel[1], preview);
      if (SwingUtilities.getDeepestComponentAt(preview, at.x, at.y) != surface) {
        var drawing = slice.drawingBounds();
        double clearY = overlay == null ? drawing.getCenterY() : clearY(drawing, overlay);
        slice.panBy(0, clearY - pixel[1]);
        pixel = slice.placementPixel(x, y, z);
      }
    }
    click(preview, surface, (int) pixel[0], (int) pixel[1]);
  }

  private static double[] scenePixel(View3dPane preview, int x, int y, int z) {
    int width = preview.getWidth(), height = preview.getHeight();
    var matrix = preview.camera().viewProjection((double) width / height);
    double w = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
    return new double[] {
      ((matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12]) / w + 1) * width / 2,
      (1 - (matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13]) / w) * height / 2
    };
  }

  private static double clearY(java.awt.Rectangle drawing, java.awt.Rectangle overlay) {
    double top = drawing.getY();
    double bottom = drawing.getMaxY();
    double before = Math.max(0, Math.min(bottom, overlay.getY()) - top);
    double after = Math.max(0, bottom - Math.max(top, overlay.getMaxY()));
    if (before >= after && before > 0) return top + before / 2;
    if (after > 0) return bottom - after / 2;
    return (top + bottom) / 2;
  }

  private static void assertAppendClosure(View3dPane preview, boolean closed) {
    preview.setMode(ViewMode.PLAN);
    layoutAll(preview);
    var slice = preview.sliceView();
    // Halfway between the first existing point and the new point, away from their handles. The
    // slice paints no draft under the strip, so bring that spot into the drawing bounds first.
    var midpoint = slice.placementPixel(3, 4, 5);
    var drawing = slice.drawingBounds();
    if (!drawing.contains(midpoint[0], midpoint[1])) {
      slice.panBy(drawing.getCenterX() - midpoint[0], drawing.getCenterY() - midpoint[1]);
      midpoint = slice.placementPixel(3, 4, 5);
    }
    var image = new BufferedImage(slice.getWidth(), slice.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    slice.paint(graphics);
    graphics.dispose();
    int x = (int) Math.round(midpoint[0]), y = (int) Math.round(midpoint[1]);
    int ink = StudioTheme.color("cad-snap").getRGB();
    boolean closingEdge = false;
    for (int dy = -1; dy <= 1; dy++)
      for (int dx = -1; dx <= 1; dx++) closingEdge |= image.getRGB(x + dx, y + dy) == ink;
    preview.setMode(ViewMode.SCENE);
    assertEquals(
        closed, closingEdge, "Only a closed outline joins the draft back to the first point.");
  }

  private static void click(View3dPane root, Component surface, int x, int y) {
    var at = SwingUtilities.convertPoint(surface, x, y, root);
    var target = SwingUtilities.getDeepestComponentAt(root, at.x, at.y);
    assertNotNull(target);
    if (surface != root) assertSame(surface, target);
    var local = SwingUtilities.convertPoint(root, at, target);
    mouse(target, MouseEvent.MOUSE_PRESSED, local.x, local.y, MouseEvent.BUTTON1);
    mouse(target, MouseEvent.MOUSE_RELEASED, local.x, local.y, MouseEvent.BUTTON1);
    mouse(target, MouseEvent.MOUSE_CLICKED, local.x, local.y, MouseEvent.BUTTON1);
  }

  private static void dragTopEdge(View3dPane root, Component inset) {
    assertNotNull(inset);
    var image = new BufferedImage(inset.getWidth(), inset.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    inset.paint(graphics);
    graphics.dispose();
    int grip = StudioTheme.color("cad-snap").getRGB();
    int x = 0, y = 0;
    search:
    for (; y < image.getHeight(); y++) {
      for (x = 1; x < image.getWidth() - 1; x++) {
        if (image.getRGB(x - 1, y) == grip
            && image.getRGB(x, y) == grip
            && image.getRGB(x + 1, y) == grip) break search;
      }
    }
    assertTrue(y < image.getHeight(), "The top edge is visible in the laid-out inset");
    var at = SwingUtilities.convertPoint(inset, x, y, root);
    var target = SwingUtilities.getDeepestComponentAt(root, at.x, at.y);
    assertSame(inset, target);
    int after = y - 2 * StudioTheme.px("space-4");
    mouse(target, MouseEvent.MOUSE_PRESSED, x, y, MouseEvent.BUTTON1);
    mouse(target, MouseEvent.MOUSE_DRAGGED, x, after, MouseEvent.NOBUTTON);
    mouse(target, MouseEvent.MOUSE_RELEASED, x, after, MouseEvent.BUTTON1);
  }

  private static void mouse(Component target, int id, int x, int y, int button) {
    int modifiers =
        id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_DRAGGED
            ? InputEvent.BUTTON1_DOWN_MASK
            : 0;
    target.dispatchEvent(new MouseEvent(target, id, 0, modifiers, x, y, 1, false, button));
  }

  private static void press(Component target, int code) {
    press(target, code, 0);
  }

  private static void press(Component target, int code, int modifiers) {
    var keyboard = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager();
    keyboard.redispatchEvent(
        target,
        new KeyEvent(target, KeyEvent.KEY_PRESSED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED));
    keyboard.redispatchEvent(
        target,
        new KeyEvent(target, KeyEvent.KEY_RELEASED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED));
  }
}
