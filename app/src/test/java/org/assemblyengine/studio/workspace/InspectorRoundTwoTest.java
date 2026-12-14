package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.forms.EarthworkFixture;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class InspectorRoundTwoTest {
  private static final String SNAPSHOT = "f".repeat(64);
  private static final LanguageServer.Element ELEMENT =
      new LanguageServer.Element(
          "grade",
          "a_very_long_earthwork_kind_for_this_dock",
          "earthworks",
          "a_long_source_filename_for_the_earthworks_fixture.ae",
          0,
          2,
          null);

  @ParameterizedTest
  @EnumSource(Theme.class)
  void inheritedSettingOpensItsDefaultAndAnEditCreatesTheBlock(Theme theme, @TempDir Path site)
      throws Exception {
    var channel = new Recording(site);
    var outcomes = new LinkedBlockingQueue<WorkspaceEditApplier.Outcome>();
    var inspector =
        edt(() -> {
          StudioTheme.install(theme);
          var panel =
              inspector(
                  channel,
                  (edit, done) ->
                      CompletableFuture.supplyAsync(() ->
                              new WorkspaceEditApplier(site, file -> Optional.empty()).apply(edit))
                          .thenAccept(outcome ->
                              SwingUtilities.invokeLater(() -> {
                                done.accept(outcome);
                                outcomes.add(outcome);
                              })));
          return panel;
        });
    try {
      SwingUtilities.invokeAndWait(() -> {
        dock(inspector);
        var name = (JLabel) named(inspector, "inspectorElementName");
        var source = named(inspector, "inspectorElementSource");
        assertEquals("grade", name.getText());
        assertEquals(
            name.getPreferredSize().width, name.getWidth(), "Long facts never cut the name");
        assertTrue(source.getWidth() < source.getPreferredSize().width, "Facts shorten first");
        var elementField = (JTextField) named(inspector, "field-interval");
        assertEquals("6", elementField.getText());
        var valueSource =
            (org.assemblyengine.studio.ui.kit.ValueSource)
                named(inspector, "source-interval--1-null");
        assertEquals(
            org.assemblyengine.studio.ui.kit.ValueSource.Source.SITE, valueSource.source());
        var tabs = (JTabbedPane) named(inspector, "inspectorTabs");
        tabs.setSelectedIndex(1);
        layout(inspector);
        assertEquals("Site settings", tabs.getTitleAt(tabs.getSelectedIndex()));
        assertEquals("6", setting(inspector).getText());
      });
      capture(inspector, theme, "defaults");
      SwingUtilities.invokeAndWait(() -> {
        var field = setting(inspector);
        field.setText("12");
        field.postActionEvent();
      });
      assertInstanceOf(WorkspaceEditApplier.Applied.class, outcomes.poll(5, TimeUnit.SECONDS));
      assertEquals(
          "settings earthworks {\n  bench_every = 12\n}\n", Files.readString(channel.file));
      assertEquals(Map.of("group", "earthworks"), channel.prints.getFirst().get("target"));
      assertEquals("bench_every", channel.prints.getFirst().get("member"));
      assertEquals(12L, channel.prints.getFirst().get("value"));
      SwingUtilities.invokeAndWait(inspector::refresh);
      capture(inspector, theme, "written");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("12", setting(inspector).getText());
        channel.presentation = false;
        inspector.refresh();
      });
      capture(inspector, theme, "fallback");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Bench every", setting(inspector).getAccessibleContext().getAccessibleName());
        channel.presentation = true;
        inspector.refresh();
      });
      SwingUtilities.invokeAndWait(() -> {
        dock(inspector);
        click(inspector, "remove-bench_every--1");
      });
      assertInstanceOf(WorkspaceEditApplier.Applied.class, outcomes.poll(5, TimeUnit.SECONDS));
      assertNull(channel.prints.getLast().get("value"));
      assertEquals("settings earthworks {\n}\n", Files.readString(channel.file));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            "6", setting(inspector).getText(), "Removing the override shows its inherited value.");
        assertNull(ExtensionUiFixture.named(inspector, "remove-bench_every--1"));
      });
    } finally {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }
  }

  @Test
  void requiredSiteSettingsAreStagedAndWrittenAsOneUndoableBlock(@TempDir Path site)
      throws Exception {
    var channel = new Recording(site);
    channel.requiresSetup = true;
    var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var inspector =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return inspector(
              channel,
              (edit, done) ->
                  CompletableFuture.supplyAsync(() ->
                          new WorkspaceEditApplier(site, file -> Optional.empty()).apply(edit))
                      .thenAccept(outcome ->
                          SwingUtilities.invokeLater(() -> {
                            done.accept(outcome);
                            applied.complete(outcome);
                          })));
        });
    try {
      SwingUtilities.invokeAndWait(() -> {
        var tabs = (JTabbedPane) named(inspector, "inspectorTabs");
        tabs.setSelectedIndex(1);
        dock(inspector);
        var existing = assertInstanceOf(JTextField.class, named(inspector, "field-bench_every"));
        assertFalse(existing.isEnabled());
        click(inspector, "addSiteSetting");
        dock(inspector);
        var first = (JTextField) named(inspector, "field-north_height");
        var second = (JTextField) named(inspector, "field-south_grade");
        var save = (JButton) named(inspector, "saveRequiredSiteSettings");
        assertEquals("", first.getText());
        assertEquals("", second.getText());
        assertFalse(save.isEnabled());
        first.setText("64");
        assertFalse(save.isEnabled());
        second.setText("not a grade");
        assertFalse(save.isEnabled());
        assertTrue(channel.prints.isEmpty());
        second.setText("3/2");
        assertTrue(save.isEnabled());
        assertTrue(channel.prints.isEmpty());
      });
      ReviewScreenshotTest.shoot(
          "inspector-site-required-420", Theme.DARK, inspector, new Dimension(420, 280));
      SwingUtilities.invokeAndWait(() -> {
        scrollTo(inspector, "saveRequiredSiteSettings");
        click(inspector, "saveRequiredSiteSettings");
      });
      var edit =
          assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(5, TimeUnit.SECONDS));
      assertEquals(1, channel.prints.size());
      assertEquals(
          Map.of(
              "target", Map.of("group", "earthworks"),
              "members", Map.of("north_height", 64L, "south_grade", "3/2"),
              "snapshot", SNAPSHOT),
          channel.prints.getFirst());
      assertEquals(Recording.REQUIRED_TEXT, Files.readString(channel.file));
      assertTrue(edit.undo().isEmpty());
      assertFalse(Files.exists(channel.file));
    } finally {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }
  }

  @Test
  void selectingAnInheritedEntryWritesTheSiteValueAndSelectsTheNewField(@TempDir Path site)
      throws Exception {
    var design = site.resolve(ELEMENT.path());
    Files.writeString(design, "earthwork grade {\n}\n");
    var channel = new Recording(site);
    var mounted = new AtomicReference<ElementInspector>();
    var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var inspector =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return inspector(
              channel,
              (edit, done) -> {
                var outcome = new WorkspaceEditApplier(site, path -> Optional.empty()).apply(edit);
                mounted.get().refresh();
                done.accept(outcome);
                applied.complete(outcome);
              });
        });
    mounted.set(inspector);
    try {
      SwingUtilities.invokeAndWait(() -> {
        dock(inspector);
        assertEquals("6", ((JTextField) named(inspector, "field-interval")).getText());
        click(inspector, "addSetting");
        dock(inspector);
        var list = (javax.swing.JList<?>) named(inspector, "unsetSettings");
        var cell = list.getCellBounds(0, 0);
        clickAt(
            inspector,
            list,
            SwingUtilities.convertPoint(list, 16, cell.y + cell.height / 2, inspector));
      });
      assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> dock(inspector));
      SwingUtilities.invokeAndWait(() -> {
        var field = (JTextField) named(inspector, "field-interval");
        assertEquals("6", field.getText());
        assertEquals("6", field.getSelectedText(), "Typing replaces the inherited value");
        assertNull(field.getClientProperty("JTextField.placeholderText"));
      });
      assertEquals("earthwork grade {\n  interval = 6\n}\n", Files.readString(design));
      assertEquals("interval", channel.prints.getFirst().get("member"));
      assertEquals(6L, channel.prints.getFirst().get("value"));
    } finally {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }
  }

  @Test
  void theNewShapeBecomesCurrentAndTheDockRevealsIt(@TempDir Path site) throws Exception {
    var channel = new Recording(site);
    var fixture = new EarthworkFixture(false);
    channel.members = fixture.reply();
    var shapes = new ElementShapes();
    var newShape = new ShapeId("areas", 11, "box");
    var picked = new AtomicReference<LevelId>();
    var redrawn = new AtomicReference<ShapeId>();
    var focused = new AtomicReference<ShapeId>();
    var heightEdited = new AtomicReference<ShapeId>();
    var inspector =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var panel =
              inspector(
                  channel,
                  (edit, done) ->
                      done.accept(
                          new WorkspaceEditApplier.Refused("Keep the test design unchanged.")),
                  id -> {
                    if (id.equals("inspector.editWithKeys")) {
                      focused.set(shapes.current().orElseThrow());
                      return true;
                    }
                    return false;
                  });
          panel.configureGripFocus(() -> null);
          panel.presentationProvider(fixture);
          panel.onMembers(reply -> {
            if (reply != null) shapes.rebuild(reply.members());
          });
          panel.configureShapes(
              shapes,
              new ShapeDrawing() {
                public void add(String member) {
                  assertEquals("areas", member);
                  var areas = fixture.members.getFirst();
                  var old = (MemberValue.RecordsValue) areas.written().orElseThrow().value();
                  fixture.members.set(
                      0,
                      new Member(
                          areas.name(),
                          areas.type(),
                          areas.required(),
                          areas.words(),
                          areas.fields(),
                          Optional.of(
                              EarthworkFixture.written(
                                  new MemberValue.RecordsValue(
                                      java.util.Collections.nCopies(12, old.rows().getFirst()))))));
                  channel.members = fixture.reply();
                  panel.revealShape(newShape);
                  panel.refresh();
                }

                public void redraw(ShapeId id) {
                  redrawn.set(id);
                }

                public String pickReason(ShapeId id) {
                  return null;
                }

                public String addReason(String member) {
                  return null;
                }

                public void pickLevel(LevelId id) {
                  picked.set(id);
                }

                public String pickLevelReason(LevelId id) {
                  return null;
                }

                public void changeHeight(ShapeId id) {
                  heightEdited.set(id);
                }

                public String changeHeightReason(ShapeId id) {
                  return null;
                }

                public void addPoint(ShapeId id) {
                  fail("Not a points list");
                }

                public String addPointReason(ShapeId id) {
                  return "Not a points list";
                }
              });
          return panel;
        });
    try {
      SwingUtilities.invokeAndWait(() -> {
        dock(inspector);
        var pad = new ShapeId("pads", 0, "box");
        var level = new LevelId("pads", 0, "level");
        scrollTo(inspector, "field-pads-0-level");
        assertNull(
            ExtensionUiFixture.named(inspector, "shape-level-pads-0-level"),
            "A pad's level shows in its field, not again in the summary row");
        assertNull(picked.get());
        dock(inspector);
        assertNull(ExtensionUiFixture.named(inspector, "selection-level-pads-0-level"));
        var strip = (javax.swing.JComponent) named(inspector, "inspectorSelectionStrip");
        assertFalse(strip.isVisible());
        assertTrue(inspector.runAddressAction(pad, "inspector.pickLevel"));
        assertEquals(level, picked.get());
        dock(inspector);
        assertTrue(inspector.runAddressAction(pad, "inspector.redraw"));
        assertEquals(pad, redrawn.get());
        dock(inspector);
        assertTrue(inspector.runAddressAction(pad, "inspector.changeHeight"));
        assertEquals(pad, heightEdited.get());
        assertTrue(inspector.runAddressAction(pad, "inspector.editWithKeys"));
        assertEquals(pad, focused.getAndSet(null));
        scrollTo(inspector, "field-pads-0-level");
        dock(inspector);
        assertNotNull(named(inspector, "field-pads-0-level"));
        scrollTo(inspector, "add-areas");
        click(inspector, "add-areas");
      });
      SwingUtilities.invokeAndWait(() -> dock(inspector));
      SwingUtilities.invokeAndWait(() -> {
        var row = named(inspector, "shape-areas-11-box");
        var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, row);
        var bounds =
            SwingUtilities.convertRectangle(row, new Rectangle(row.getSize()), viewport.getView());
        assertTrue(
            viewport.getViewRect().contains(bounds), "The new shape has scrolled fully into view");
        assertTrue(row.isFocusable());
        assertEquals(Optional.of(newShape), shapes.current());
        click(inspector, "remove-areas-11");
        assertEquals("areas", channel.prints.getLast().get("member"));
        var value = assertInstanceOf(List.class, channel.prints.getLast().get("value"));
        assertEquals(11, value.size());
      });
    } finally {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }
  }

  @FunctionalInterface
  private interface Apply {
    void apply(
        org.assemblyengine.studio.serve.WorkspaceEdit edit,
        Consumer<WorkspaceEditApplier.Outcome> done);
  }

  private static ElementInspector inspector(Recording channel, Apply apply) {
    return inspector(channel, apply, id -> false);
  }

  private static ElementInspector inspector(
      Recording channel, Apply apply, java.util.function.Predicate<String> handleAction) {
    var fallback = new UnavailableLanguageServer();
    var lsp =
        (LanguageServer)
            java.lang.reflect.Proxy.newProxyInstance(
                InspectorRoundTwoTest.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "elements" -> List.of(ELEMENT);
                      default -> method.invoke(fallback, args);
                    });
    var selected = new ElementSelection();
    var reference = new AtomicReference<ElementInspector>();
    var panel =
        new ElementInspector(
            lsp,
            new SchematicView(),
            selected,
            new WorkspaceClient(channel),
            apply::apply,
            id -> {
              if (!handleAction.test(id)) reference.get().runFormAction(id);
            });
    reference.set(panel);
    selected.select(ELEMENT.name());
    panel.hideTitle();
    return panel;
  }

  private static JTextField setting(ElementInspector inspector) {
    return (JTextField) named(inspector, "field-bench_every");
  }

  private static <T> T edt(java.util.function.Supplier<T> work) throws Exception {
    return ExtensionUiFixture.edt(work::get);
  }

  private static Component named(ElementInspector inspector, String name) {
    var part = ExtensionUiFixture.named(inspector, name);
    assertNotNull(part, name);
    return part;
  }

  private static void dock(ElementInspector inspector) {
    inspector.setSize(420, 280);
    layout(inspector);
    layout(inspector);
  }

  private static void layout(Container parent) {
    parent.invalidate();
    parent.doLayout();
    for (var child : parent.getComponents()) {
      if (child instanceof Container container) layout(container);
    }
  }

  private static void scrollTo(ElementInspector root, String name) {
    var part = (javax.swing.JComponent) named(root, name);
    part.scrollRectToVisible(new Rectangle(part.getSize()));
    layout(root);
  }

  private static void click(ElementInspector root, String name) {
    var part = named(root, name);
    var p = SwingUtilities.convertPoint(part, part.getWidth() / 2, part.getHeight() / 2, root);
    clickAt(root, part, p);
  }

  private static void clickAt(ElementInspector root, Component part, java.awt.Point p) {
    var hit = SwingUtilities.getDeepestComponentAt(root, p.x, p.y);
    assertEquals(part, hit, part.getName() + " is the visible control at this point");
    var local = SwingUtilities.convertPoint(root, p, hit);
    var events =
        hit instanceof javax.swing.JList<?>
            // The headless toolkit cannot run BasicListUI's native modifier lookup on press.
            ? List.of(MouseEvent.MOUSE_CLICKED)
            : List.of(
                MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED);
    for (int type : events) {
      hit.dispatchEvent(
          new MouseEvent(
              hit,
              type,
              0,
              type == MouseEvent.MOUSE_PRESSED ? MouseEvent.BUTTON1_DOWN_MASK : 0,
              local.x,
              local.y,
              1,
              false,
              MouseEvent.BUTTON1));
    }
  }

  private static void capture(ElementInspector inspector, Theme theme, String state)
      throws Exception {
    for (var size : List.of(new Dimension(420, 280), new Dimension(1540, 820))) {
      ReviewScreenshotTest.shoot(
          "inspector-site-" + state + "-" + size.width, theme, inspector, size);
    }
  }

  private static final class Recording implements ServeChannel {
    static final String REQUIRED_TEXT =
        "settings earthworks {\n  north_height = 64\n  south_grade = 1.5\n}\n";
    final Path file;
    final List<Map<String, Object>> prints = new ArrayList<>();
    boolean presentation = true;
    boolean requiresSetup;
    boolean overrideWritten;
    Object members =
        Json.parse(
            """
            {"compile":1,"snapshot":"%s","versions":{},"stale":false,
             "element":{"name":"grade","kind":"earthwork","component":"earthworks"},
             "members":[{"name":"interval","type":"INTEGER","presence":"optional","words":null,
               "fields":null,"value":null,"range":null,"label":"Bench interval","unit":"blocks",
               "inherits":"bench_every","inheritedValue":6}]}
            """
                .formatted(SNAPSHOT));

    Recording(Path site) {
      file = site.resolve("settings.ae");
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return CompletableFuture.completedFuture(
          switch (method) {
            case "ae/workspace/members" -> {
              if (!overrideWritten) yield members;
              yield Json.parse(
                  """
                  {"compile":1,"snapshot":"%s","versions":{},"stale":false,
                   "element":{"name":"grade","kind":"earthwork","component":"earthworks"},
                   "members":[{"name":"interval","type":"INTEGER","presence":"optional","words":null,
                     "fields":null,"value":6,"range":{"start":{"line":1,"character":13},
                     "end":{"line":1,"character":14}},"label":"Bench interval","unit":"blocks",
                     "inherits":"bench_every","inheritedValue":6}]}
                  """
                      .formatted(SNAPSHOT));
            }
            case "ae/workspace/settings" -> settings(Files.exists(file));
            case "ae/workspace/print" -> {
              prints.add(params);
              if ("interval".equals(params.get("member"))) {
                overrideWritten = true;
                yield printOverride();
              }
              yield print(params.get("value"), params.containsKey("members"));
            }
            default -> throw new AssertionError(method);
          });
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }

    private Object settings(boolean written) {
      if (requiresSetup) {
        return Json.parse(
            """
            {"compile":1,"snapshot":"%s","versions":{},"stale":false,
             "groups":[{"group":"earthworks","component":"earthworks","block":null,"members":[
               {"name":"north_height","type":"INTEGER","presence":"required","words":null,
                "fields":null,"value":null,"range":null,"effectiveValue":null,"valueSource":"unset",
                "label":"North height","description":"Height for the north edge.","unit":"blocks"},
               {"name":"south_grade","type":"NUMBER","presence":"required","words":null,
                "fields":null,"value":null,"range":null,"effectiveValue":null,"valueSource":"unset",
                "label":"South grade","description":"Rise for each block of run on the south edge."},
               {"name":"bench_every","type":"INTEGER","presence":"optional","words":null,
                "fields":null,"value":null,"range":null,"default":6,"effectiveValue":6,"valueSource":"default",
                "label":"Bench interval","unit":"blocks"}]}]}
            """
                .formatted(SNAPSHOT));
      }
      String block =
          written
              ? """
              {"path":"settings.ae","range":{"start":{"line":0,"character":0},"end":{"line":3,"character":0}}}
              """
              : "null";
      String range =
          written
              ? """
              {"start":{"line":1,"character":16},"end":{"line":1,"character":18}}
              """
              : "null";
      String facts =
          presentation
              ? """
              ,"label":"Bench interval","description":"Height between benches on a slope.",
              "unit":"blocks","minimum":0,"default":6,"group":"slopes"
              """
              : "";
      String headings =
          presentation ? ",\"groups\":[{\"id\":\"slopes\",\"label\":\"Slopes\"}]" : "";
      return Json.parse(
          """
          {"compile":1,"snapshot":"%s","versions":{},"stale":false,
           "groups":[{"group":"earthworks","component":"earthworks","block":%s,
            "members":[{"name":"bench_every","type":"INTEGER","presence":"optional","words":null,
             "fields":null,"value":%s,"range":%s,"effectiveValue":%d,"valueSource":"%s"%s}]%s}]}
          """
              .formatted(
                  SNAPSHOT,
                  block,
                  written ? "12" : "null",
                  range,
                  written ? 12 : 6,
                  written ? "written" : "default",
                  facts,
                  headings));
    }

    private Object printOverride() {
      var uri = file.resolveSibling(ELEMENT.path()).toUri().toString();
      return Json.parse(
          """
          {"compile":1,"snapshot":"%s","versions":{},"stale":false,"text":"6",
           "edit":{"documentChanges":[{"textDocument":{"uri":"%s","version":null},
             "edits":[{"range":{"start":{"line":0,"character":0},"end":{"line":2,"character":0}},
               "newText":"earthwork grade {\\n  interval = 6\\n}\\n"}]}]}}
          """
              .formatted(SNAPSHOT, uri));
    }

    private Object print(Object value, boolean batch) {
      String uri = file.toUri().toString();
      var document = new LinkedHashMap<String, Object>();
      document.put("uri", uri);
      document.put("version", null);
      var origin = Map.of("line", 0L, "character", 0L);
      boolean creating = value != null || batch;
      var end = creating ? origin : Map.of("line", 3L, "character", 0L);
      var edit =
          Map.of(
              "textDocument",
              document,
              "edits",
              List.of(
                  Map.of(
                      "range",
                      Map.of("start", origin, "end", end),
                      "newText",
                      batch
                          ? REQUIRED_TEXT
                          : creating
                              ? "settings earthworks {\n  bench_every = 12\n}\n"
                              : "settings earthworks {\n}\n")));
      var result = new LinkedHashMap<String, Object>();
      result.put("compile", 1L);
      result.put("snapshot", SNAPSHOT);
      result.put("versions", Map.of());
      result.put("stale", false);
      result.put("text", value != null ? "12" : null);
      result.put(
          "edit",
          Map.of(
              "documentChanges",
              creating ? List.of(Map.of("kind", "create", "uri", uri), edit) : List.of(edit)));
      return result;
    }
  }
}
