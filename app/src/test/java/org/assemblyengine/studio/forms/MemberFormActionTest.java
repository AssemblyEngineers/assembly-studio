package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient.SettingValue;
import org.assemblyengine.studio.serve.WorkspaceClient.ValueSource;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

final class MemberFormActionTest {
  private static final String REMOVE_ROW = "inspector.removeRow";
  private static final String REMOVE_FIELD = "inspector.removeField";
  private static final String RESET_TO_SITE = "inspector.resetToSite";
  private static final String REDRAW = "inspector.redraw";
  private static final String EDIT_WITH_KEYS = "inspector.editWithKeys";
  private static final String ADD_ROW = "inspector.addRow";
  private static final String ADD_SHAPE = "inspector.addShape";
  private static final String PICK_LEVEL = "inspector.pickLevel";
  private static final ShapeId FIRST_ROW = new ShapeId("beds", 0, null);
  private static final ShapeId FIRST_DEPTH = new ShapeId("beds", 0, "depth");
  private static final Point ORIGIN = new Point(0, 0, 0);
  private static final MemberValue.BoxValue OUTLINE =
      new MemberValue.BoxValue(new Span(ORIGIN, ORIGIN));

  @Test
  void theCanvasPointAndItsParentUseTheSameRedrawTarget() throws Exception {
    onEdt(() -> {
      var path = new ShapeId("route", -1, null);
      var point = new ShapeId("route", 1, null);
      var route =
          new Member(
              path.member(),
              MemberType.POSITIONS,
              true,
              List.of(),
              List.of(),
              Optional.of(
                  EarthworkFixture.written(
                      new MemberValue.PositionsValue(List.of(ORIGIN, new Point(5, 9, 3))))));
      var members = List.of(route);
      var shapes = new ElementShapes();
      shapes.rebuild(members, ElementShapes::fallbackName);
      shapes.selectInCanvas(point);
      var drawing = new Drawing();
      var canSet = new AtomicBoolean(true);
      try (var fixture =
          new Forms(
              member -> presentation("Route", null, true),
              (member, remove) -> canSet.get() ? null : "Drawing is unavailable.")) {
        var form = fixture.install(members, shapes, drawing, null);
        assertNull(form.actionName(REDRAW));
        assertNull(drawing.checkedShape);
        assertFalse(form.canRunAction("inspector.changeHeight"));
        assertTrue(form.canRunAction(REDRAW));
        canSet.set(false);
        form.runAction(REDRAW);
        assertNull(drawing.redrawnShape);
        canSet.set(true);
        form.runAction(REDRAW);
        assertEquals(path, drawing.checkedShape);
        assertEquals(path, drawing.redrawnShape);
        assertTrue(form.runAddressAction(point, REDRAW));
        assertEquals(path, drawing.redrawnShape);
      }
    });
  }

  @Test
  void anAlreadySelectedLevelIsPickedAtTheAddressThatWasChecked() throws Exception {
    onEdt(() -> {
      var levelId = new LevelId("level", -1, null);
      var shapes = new ElementShapes();
      var members = List.of(level());
      shapes.rebuild(members, ElementShapes::fallbackName, LEVEL_PRESENTATION::levelFields);
      shapes.selectInCanvas(levelId.address());
      var drawing = new Drawing();
      try (var fixture = new Forms(LEVEL_PRESENTATION, MemberForm.EditAvailability.ALL)) {
        var form = fixture.install(members, shapes, drawing, null);
        assertTrue(form.canRunAction(PICK_LEVEL));
        form.runAction(PICK_LEVEL);
        assertEquals(levelId, drawing.checkedLevel);
        assertEquals(levelId, drawing.pickedLevel);
      }
    });
  }

  @Test
  void drawingAnAssociatedLevelRequiresTheLevelSettingsOwnEditPermission() throws Exception {
    onEdt(() -> {
      var drawing = new Drawing();
      MemberForm.EditAvailability edits =
          (member, remove) -> member.equals("level") ? "This level cannot be edited." : null;
      try (var fixture = new Forms(LEVEL_PRESENTATION, edits)) {
        var outline = new ShapeId("beds", 0, "outline");
        var form = fixture.install(List.of(beds(3, 5), level()), null, drawing, null);
        assertTrue(form.revealAddress(outline));
        assertTrue(form.canRunAction(REDRAW));
        assertFalse(form.canRunAction(PICK_LEVEL));
        form.runAction(PICK_LEVEL);
        assertNull(drawing.checkedLevel);
        assertNull(drawing.pickedLevel);
      }
    });
  }

