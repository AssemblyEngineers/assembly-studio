package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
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
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.ValueSource;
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
      SwingUtilities.invokeAndWait(() -> openInheritedSiteSetting(inspector));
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

  private static void openInheritedSiteSetting(ElementInspector inspector) {
    dock(inspector);
    var name = (JLabel) named(inspector, "inspectorElementName");
    var source = named(inspector, "inspectorElementSource");
    assertEquals("grade", name.getText());
    assertEquals(name.getPreferredSize().width, name.getWidth(), "Long facts never cut the name");
    assertTrue(source.getWidth() < source.getPreferredSize().width, "Facts shorten first");
    var elementField = (JTextField) named(inspector, "field-interval");
    assertEquals("6", elementField.getText());
    var valueSource = (ValueSource) named(inspector, "source-interval--1-null");
    assertEquals(ValueSource.Source.SITE, valueSource.source());

    var tabs = (JTabbedPane) named(inspector, "inspectorTabs");
    tabs.setSelectedIndex(1);
    layout(inspector);
    assertEquals("Site settings", tabs.getTitleAt(tabs.getSelectedIndex()));
    assertEquals("6", setting(inspector).getText());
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

  private enum FocusDelivery {
    BEFORE_REFRESH,
    AFTER_REFRESH
  }

  @ParameterizedTest
  @EnumSource(FocusDelivery.class)
  void selectingAnInheritedEntryWritesTheSiteValueAndSelectsTheNewField(
      FocusDelivery delivery, @TempDir Path site) throws Exception {
    var scenario = openOverride(site);
    try {
      scenario.chooseOverride();
      scenario.writeOverride();
      var requested = scenario.focus.requested.get(5, TimeUnit.SECONDS);
      if (delivery == FocusDelivery.BEFORE_REFRESH)
        SwingUtilities.invokeAndWait(scenario.focus::deliver);
      scenario.replaceWrittenField(requested);
      scenario.typeAsFocusArrives();
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @Test
  void aDeclinedFocusRequestRestoresTheFieldsNormalCaretPolicy(@TempDir Path site)
      throws Exception {
    Files.writeString(site.resolve(ELEMENT.path()), "earthwork grade {\n}\n");
    var scenario = edt(() -> new InheritedSettingScenario(site, false));
    try {
      scenario.chooseOverride();
      scenario.writeOverride();
      SwingUtilities.invokeAndWait(() -> {
        var field = scenario.interval();
        assertEquals("6", field.getSelectedText());
        assertFalse(field.isFocusOwner());
        assertNull(field.getClientProperty(FlatClientProperties.SELECT_ALL_ON_FOCUS_POLICY));
      });
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @Test
  void savingAnOverrideKeepsFocusWhereTheBuilderMovedIt(@TempDir Path site) throws Exception {
    var scenario = openOverride(site);
    var elsewhere = edt(() -> new JTextField("Other work"));
    try {
      scenario.chooseOverride();
      SwingUtilities.invokeAndWait(() -> scenario.focus.grant(elsewhere));
      scenario.writeOverride();
      SwingUtilities.invokeAndWait(() -> {
        scenario.focus.deliver();
        assertSame(elsewhere, scenario.focus.getFocusOwner());
        assertNull(scenario.interval().getSelectedText());
      });
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  @Test
  void switchingTabsSupersedesTheHandoffBeforeAwtMovesFocus(@TempDir Path site) throws Exception {
    var scenario = openOverride(site);
    try {
      scenario.chooseOverride();
      SwingUtilities.invokeAndWait(() -> {
        var tabs = (JTabbedPane) named(scenario.inspector, "inspectorTabs");
        tabs.setSelectedIndex(1);
        tabs.setSelectedIndex(0);
      });
      scenario.writeOverride();
      SwingUtilities.invokeAndWait(() -> assertFalse(scenario.focus.requested.isDone()));
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  private enum Navigation {
    STAYS_IN_FIELD,
    MOVES_AWAY
  }

  @ParameterizedTest
  @EnumSource(Navigation.class)
  void savingAnOverrideKeepsNewerInputInTheField(Navigation navigation, @TempDir Path site)
      throws Exception {
    var scenario = openOverride(site);
    var elsewhere = edt(JTextField::new);
    boolean movedAway = navigation == Navigation.MOVES_AWAY;
    try {
      scenario.chooseOverride();
      SwingUtilities.invokeAndWait(() -> scenario.focus.grant(scenario.interval()));
      SwingUtilities.invokeAndWait(() -> {
        var field = scenario.interval();
        field.setCaretPosition(0);
        scenario.focus.type('8');
        assertEquals("86", field.getText());
        if (movedAway) scenario.focus.grant(elsewhere);
      });
      scenario.writeOverride();
      SwingUtilities.invokeAndWait(scenario.focus::deliver);
      SwingUtilities.invokeAndWait(() -> {
        var field = scenario.interval();
        assertSame(movedAway ? elsewhere : field, scenario.focus.getFocusOwner());
        assertEquals("86", field.getText());
        assertEquals(1, field.getCaretPosition());
        assertNull(field.getSelectedText());
      });
      scenario.assertWritten();
    } finally {
      SwingUtilities.invokeAndWait(scenario::dispose);
    }
  }

  private static InheritedSettingScenario openOverride(Path site) throws Exception {
    Files.writeString(site.resolve(ELEMENT.path()), "earthwork grade {\n}\n");
    return edt(() -> new InheritedSettingScenario(site, true));
  }

  private record PendingWrite(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {}

  private static final class InheritedSettingScenario {
    private final Path site;
    private final Recording channel;
    private final CompletableFuture<PendingWrite> writer = new CompletableFuture<>();
    private final ElementInspector inspector;
    private final InspectorFocus focus;

    InheritedSettingScenario(Path site, boolean deliverFocus) {
      this.site = site;
      StudioTheme.install(Theme.DARK);
      channel = new Recording(site);
      inspector = inspector(channel, (edit, done) -> writer.complete(new PendingWrite(edit, done)));
      focus = new InspectorFocus(inspector);
      if (deliverFocus) inspector.focusRequest(focus::request);
    }

    JTextField interval() {
      return (JTextField) named(inspector, "field-interval");
    }

    void chooseOverride() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        dock(inspector);
        assertEquals("6", interval().getText());
        click(inspector, "addSetting");
        dock(inspector);
      });
      // The picker is focused on its own turn before the next input event chooses an entry.
      SwingUtilities.invokeAndWait(focus::deliver);
      SwingUtilities.invokeAndWait(() -> {
        var list = (JList<?>) named(inspector, "unsetSettings");
        var cell = list.getCellBounds(0, 0);
        clickAt(
            inspector,
            list,
            SwingUtilities.convertPoint(list, 16, cell.y + cell.height / 2, inspector));
      });
      writer.get(5, TimeUnit.SECONDS);
    }

    void writeOverride() throws Exception {
      var write = writer.get(5, TimeUnit.SECONDS);
      var outcome =
          new WorkspaceEditApplier(site, path -> Optional.empty()).applyPrinted(write.edit());
      assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome);
      SwingUtilities.invokeAndWait(() -> {
        channel.overrideWritten = true;
        inspector.refresh();
        write.done().accept(outcome);
      });
    }

    void replaceWrittenField(JComponent requested) throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        channel.newGroup = true;
        inspector.refresh();
      });
      // The completed members reply is already ahead of this turn in the AWT queue.
      SwingUtilities.invokeAndWait(() -> {
        assertNotSame(requested, interval());
        focus.grantIfMounted(requested);
        assertNull(requested.getClientProperty(FlatClientProperties.SELECT_ALL_ON_FOCUS_POLICY));
        dock(inspector);
      });
    }

    void typeAsFocusArrives() throws Exception {
      var firstKey =
          new FutureTask<Void>(
              () -> {
                var field = interval();
                assertEquals("6", field.getText());
                assertEquals("6", field.getSelectedText(), "Typing replaces the inherited value");
                assertNull(field.getClientProperty("JTextField.placeholderText"));
                assertSame(field, focus.getFocusOwner());
                focus.type('8');
                assertEquals("8", field.getText());
              },
              null);
      // The key is already queued when AWT grants focus. FlatLaf's deferred work, if any,
      // runs after it and before the next keystroke.
      SwingUtilities.invokeAndWait(() -> {
        SwingUtilities.invokeLater(focus::deliver);
        SwingUtilities.invokeLater(firstKey);
      });
      firstKey.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        focus.type('9');
        assertEquals("89", interval().getText());
      });
    }

    void assertWritten() throws Exception {
      assertEquals(
          "earthwork grade {\n  interval = 6\n}\n", Files.readString(site.resolve(ELEMENT.path())));
      assertEquals(1, channel.prints.size());
      assertEquals("interval", channel.prints.getFirst().get("member"));
      assertEquals(6L, channel.prints.getFirst().get("value"));
    }

    void dispose() {
      inspector.dispose();
      focus.close();
    }
  }

  /// A focus request and its AWT delivery are distinct turns, even without a native window.
  private static final class InspectorFocus extends DefaultKeyboardFocusManager {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();
    private final ElementInspector inspector;
    private final CompletableFuture<JComponent> requested = new CompletableFuture<>();
    private JComponent pending;
    private Component owner;

    InspectorFocus(ElementInspector inspector) {
      this.inspector = inspector;
      setCurrentKeyboardFocusManager(this);
    }

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    void request(JComponent target) {
      pending = target;
      if ("field-interval".equals(target.getName())) requested.complete(target);
    }

    void deliver() {
      var target = pending;
      pending = null;
      grantIfMounted(target);
    }

    void grantIfMounted(JComponent target) {
      if (target != null && SwingUtilities.isDescendingFrom(target, inspector)) grant(target);
    }

    void grant(Component next) {
      var old = owner;
      if (old == next) return;
      owner = null;
      if (old != null)
        redispatchEvent(old, new FocusEvent(old, FocusEvent.FOCUS_LOST, false, next));
      owner = next;
      if (next != null)
        redispatchEvent(next, new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, old));
    }

    void type(char key) {
      redispatchEvent(
          owner, new KeyEvent(owner, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, key));
    }

    void close() {
      grant(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }

  @Test
  void theNewShapeBecomesCurrentAndTheDockRevealsIt(@TempDir Path site) throws Exception {
    var scenario = edt(() -> new ShapeDockScenario(site));
    try {
      SwingUtilities.invokeAndWait(() -> {
        scenario.exercisePadActions();
        scenario.addAreaFromDock();
      });
      SwingUtilities.invokeAndWait(() -> dock(scenario.inspector));
      SwingUtilities.invokeAndWait(scenario::assertNewAreaCanBeRemoved);
    } finally {
      SwingUtilities.invokeAndWait(scenario.inspector::dispose);
    }
  }

  /// A drawing returns refreshed members after asking the dock to reveal the new shape.
  private static final class ShapeDockScenario implements ShapeDrawing {
    private static final ShapeId NEW_AREA = new ShapeId("areas", 11, "box");
    private final Recording channel;
    private final EarthworkFixture fixture = new EarthworkFixture(false);
    private final ElementShapes shapes = new ElementShapes();
    private final ElementInspector inspector;
    private LevelId picked;
    private ShapeId redrawn;
    private ShapeId focused;
    private ShapeId heightEdited;

    ShapeDockScenario(Path site) {
      StudioTheme.install(Theme.DARK);
      channel = new Recording(site);
      channel.members = fixture.reply();
      inspector =
          inspector(
              channel,
              (edit, done) ->
                  done.accept(new WorkspaceEditApplier.Refused("Keep the test design unchanged.")),
              this::focusShapeWithKeys);
      inspector.configureGripFocus(() -> null);
      inspector.presentationProvider(fixture);
      inspector.onMembers(reply -> {
        if (reply != null) shapes.rebuild(reply.members());
      });
      inspector.configureShapes(shapes, this);
    }

    private boolean focusShapeWithKeys(String id) {
      if (!id.equals("inspector.editWithKeys")) return false;
      focused = shapes.current().orElseThrow();
      return true;
    }

    void exercisePadActions() {
      dock(inspector);
      var pad = new ShapeId("pads", 0, "box");
      var level = new LevelId("pads", 0, "level");
      scrollTo(inspector, "field-pads-0-level");
      assertNull(
          ExtensionUiFixture.named(inspector, "shape-level-pads-0-level"),
          "A pad's level shows in its field, not again in the summary row");
      assertNull(picked);
      dock(inspector);
      assertNull(ExtensionUiFixture.named(inspector, "selection-level-pads-0-level"));
      var strip = (JComponent) named(inspector, "inspectorSelectionStrip");
      assertFalse(strip.isVisible());
      assertTrue(inspector.runAddressAction(pad, "inspector.pickLevel"));
      assertEquals(level, picked);
      dock(inspector);
      assertTrue(inspector.runAddressAction(pad, "inspector.redraw"));
      assertEquals(pad, redrawn);
      dock(inspector);
      assertTrue(inspector.runAddressAction(pad, "inspector.changeHeight"));
      assertEquals(pad, heightEdited);
      assertTrue(inspector.runAddressAction(pad, "inspector.editWithKeys"));
      assertEquals(pad, focused);
      scrollTo(inspector, "field-pads-0-level");
      dock(inspector);
      assertNotNull(named(inspector, "field-pads-0-level"));
    }

    void addAreaFromDock() {
      scrollTo(inspector, "add-areas");
      click(inspector, "add-areas");
    }

    void assertNewAreaCanBeRemoved() {
      var row = named(inspector, "shape-areas-11-box");
      var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, row);
      var bounds =
          SwingUtilities.convertRectangle(row, new Rectangle(row.getSize()), viewport.getView());
      assertTrue(
          viewport.getViewRect().contains(bounds), "The new shape has scrolled fully into view");
      assertTrue(row.isFocusable());
      assertEquals(Optional.of(NEW_AREA), shapes.current());
      click(inspector, "remove-areas-11");
      assertEquals("areas", channel.prints.getLast().get("member"));
      var value = assertInstanceOf(List.class, channel.prints.getLast().get("value"));
      assertEquals(11, value.size());
    }

    @Override
    public void add(String member) {
      assertEquals("areas", member);
      var areas = fixture.members.getFirst();
      var old = (MemberValue.RecordsValue) areas.written().orElseThrow().value();
      // The new area is beyond the visible rows, so merely selecting it cannot satisfy the test.
      var rows = new MemberValue.RecordsValue(Collections.nCopies(12, old.rows().getFirst()));
      fixture.members.set(
          0,
          new Member(
              areas.name(),
              areas.type(),
              areas.required(),
              areas.words(),
              areas.fields(),
              Optional.of(EarthworkFixture.written(rows))));
      channel.members = fixture.reply();
      inspector.revealShape(NEW_AREA);
      inspector.refresh();
    }

    @Override
    public void redraw(ShapeId id) {
      redrawn = id;
    }

    @Override
    public String pickReason(ShapeId id) {
      return null;
    }

    @Override
    public String addReason(String member) {
      return null;
    }

    @Override
    public void pickLevel(LevelId id) {
      picked = id;
    }

    @Override
    public String pickLevelReason(LevelId id) {
      return null;
    }

    @Override
    public void changeHeight(ShapeId id) {
      heightEdited = id;
    }

    @Override
    public String changeHeightReason(ShapeId id) {
      return null;
    }

    @Override
    public void addPoint(ShapeId id) {
      fail("Not a points list");
    }

    @Override
    public String addPointReason(ShapeId id) {
      return "Not a points list";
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

  private static void clickAt(ElementInspector root, Component part, Point p) {
    var hit = SwingUtilities.getDeepestComponentAt(root, p.x, p.y);
    assertEquals(part, hit, part.getName() + " is the visible control at this point");
    var local = SwingUtilities.convertPoint(root, p, hit);
    var events =
        hit instanceof JList<?>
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
    boolean newGroup;
    Object members =
        Json.parse(
            """
            {"compile":1,"snapshot":"%s","versions":{},"stale":false,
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
            case "ae/workspace/members" -> memberReply();
            case "ae/workspace/settings" -> settings(Files.exists(file));
            case "ae/workspace/print" -> {
              prints.add(params);
              if ("interval".equals(params.get("member"))) yield printOverride();
              yield print(params.get("value"), params.containsKey("members"));
            }
            default -> throw new AssertionError(method);
          });
    }

    private Map<String, Object> memberReply() {
      var reply = new LinkedHashMap<>(Json.object(overrideWritten ? writtenOverride() : members));
      if (newGroup) reply.put("groups", List.of(Map.of("id", "slopes", "label", "Slopes")));
      reply.put(
          "element",
          Map.of("name", ELEMENT.name(), "kind", ELEMENT.kind(), "component", ELEMENT.component()));
      return reply;
    }

    private static Object writtenOverride() {
      return Json.parse(
          """
          {"compile":1,"snapshot":"%s","versions":{},"stale":false,
           "members":[{"name":"interval","type":"INTEGER","presence":"optional","words":null,
             "fields":null,"value":6,"range":{"start":{"line":1,"character":13},
             "end":{"line":1,"character":14}},"label":"Bench interval","unit":"blocks",
             "inherits":"bench_every","inheritedValue":6}]}
          """
              .formatted(SNAPSHOT));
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