  @Test
  void anAddressedGripRequestSelectsTheShapeAndHandsOffToTheWorkspace() throws Exception {
    onEdt(() -> {
      var members = List.of(beds(3, 5));
      var outline = new ShapeId("beds", 1, "outline");
      var shapes = new ElementShapes();
      shapes.rebuild(members, ElementShapes::fallbackName);
      var requested = new ArrayList<String>();
      var form =
          new MemberForm(
              members,
              List.of(),
              null,
              (name, value, current, done) -> fail(),
              action -> {
                assertEquals(outline, shapes.current().orElseThrow());
                requested.add(action);
              },
              MemberPresentation::fallback,
              shapes,
              new Drawing());
      try {
        form.onGripFocus(() -> null);
        assertFalse(form.canRunAction(EDIT_WITH_KEYS));
        assertTrue(form.runAddressAction(outline, EDIT_WITH_KEYS));
        assertEquals(List.of(EDIT_WITH_KEYS), requested);
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void aReplacementWithTheSameRowsKeepsTheSelectedOptionalField() throws Exception {
    onEdt(() -> {
      try (var fixture = new Forms()) {
        var original = fixture.install(List.of(beds(3, 5)));
        assertTrue(original.revealAddress(FIRST_DEPTH));
        assertTrue(original.canRunAction(REMOVE_FIELD));

        var replacement = fixture.install(List.of(beds(3, 5)));
        assertEquals("Remove", replacement.actionName(REMOVE_FIELD));
        replacement.runAction(REMOVE_FIELD);
        assertEquals(
            List.of(new MemberValue.RecordsValue(List.of(Map.of("outline", OUTLINE), bed(5)))),
            fixture.writes);
      }
    });
  }

  @Test
  void replacingTheRowsExpiresThePositionalCommandTarget() throws Exception {
    onEdt(() -> {
      try (var fixture = new Forms()) {
        var original = fixture.install(List.of(beds(3, 5)));
        assertTrue(original.revealAddress(FIRST_DEPTH));
        assertTrue(original.canRunAction(REMOVE_ROW));

        var replacement = fixture.install(List.of(beds(5, 3)));
        assertFalse(replacement.canRunAction(REMOVE_ROW));
        replacement.runAction(REMOVE_ROW);
        assertTrue(fixture.writes.isEmpty());
        assertTrue(replacement.runAddressAction(FIRST_ROW, REMOVE_ROW));
        assertEquals(List.of(new MemberValue.RecordsValue(List.of(bed(3)))), fixture.writes);
      }
    });
  }

  @Test
  void detachedRowControlsCannotDismissThePickerOrDispatchIntoAReplacement() throws Exception {
    onEdt(() -> {
      var extra =
          new Member("material", MemberType.SLOT, false, List.of(), List.of(), Optional.empty());
      var members = List.of(beds(3, 5), extra);
      try (var fixture = new Forms()) {
        var original = fixture.install(members);
        var oldRemove = named(original, "remove-beds-0", JButton.class);
        assertTrue(original.revealAddress(FIRST_DEPTH));
        named(original, "addSetting", JButton.class).doClick(0);
        var search = named(original, "settingSearch", JTextField.class);
        oldRemove.doClick(0);
        assertFalse(original.runAddressAction(new ShapeId("beds", 2, null), REMOVE_ROW));
        assertEquals(List.of("inspector.addSetting"), fixture.actions);
        assertTrue(SwingUtilities.isDescendingFrom(search, original));

        var replacement = fixture.install(List.of(beds(5, 3), extra));
        named(replacement, "closeSettingPicker", JButton.class).doClick(0);
        assertFalse(replacement.canRunAction(REMOVE_ROW));
        assertTrue(replacement.revealAddress(FIRST_DEPTH));
        oldRemove.doClick(0);
        assertTrue(fixture.writes.isEmpty());
        pressDelete(named(replacement, "remove-beds-0", JButton.class));
        assertEquals(List.of(new MemberValue.RecordsValue(List.of(bed(3)))), fixture.writes);
        assertFalse(replacement.canRunAction(REMOVE_ROW));
      }
    });
  }

  @Test
  void resettingARecordFieldUsesPermissionToSetItsEnclosingSetting() throws Exception {
    onEdt(() -> {
      try (var fixture =
          new Forms(
              MemberPresentation::fallback,
              (name, remove) -> remove ? "Removal is unavailable." : null)) {
        var form = fixture.install(List.of(beds(3, 5)));
        assertTrue(form.runAddressAction(FIRST_DEPTH, RESET_TO_SITE));
        assertEquals(
            List.of(new MemberValue.RecordsValue(List.of(Map.of("outline", OUTLINE), bed(5)))),
            fixture.writes);
      }
    });
  }

  @Test
  void selectingASecondFieldAfterAnAvailabilityCheckUsesTheNewSelection() throws Exception {
    onEdt(() -> {
      try (var fixture = new Forms()) {
        var form = fixture.install(List.of(beds(3, 5)));
        assertTrue(form.revealAddress(FIRST_DEPTH));
        assertTrue(form.canRunAction(REMOVE_FIELD));
        assertTrue(form.revealAddress(new ShapeId("beds", 1, "depth")));
        form.runAction(REMOVE_FIELD);
        assertEquals(
            List.of(new MemberValue.RecordsValue(List.of(bed(3), Map.of("outline", OUTLINE)))),
            fixture.writes);
      }
    });
  }

  @Test
  void missingGeometryAndARecordFieldWithoutAValueAreDifferentTargets() throws Exception {
    onEdt(() -> {
      var members = List.of(beds(List.of(Map.of())));
      try (var fixture = new Forms()) {
        var form = fixture.install(members);
        assertFalse(form.runAddressAction(FIRST_DEPTH, ADD_SHAPE));
        assertTrue(fixture.writes.isEmpty());
        var outline = new ShapeId("beds", 0, "outline");
        assertTrue(form.runAddressAction(outline, ADD_SHAPE));
        assertEquals(
            List.of(new MemberValue.RecordsValue(List.of(Map.of("outline", OUTLINE)))),
            fixture.writes);
      }
    });
  }

  @Test
  void readOnlyFormsCanRunRecoveryAndKeepContextualNames() throws Exception {
    onEdt(() -> {
      var recovered = new ArrayList<String>();
      var recovery = new JButton("Open finding");
      recovery.setActionCommand("inspector.open-blocking-finding");
      recovery.addActionListener(event -> recovered.add(event.getActionCommand()));
      try (var fixture = new Forms()) {
        var form = fixture.install(List.of(beds(3, 5)), null, null, recovery);
        assertTrue(form.revealAddress(FIRST_DEPTH));
        assertEquals("Remove", form.actionName(REMOVE_FIELD));
        assertFalse(form.canRunAction(REMOVE_FIELD));
        form.runAction(REMOVE_FIELD);
        assertTrue(fixture.writes.isEmpty());
        assertTrue(form.canRunAction(recovery.getActionCommand()));
        form.runAction(recovery.getActionCommand());
        form.dispose();
        assertFalse(form.canRunAction(recovery.getActionCommand()));
        assertEquals(List.of(recovery.getActionCommand()), recovered);
      }
    });
  }

  @Test
  void anUnwrittenSiteDefaultHasNoAuthoredRowToAppendTo() throws Exception {
    onEdt(() -> {
      var member = beds(3, 5);
      var effective =
          new SettingValue(member.written().map(Member.Written::value), ValueSource.DEFAULT);
      var form =
          MemberForm.siteSettings(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) -> fail(),
              id -> fail(id),
              MemberPresentation::fallback,
              Map.of(member.name(), effective),
              List.of(),
              null);
      try {
        assertTrue(form.showSetting(member.name()));
        assertFalse(form.canRunAction(ADD_ROW));
        form.runAction(ADD_ROW);
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void requiredSiteSetupStagesOnlyItsOwnSettingsAndBlocksCommandsDuringSave() throws Exception {
    onEdt(() -> {
      var existing =
          new Member("width", MemberType.INTEGER, false, List.of(), List.of(), Optional.empty());
      var required =
          new Member("supports", MemberType.RECORDS, true, List.of(), List.of(), Optional.empty());
      var effective =
          new SettingValue(Optional.of(new MemberValue.IntegerValue(2)), ValueSource.WRITTEN);
      var active = new AtomicReference<MemberForm>();
      var finish = new AtomicReference<Consumer<MemberForm.Submission>>();
      var form =
          MemberForm.siteSettings(
              List.of(existing, required),
              List.of(),
              null,
              (name, value, current, done) -> fail(),
              id -> active.get().runAction(id),
              MemberPresentation::fallback,
              Map.of(existing.name(), effective),
              List.of(required),
              (values, current, done) -> {
                assertEquals(
                    Map.of(required.name(), new MemberValue.RecordsValue(List.of())), values);
                assertTrue(current.getAsBoolean());
                finish.set(done);
              });
      active.set(form);
      try {
        assertTrue(form.showSetting(existing.name()));
        form.runAction("inspector.addSiteSetting");
        assertFalse(form.canRunAction("inspector.removeSiteSetting"));
        assertFalse(form.canRunAction("inspector.saveRequiredSiteSettings"));
        named(form, "set-required-supports", JButton.class).doClick(0);
        form.runAction("inspector.saveRequiredSiteSettings");
        assertNotNull(finish.get());
        assertFalse(form.canRunAction("inspector.cancelRequiredSiteSettings"));
        assertFalse(form.canRunAction("inspector.saveRequiredSiteSettings"));
        assertFalse(form.canRunAction(ADD_ROW));
        finish.get().accept(MemberForm.Submission.NOT_APPLIED);
        assertTrue(form.canRunAction("inspector.saveRequiredSiteSettings"));
        form.runAction("inspector.cancelRequiredSiteSettings");
        assertNull(find(form, "set-required-supports"));
      } finally {
        form.dispose();
      }
    });
  }

  private static final MemberPresentation.Provider LEVEL_PRESENTATION =
      member ->
          member.name().equals("level")
              ? presentation("Level", "y", false)
              : MemberPresentation.fallback(member);

  private static Member level() {
    return new Member(
        "level",
        MemberType.INTEGER,
        true,
        List.of(),
        List.of(),
        Optional.of(EarthworkFixture.written(new MemberValue.IntegerValue(4))));
  }

  private static MemberPresentation presentation(String label, String axis, boolean footprint) {
    return new MemberPresentation(
        label,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Map.of(),
        Optional.ofNullable(axis),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        footprint);
  }

  private static Member beds(int firstDepth, int secondDepth) {
    return beds(List.of(bed(firstDepth), bed(secondDepth)));
  }

  private static Member beds(List<Map<String, MemberValue>> rows) {
    return new Member(
        "beds",
        MemberType.RECORDS,
        true,
        List.of(),
        List.of(
            new Member.Field("outline", MemberType.BOX, false, List.of()),
            new Member.Field("depth", MemberType.INTEGER, false, List.of())),
        Optional.of(EarthworkFixture.written(new MemberValue.RecordsValue(rows))));
  }

  private static Map<String, MemberValue> bed(int depth) {
    return Map.of("outline", OUTLINE, "depth", new MemberValue.IntegerValue(depth));
  }

  private static void onEdt(Runnable test) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      test.run();
    });
  }

  private static void pressDelete(JButton button) {
    var action = button.getInputMap().get(KeyStroke.getKeyStroke("DELETE"));
    assertEquals(REMOVE_ROW, action);
    button.getActionMap().get(action).actionPerformed(null);
  }

  private static <T extends JComponent> T named(Container root, String name, Class<T> type) {
    var found = find(root, name);
    assertNotNull(found, name);
    return type.cast(found);
  }

  private static Component find(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static final class Forms implements AutoCloseable {
    final List<MemberValue> writes = new ArrayList<>();
    final List<String> actions = new ArrayList<>();
    final MemberPresentation.Provider presentation;
    final MemberForm.EditAvailability edits;
    MemberForm active;

    Forms() {
      this(MemberPresentation::fallback, MemberForm.EditAvailability.ALL);
    }

    Forms(MemberPresentation.Provider presentation, MemberForm.EditAvailability edits) {
      this.presentation = presentation;
      this.edits = edits;
    }

    MemberForm install(List<Member> members) {
      return install(members, null, null, null);
    }

    MemberForm install(
        List<Member> members, ElementShapes shapes, ShapeDrawing drawing, JButton recovery) {
      var previous = active;
      active =
          MemberForm.elementSettings(
              members,
              new MemberForm.References(List.of()),
              recovery == null ? null : "Read only",
              (name, value, current, done) -> {
                assertTrue(current.getAsBoolean());
                writes.add(value.orElseThrow());
                done.accept(MemberForm.Submission.APPLIED);
              },
              id -> {
                actions.add(id);
                active.runAction(id);
              },
              presentation,
              shapes,
              drawing,
              target -> {},
              new MemberForm.ElementControls(null, recovery, null, null, null, null, null, edits),
              previous);
      if (previous != null) previous.dispose();
      return active;
    }

    @Override
    public void close() {
      if (active != null) active.dispose();
    }
  }

  private static final class Drawing implements ShapeDrawing {
    ShapeId checkedShape;
    ShapeId redrawnShape;
    LevelId checkedLevel;
    LevelId pickedLevel;

    @Override
    public void redraw(ShapeId shape) {
      redrawnShape = shape;
    }

    @Override
    public String pickReason(ShapeId shape) {
      checkedShape = shape;
      return null;
    }

    @Override
    public void pickLevel(LevelId level) {
      pickedLevel = level;
    }

    @Override
    public String pickLevelReason(LevelId level) {
      checkedLevel = level;
      return null;
    }

    @Override
    public void add(String member) {
      fail("No new shape expected");
    }

    @Override
    public String addReason(String member) {
      return null;
    }

    @Override
    public void changeHeight(ShapeId shape) {
      fail("No height change expected");
    }

    @Override
    public String changeHeightReason(ShapeId shape) {
      return null;
    }

    @Override
    public void addPoint(ShapeId shape) {
      fail("No new point expected");
    }

    @Override
    public String addPointReason(ShapeId shape) {
      return null;
    }
  }
}
