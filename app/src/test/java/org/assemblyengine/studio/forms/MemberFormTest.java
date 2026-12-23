package org.assemblyengine.studio.forms;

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
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.FormRow;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.assemblyengine.studio.ui.kit.SegmentedChoice;
import org.assemblyengine.studio.ui.kit.ValueSource;
import org.junit.jupiter.api.Test;

class MemberFormTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  private static WorkspaceClient extension() {
    return new WorkspaceClient(
        new RecordedServe(ROOT.resolve("fixtures/test-extension/recordings")));
  }

  private static List<Member> members() {
    return extension().members("piece.ae", new WorkspaceEdit.Position(0, 0)).join().members();
  }

  @Test
  void elementFormsOfferDescriptionsForMembersAndRecordFieldsOnHoverAndFocus() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new EarthworkFixture(false);
      var form =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (name, value, current, done) -> fail("No edit expected"),
              id -> fail("No action expected"),
              fixture,
              null,
              null);
      // Descriptions are not printed under their rows. The footer shows them on hover or focus,
      // and the controls carry them as tooltips and accessible descriptions.
      for (var description :
          List.of(
              "Rise for each block of run when cutting.",
              "Flat ground at a fixed level.",
              "Elevation of the finished pad.")) {
        assertNull(prose(form, description), description);
        assertTrue(
            form.helpTexts().stream().anyMatch(help -> help.contains(description)), description);
      }
      var level = named(form, "field-pads-0-level", JComponent.class);
      assertNotNull(level);
      assertTrue(
          level
              .getAccessibleContext()
              .getAccessibleDescription()
              .contains("Elevation of the finished pad."));
      assertTrue(level.getToolTipText().contains("Elevation of the finished pad."));
      form.dispose();
    });
  }

  /// A shape's row shows as a card when current, so its labels and range hint keep the compact row
  /// inset from both of its edges instead of touching them.
  @Test
  void aShapeCardInsetsItsRowsFromBothEdges() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new EarthworkFixture(false);
      var form =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (name, value, current, done) -> fail("No edit expected"),
              id -> fail("No action expected"),
              fixture,
              null,
              null);
      var pad = named(form, "shape-pads-0-box", JComponent.class);
      int inset = StudioTheme.px("space-6");
      assertEquals(inset, pad.getInsets().left);
      assertEquals(inset, pad.getInsets().right);
      form.dispose();
    });
  }

  @Test
  void writtenReplantingOffersTheResetDeclaredByItsSchema() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var written = new MemberValue.TextValue("none");
      var member =
          new Member(
              "replant",
              MemberType.CHOICE,
              false,
              List.of("match", "none"),
              List.of(),
              Optional.of(EarthworkFixture.written(written)));
      var element =
          new MemberForm(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) -> fail("No edit expected"),
              action -> fail("No action expected"));
      assertEquals("Remove", named(element, "remove-replant--1", JButton.class).getText());
      var site =
          MemberForm.siteSettings(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) -> fail("No edit expected"),
              action -> fail("No action expected"),
              ignored ->
                  new MemberPresentation(
                      "Replanting",
                      Optional.empty(),
                      Optional.empty(),
                      Optional.empty(),
                      Optional.of(new MemberValue.TextValue("match")),
                      Optional.empty(),
                      Optional.empty(),
                      Optional.empty(),
                      List.of(),
                      Map.of(),
                      Optional.empty(),
                      Optional.empty(),
                      Optional.empty()),
              Map.of(
                  "replant",
                  new WorkspaceClient.SettingValue(
                      Optional.of(written), WorkspaceClient.ValueSource.WRITTEN)),
              List.of(),
              null);
      assertEquals("Use default", named(site, "remove-replant--1", JButton.class).getText());
      element.dispose();
      site.dispose();
    });
  }

  @Test
  void anInheritedOverrideCanBeResetToTheSiteValue() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new EarthworkFixture(false);
      fixture.inheritBenchInterval(6);
      var formRef = new AtomicReference<MemberForm>();
      var edits = new ArrayList<Optional<MemberValue>>();
      var form =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (member, value, current, done) -> {
                assertEquals("bench_every", member);
                edits.add(value);
                done.accept(MemberForm.Submission.APPLIED);
              },
              id -> formRef.get().runAction(id),
              fixture,
              null,
              null);
      formRef.set(form);
      var field = named(form, "field-bench_every", JTextField.class);
      var source = named(form, "source-bench_every--1-null", ValueSource.class);
      assertEquals(ValueSource.Source.SITE, source.source());
      assertEquals("6", field.getText());
      field.setText("8");
      field.postActionEvent();
      assertEquals(List.of(Optional.of(new MemberValue.IntegerValue(8))), edits);
      source = named(form, "source-bench_every--1-null", ValueSource.class);
      assertEquals(ValueSource.Source.HERE, source.source());
      var reset =
          Arrays.stream(source.getComponents())
              .filter(JButton.class::isInstance)
              .map(JButton.class::cast)
              .findFirst()
              .orElseThrow();
      reset.doClick(0);
      assertEquals(Optional.empty(), edits.getLast());
      source = named(form, "source-bench_every--1-null", ValueSource.class);
      assertEquals(ValueSource.Source.SITE, source.source());
      assertEquals("6", named(form, "field-bench_every", JTextField.class).getText());
      form.dispose();
    });
  }

  @Test
  void onlyWrittenMembersRenderAndThePickerFiltersAddsAndFocusesTheDefault() throws Exception {
    var edits = new ArrayList<Optional<MemberValue>>();
    var ref = new AtomicReference<MemberForm>();
    var focus = new AtomicReference<JComponent>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new EarthworkFixture(false);
      var form =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (name, value, current, done) -> {
                assertEquals("bench_width", name);
                edits.add(value);
                done.accept(MemberForm.Submission.APPLIED);
              },
              id -> ref.get().runAction(id),
              fixture,
              null,
              null,
              focus::set);
      ref.set(form);
      assertNull(named(form, "field-bench_width", JTextField.class));
      assertFalse(labels(form).contains("Other"));
      assertTrue(labels(form).contains("Where"));
      named(form, "addSetting", JButton.class).doClick();
      var search = named(form, "settingSearch", JTextField.class);
      assertSame(search, focus.get());
      search.setText("flat step");
      var list = named(form, "unsetSettings", JList.class);
      assertEquals(2, list.getModel().getSize());
      search.getActionMap().get("DOWN").actionPerformed(null);
      assertEquals(1, list.getSelectedIndex());
      search.getActionMap().get("UP").actionPerformed(null);
      search.getActionMap().get("ENTER").actionPerformed(null);
      assertEquals(List.of(Optional.of(new MemberValue.IntegerValue(2))), edits);
      var field = named(form, "field-bench_width", JTextField.class);
      assertEquals("2", field.getText());
    });
    SwingUtilities.invokeAndWait(() -> {
      var form = ref.get();
      var field = named(form, "field-bench_width", JTextField.class);
      assertSame(field, focus.get());
      assertEquals("2", field.getText());
      field.setText("21");
      field.postActionEvent();
      assertEquals("21", field.getText());
      var number = (NumberField) field.getParent();
      assertEquals("Enter a value from 0 to 20.", number.invalidMessage());
      field.setText("-1");
      field.postActionEvent();
      assertEquals("Enter a value from 0 to 20.", number.invalidMessage());
      assertEquals(1, edits.size());
      for (var l : field.getFocusListeners())
        l.focusGained(new FocusEvent(field, FocusEvent.FOCUS_GAINED));
      assertTrue(named(form, "settingHelp", JLabel.class).getText().contains("Default 2 blocks."));
      named(form, "remove-bench_width--1", JButton.class).doClick();
      assertEquals(Optional.empty(), edits.getLast());
      assertNull(named(form, "field-bench_width", JTextField.class));
      named(form, "addSetting", JButton.class).doClick();
      named(form, "settingSearch", JTextField.class)
          .getActionMap()
          .get("ESCAPE")
          .actionPerformed(null);
      assertNull(named(form, "settingSearch", JTextField.class));
    });
  }

  @Test
  void exactNumberSpellingAndRefusalsStayBesideTheField() throws Exception {
    var fixture = members();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var sent = new AtomicReference<MemberValue>();
      var form =
          new MemberForm(
              fixture,
              List.of(),
              null,
              (name, value, current, done) -> {
                assertEquals("grade", name);
                sent.set(value.orElseThrow());
                done.accept(new MemberForm.Submission(false, "Invalid value"));
              },
              id -> fail());
      var grade = named(form, "field-grade", JTextField.class);
      grade.setText("2/12");
      grade.postActionEvent();
      assertEquals(new MemberValue.NumberValue("2/12"), sent.get());
      assertEquals("2/12", grade.getText(), "Studio never computes or canonicalizes exact numbers");
      assertEquals("Invalid value", named(form, "refusal-grade", JTextArea.class).getText());
      assertTrue(named(form, "refusal-grade", JTextArea.class).isVisible());
      assertFalse(named(form, "refusal-mode", JTextArea.class).isVisible());
    });
  }

  @Test
  void numericPresentationKeepsFractionSpellingAndChecksBothLimitsExactly() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var presentation =
          new MemberPresentation(
              "Slope",
              Optional.empty(),
              Optional.empty(),
              Optional.empty(),
              Optional.of(new MemberValue.NumberValue("3/2")),
              Optional.empty(),
              Optional.of(new MemberValue.NumberValue("1/3")),
              Optional.of(new MemberValue.NumberValue("3/2")),
              List.of(),
              Map.of(),
              Optional.empty(),
              Optional.empty(),
              Optional.empty());
      var edits = new ArrayList<MemberValue>();
      var member =
          new Member(
              "slope",
              MemberType.NUMBER,
              false,
              List.of(),
              List.of(),
              Optional.of(EarthworkFixture.written(new MemberValue.NumberValue("3/2"))));
      var form =
          new MemberForm(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) -> {
                edits.add(value.orElseThrow());
                done.accept(MemberForm.Submission.APPLIED);
              },
              id -> fail(),
              ignored -> presentation,
              null,
              null);
      var field = named(form, "field-slope", JTextField.class);
      var number = (NumberField) field.getParent();
      assertEquals("3/2", field.getText());
      assertEquals("Default 3/2.", presentation.help(MemberType.NUMBER));
      for (String input :
          List.of("3002399751580330/9007199254740991", "4503599627370497/3002399751580331")) {
        field.setText(input);
        field.postActionEvent();
        assertNotNull(number.invalidMessage());
      }
      for (String input : List.of("1/3", "1.5")) {
        field.setText(input);
        field.postActionEvent();
      }
      assertEquals(
          List.of(new MemberValue.NumberValue("1/3"), new MemberValue.NumberValue("1.5")), edits);
      form.dispose();
    });
  }

  @Test
  void extensionPresentationRendersAsPlainText() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      String markup = "<html><b>Keep</b>";
      var presentation =
          new MemberPresentation(
              "Mode",
              Optional.empty(),
              Optional.of(markup),
              Optional.empty(),
              Optional.empty(),
              Optional.empty(),
              Optional.empty(),
              Optional.empty(),
              List.of(new MemberPresentation.Choice("hold", markup, Optional.empty())),
              Map.of(),
              Optional.empty(),
              Optional.empty(),
              Optional.empty());
      var member =
          new Member(
              "mode",
              MemberType.CHOICE,
              false,
              List.of("hold"),
              List.of(),
              Optional.of(EarthworkFixture.written(new MemberValue.TextValue("hold"))));
      var form =
          new MemberForm(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) -> fail(),
              id -> fail(),
              ignored -> presentation,
              null,
              null);
      @SuppressWarnings("unchecked")
      var menu = (DescribedMenu<String>) named(form, "field-mode", DescribedMenu.class);
      var combo = menu.combo();
      var list = new JList<DescribedMenu.Option<String>>();
      var rendered =
          (JLabel)
              combo
                  .getRenderer()
                  .getListCellRendererComponent(list, combo.getItemAt(0), -1, false, false);
      assertEquals("<html>&lt;html&gt;&lt;b&gt;Keep&lt;/b&gt;</html>", rendered.getText());
      assertEquals(markup, rendered.getAccessibleContext().getAccessibleName());
      form.dispose();
    });
  }

  @Test
  void theRealEarthworksDescriptionFitsInTwoLinesAtDockWidth() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new EarthworkFixture(false, true);
      var picker =
          new SettingPicker(
              fixture.members,
              fixture,
              m -> new SettingChoice.OpenDraft(m),
              m -> fail(),
              () -> fail());
      int inset = PaneContent.inset();
      picker.setSize(420 - 2 * inset, 180);
      layout(picker);
      @SuppressWarnings("unchecked")
      var list = (JList<Member>) named(picker, "unsetSettings", JList.class);
      var renderer =
          (Container)
              list.getCellRenderer()
                  .getListCellRendererComponent(list, fixture.members.getFirst(), 0, true, false);
      renderer.setSize(list.getCellBounds(0, 0).getSize());
      layout(renderer);
      var description = named(renderer, "settingDescription", JTextArea.class);
      assertEquals(EarthworkFixture.POINTS_HELP, description.getText());
      try {
        var end = description.modelToView2D(description.getText().length());
        int line = description.getFontMetrics(description.getFont()).getHeight();
        assertEquals(line, (int) end.getY(), "The last word is on the second line");
        assertTrue(end.getMaxY() <= description.getHeight());
      } catch (BadLocationException impossible) {
        throw new AssertionError(impossible);
      }
    });
  }

  @Test
  void canvasSelectionRevealsItsRowWithoutTakingFocus() throws Exception {
    var requestedFocus = new AtomicReference<JComponent>();
    var formRef = new AtomicReference<MemberForm>();
    var viewport = new AtomicReference<JViewport>();
    var pad = new ElementShapes.ShapeId("pads", 0, "box");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new EarthworkFixture(false);
      var shapes = new ElementShapes();
      shapes.rebuild(fixture.members, ElementShapes::fallbackName);
      var form =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (member, value, current, done) -> fail("Selection must not change the design"),
              id -> fail("Selection is not a command"),
              fixture,
              shapes,
              null,
              requestedFocus::set);
      var scroll =
          new JScrollPane(
              form,
              ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
              ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
      scroll.setSize(420, 120);
      layout(scroll);
      var dock = scroll.getViewport();
      // The Inspector page tracks the viewport width, including when its contents need scrolling.
      dock.setViewSize(new Dimension(dock.getWidth(), dock.getViewSize().height));
      layout(form);
      viewport.set(dock);
      formRef.set(form);
      shapes.selectInCanvas(pad);
    });
    SwingUtilities.invokeAndWait(() -> {
      var form = formRef.get();
      var row = named(form, "shape-pads-0-box", JComponent.class);
      var position = SwingUtilities.convertRectangle(row, new Rectangle(row.getSize()), form);
      var visible = viewport.get().getViewRect();
      assertTrue(visible.contains(position), () -> position + " fits in " + visible);
      assertNull(requestedFocus.get(), "Canvas selection must not move keyboard focus");
      assertTrue(form.revealShape(pad));
    });
    SwingUtilities.invokeAndWait(
        () -> assertEquals("shape-pads-0-box", requestedFocus.get().getName()));
  }

  @Test
  void exactNumbersReplaceOnlyTheSelectedRecordAndShapeSelectionRunsBothWays() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var fixture = new EarthworkFixture(false);
      var original = duplicatePad(fixture.members);
      var shapes = new ElementShapes();
      shapes.rebuild(
          fixture.members,
          (m, s) -> s ? fixture.member(m).singularLabel() : fixture.member(m).label());
      var sent = new ArrayList<MemberValue>();
      var selectionStrips = new ArrayList<Boolean>();
      var ref = new AtomicReference<MemberForm>();
      var form =
          MemberForm.elementSettings(
              fixture.members,
              new MemberForm.References(List.of()),
              null,
              (name, next, current, done) -> {
                assertEquals("pads", name);
                sent.add(next.orElseThrow());
                done.accept(MemberForm.Submission.APPLIED);
              },
              id -> ref.get().runAction(id),
              fixture,
              shapes,
              null,
              JComponent::requestFocusInWindow,
              new MemberForm.ElementControls(
                  null,
                  null,
                  null,
                  null,
                  null,
                  null,
                  strip -> selectionStrips.add(strip != null),
                  MemberForm.EditAvailability.ALL),
              null);
      ref.set(form);
      assertEquals(
          "7 × 9 × 7  from 4, -64, 4",
          ShapeNumbers.summary(EarthworkFixture.box(4, -64, 4, 10, -56, 10)));
      assertTrue(labels(form).containsAll(List.of("7×9×7", "from 4,-64,4")));
      assertFalse(labels(form).contains("Pad level -60"));
      assertNotNull(named(form, "field-pads-1-level", JTextField.class));
      assertNull(named(form, "remove-pads--1", JButton.class));
      assertNotNull(named(form, "Pad 2 Min X", JTextField.class));
      var second = new ElementShapes.ShapeId("pads", 1, "box");
      var row = named(form, "shape-pads-1-box", JPanel.class);
      assertNull(row.getClientProperty("inspector.rowFill"));
      var enter = new MouseEvent(row, MouseEvent.MOUSE_ENTERED, 0, 0, 0, 0, 0, false);
      for (var l : row.getMouseListeners()) l.mouseEntered(enter);
      assertEquals(Optional.of(second), shapes.hovered());
      shapes.hover(null, new Object());
      shapes.select(second, new Object());
      assertFalse(selectionStrips.getLast());
      // With two pads, the current one fills so it stands apart from the other.
      assertEquals("surface-selected", row.getClientProperty("inspector.rowFill"));
      for (var corner : List.of("Min", "Max"))
        for (var axis : List.of("X", "Y", "Z"))
          assertNotNull(named(form, "Pad 2 " + corner + " " + axis, JTextField.class));
      assertEquals("-60", named(form, "field-pads-1-level", JTextField.class).getText());
      var x = named(form, "Pad 2 Min X", JTextField.class);
      x.setText("6");
      x.postActionEvent();
      assertEquals(1, sent.size());
      var rows = ((MemberValue.RecordsValue) sent.getFirst()).rows();
      assertEquals(original, rows.getFirst());
      assertEquals(
          Map.of("level", original.get("level"), "box", EarthworkFixture.box(6, -63, 5, 8, -60, 8)),
          rows.get(1));
      assertEquals(second, shapes.current().orElseThrow());
      assertNotNull(named(form, "Area 1 Max Z", JTextField.class));
      assertNotNull(named(form, "Pad 2 Max Z", JTextField.class));
    });
  }

  private static Map<String, MemberValue> duplicatePad(List<Member> members) {
    var pad = members.get(1);
    var original =
        ((MemberValue.RecordsValue) pad.written().orElseThrow().value()).rows().getFirst();
    var value = new MemberValue.RecordsValue(List.of(original, original));
    members.set(
        1,
        new Member(
            pad.name(),
            pad.type(),
            pad.required(),
            pad.words(),
            pad.fields(),
            Optional.of(EarthworkFixture.written(value))));
    return original;
  }

  @Test
  void plantingChoicesUseTheSheetControlsAndSharedLabelColumn() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var fixture = new EarthworkFixture(false);
      fixture.inspectorDensity();
      var form =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (name, value, current, done) -> fail("No edit expected"),
              id -> fail("No action expected"),
              fixture,
              null,
              null);
      var clear = (SegmentedChoice<?>) named(form, "field-vegetation_to_clear", Component.class);
      var replant = (DescribedMenu<?>) named(form, "field-replanting", Component.class);
      assertNotNull(clear);
      assertNotNull(replant);
      var clearOptions = buttonsIn(clear);
      assertEquals(
          List.of("Changed", "All"), clearOptions.stream().map(AbstractButton::getText).toList());
      assertEquals(
          "Remove vegetation that would obstruct the work.",
          clearOptions.getFirst().getAccessibleContext().getAccessibleDescription());
      assertEquals(
          "Also clear vegetation from unchanged ground where it can be removed safely.",
          clearOptions.get(1).getAccessibleContext().getAccessibleDescription());
      assertEquals("Match sampled vegetation", replant.combo().getItemAt(0).label());
      assertEquals(
          "Plant gentle changed ground to match the mix and density of sampled vegetation.",
          replant.combo().getItemAt(0).description());
      assertEquals("Do not replant", replant.combo().getItemAt(1).label());
      assertEquals(
          "Do not add new vegetation after grading.", replant.combo().getItemAt(1).description());
      var clearRow = findFormRow(form, "Vegetation to clear");
      var replantRow = findFormRow(form, "Replanting");
      assertNotNull(clearRow);
      assertNotNull(replantRow);
      form.setSize(280, 900);
      layout(form);
      String clearText = "Remove vegetation that would obstruct the work.";
      String replantText = "Do not add new vegetation after grading.";
      var clearDescription = prose(clear, clearText);
      var replantDescription = prose(replant, replantText);
      assertNotNull(clearDescription);
      assertNotNull(replantDescription);
      assertTrue(clearOptions.getFirst().getHeight() >= StudioTheme.px("control-height-compact"));
      assertTrue(replant.combo().getHeight() >= StudioTheme.px("control-height"));
      assertNoteBelow(clear, clearOptions.getFirst().getParent(), clearDescription);
      assertNoteBelow(replant, replant.combo(), replantDescription);
      // With the labels above the controls, both descriptions can fit a 280-wide sheet.
      form.setSize(180, 900);
      layout(form);
      layout(form);
      assertWrappedDescription(clearDescription, clearText);
      assertWrappedDescription(replantDescription, replantText);
      assertNoteBelow(clear, clearOptions.getFirst().getParent(), clearDescription);
      assertNoteBelow(replant, replant.combo(), replantDescription);
      assertEquals(
          clearRow.label().getPreferredSize().width, replantRow.label().getPreferredSize().width);
      form.dispose();
    });
  }

  @Test
  void aRejectedPadLevelExplainsTheRangeDisplayedWhileTheNextSurveyIsPending() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new EarthworkFixture(false);
      var answer =
          new AtomicReference<Contributions.ReachableLevels>(
              new Contributions.LevelRange(-61, -61));
      var reads = new AtomicInteger();
      var form =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (name, value, current, done) -> fail("No edit expected"),
              id -> fail("No action expected"),
              fixture,
              null,
              levelDrawing(() -> {
                reads.incrementAndGet();
                return answer.get();
              }));
      try {
        var level = named(form, "field-pads-0-level", JTextField.class);
        var refusal = named(form, "refusal-pads-0-level", JTextComponent.class);
        assertNotNull(level);
        assertNotNull(refusal);
        answer.set(null);
        level.setText("-59");
        level.postActionEvent();
        assertEquals("Level -59 can’t be reached. Reachable levels: -61 only.", refusal.getText());
        reads.set(0);
        answer.set(new Contributions.LevelRange(-62, -60));
        form.refreshDrawingAvailability();
        assertEquals(1, reads.get());
        assertEquals(
            "Level -59 can’t be reached. Reachable levels: -62 to -60.", refusal.getText());
        assertEquals("error", level.getClientProperty("JComponent.outline"));
        assertFalse(level.getAccessibleContext().getAccessibleDescription().contains("-61 only"));

        answer.set(new Contributions.LevelRange(-62, -59));
        form.refreshDrawingAvailability();
        assertEquals(2, reads.get());
        assertEquals("-59", level.getText());
        assertTrue(labels(form).contains("-62 to -59"));
        assertEquals("", refusal.getText());
        assertFalse(refusal.getParent().isVisible());
        assertNull(level.getClientProperty("JComponent.outline"));
        assertTrue(level.getAccessibleContext().getAccessibleDescription().contains("-62 to -59"));
        assertFalse(level.getAccessibleContext().getAccessibleDescription().contains("-61 only"));
        level.setText("-58");
        level.postActionEvent();
        assertEquals(
            "Level -58 can’t be reached. Reachable levels: -62 to -59.", refusal.getText());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void onlyAnAppliedUncheckedLevelTellsTheHost() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var initial = Optional.of(EarthworkFixture.written(new MemberValue.NumberValue("1/2")));
      var member = new Member("level", MemberType.NUMBER, true, List.of(), List.of(), initial);
      var answers = new ArrayList<Consumer<MemberForm.Submission>>();
      var form =
          new MemberForm(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) -> answers.add(done),
              id -> fail("No action expected"),
              ignored -> levelPresentation(),
              null,
              levelDrawing(new Contributions.UncheckedLevel("Solve to check the level.")));
      var unchecked = new AtomicInteger();
      form.onUncheckedLevel(unchecked::incrementAndGet);
      try {
        var level = named(form, "field-level", JTextField.class);
        level.setText("6/4");
        level.postActionEvent();
        assertEquals(1, answers.size());
        assertEquals(0, unchecked.get(), "Nothing is applied yet");
        answers.getLast().accept(MemberForm.Submission.APPLIED);
        assertEquals(1, unchecked.get());

        level = named(form, "field-level", JTextField.class);
        level.setText("7/4");
        level.postActionEvent();
        assertEquals(2, answers.size());
        answers.getLast().accept(new MemberForm.Submission(false, "The design changed."));
        assertEquals(1, unchecked.get(), "A refused level was not written");
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void aRefusalAnsweredInsideTheSubmitLeavesTheFormReadyAndExplains() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var initial = Optional.of(EarthworkFixture.written(new MemberValue.IntegerValue(2)));
      var member = new Member("depth", MemberType.INTEGER, false, List.of(), List.of(), initial);
      var sent = new ArrayList<MemberValue>();
      var form =
          new MemberForm(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) -> {
                sent.add(value.orElseThrow());
                done.accept(new MemberForm.Submission(false, "The design changed."));
              },
              id -> fail("No action expected"));
      try {
        var depth = named(form, "field-depth", JTextField.class);
        depth.setText("3");
        depth.postActionEvent();
        assertEquals(List.of(new MemberValue.IntegerValue(3)), sent);
        assertTrue(depth.isEditable(), "The answer already arrived, so nothing is pending");
        var refusal = named(form, "refusal-depth", JTextComponent.class);
        assertTrue(refusal.isVisible());
        assertEquals("The design changed.", refusal.getText());
        assertEquals("3", depth.getText());

        depth.setText("4");
        depth.postActionEvent();
        assertEquals(
            List.of(new MemberValue.IntegerValue(3), new MemberValue.IntegerValue(4)),
            sent,
            "The next edit is sent because no write is in flight");
      } finally {
        form.dispose();
      }
    });
  }

  private static MemberPresentation levelPresentation() {
    var empty = Optional.<String>empty();
    return new MemberPresentation(
        "Level",
        empty,
        empty,
        empty,
        Optional.empty(),
        empty,
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Map.of(),
        Optional.of("y"),
        empty,
        Optional.empty());
  }

  @Test
  void fractionalLevelRefreshKeepsExactDraftAndSubmissionChecksAgain() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var initial = Optional.of(EarthworkFixture.written(new MemberValue.NumberValue("1/2")));
      var member = new Member("level", MemberType.NUMBER, true, List.of(), List.of(), initial);
      var empty = Optional.<String>empty();
      var presentation =
          new MemberPresentation(
              "Level",
              empty,
              empty,
              empty,
              Optional.empty(),
              empty,
              Optional.empty(),
              Optional.empty(),
              List.of(),
              Map.of(),
              Optional.of("y"),
              empty,
              Optional.empty());
      var answer =
          new AtomicReference<Contributions.ReachableLevels>(new Contributions.LevelRange(0, 1));
      var sent = new ArrayList<MemberValue>();
      var form =
          new MemberForm(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) -> {
                sent.add(value.orElseThrow());
                done.accept(
                    new MemberForm.Submission(false, "The design changed during the save."));
              },
              id -> fail("No action expected"),
              ignored -> presentation,
              null,
              levelDrawing(answer::get));
      try {
        var level = named(form, "field-level", JTextField.class);
        var refusal = named(form, "refusal-level", JTextComponent.class);
        level.setText("6/4");
        level.postActionEvent();
        assertEquals("Level 6/4 can’t be reached. Reachable levels: 0 to 1.", refusal.getText());

        answer.set(new Contributions.LevelRange(0, 2));
        form.refreshDrawingAvailability();
        assertEquals("6/4", level.getText());
        assertFalse(refusal.isVisible());
        assertNull(level.getClientProperty("JComponent.outline"));

        answer.set(new Contributions.LevelRange(0, 1));
        level.postActionEvent();
        assertEquals("Level 6/4 can’t be reached. Reachable levels: 0 to 1.", refusal.getText());
        assertTrue(sent.isEmpty());

        answer.set(new Contributions.UncheckedLevel("Solve to check the level."));
        form.refreshDrawingAvailability();
        assertEquals(
            "Solve to check the level.",
            named(form, "unchecked-level--1-null", JTextComponent.class).getText());
        assertFalse(refusal.isVisible());
        assertTrue(sent.isEmpty());
        level.postActionEvent();
        assertEquals(List.of(new MemberValue.NumberValue("6/4")), sent);

        answer.set(new Contributions.LevelRange(0, 2));
        form.refreshDrawingAvailability();
        assertEquals("6/4", level.getText());
        assertEquals("The design changed during the save.", refusal.getText());
        assertEquals("error", level.getClientProperty("JComponent.outline"));
        assertTrue(
            level.getAccessibleContext().getAccessibleDescription().contains(refusal.getText()));
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void padLevelRangeUsesOnlyMetaAndKeepsUncheckedReasons() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var fixture = new EarthworkFixture(false);
      var rangeForm =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (name, value, current, done) -> fail("No edit expected"),
              id -> fail("No action expected"),
              fixture,
              null,
              levelDrawing(new Contributions.LevelRange(-62, -60)));
      var rangeLabels = labels(rangeForm);
      assertEquals(1L, rangeLabels.stream().filter("-62 to -60"::equals).count());
      assertFalse(
          rangeLabels.stream()
              .anyMatch(text -> text != null && text.startsWith("Reachable levels:")));
      rangeForm.dispose();
      String reason = "Pad 1's slope check is waiting for Solve.";
      var uncheckedForm =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (name, value, current, done) -> fail("No edit expected"),
              id -> fail("No action expected"),
              fixture,
              null,
              levelDrawing(new Contributions.UncheckedLevel(reason)));
      var unchecked = named(uncheckedForm, "unchecked-pads-0-level", JTextComponent.class);
      assertNotNull(unchecked);
      assertTrue(unchecked.isVisible() && unchecked.getParent().isVisible());
      assertEquals(reason, unchecked.getText());
      uncheckedForm.dispose();
    });
  }

  @Test
  void optionalRecordFieldsKeepExactSpellingAndElementReferences() throws Exception {
    var fixture =
        new WorkspaceClient(new RecordedServe(ROOT.resolve("fixtures/record-fields")))
            .members("all-optional.ae", new WorkspaceEdit.Position(1, 0))
            .join()
            .members();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var sent = new ArrayList<Object>();
      var ref = new AtomicReference<MemberForm>();
      var form =
          new MemberForm(
              fixture,
              List.of("berm", "line"),
              null,
              (name, value, current, done) -> {
                sent.add(value.orElseThrow().toJson());
                done.accept(MemberForm.Submission.APPLIED);
              },
              id -> ref.get().runAction(id));
      ref.set(form);
      var field = named(form, "field-rows-0-width", JTextField.class);
      for (var invalid : List.of("1/0", "3e2", "1/02", "9223372036854775808")) {
        field.setText(invalid);
        field.postActionEvent();
        assertNotNull(((NumberField) field.getParent()).invalidMessage());
        assertTrue(sent.isEmpty());
      }
      for (var value : List.of("2/6", "0.500", "0")) {
        field.setText(value);
        field.postActionEvent();
        assertEquals(List.of(Map.of("width", value), Map.of()), sent.getLast());
      }
      field.setText("");
      field.postActionEvent();
      assertEquals(List.of(Map.of(), Map.of()), sent.getLast());
      form.onPickReference((picked, cancelled) -> {
        picked.accept("outside_site");
        return () -> {};
      });
      var refs = named(form, "field-rows-1-face", ReferenceList.class);
      assertTrue(refs.canRunAction("inspector.pickReference"));
      refs.runAction("inspector.pickReference");
      assertEquals(List.of(Map.of(), Map.of("face", "outside_site")), sent.getLast());
      var list = (JList<?>) refs.focusTarget();
      list.setSelectedIndex(0);
      list.getActionMap()
          .get("inspector.removeReference")
          .actionPerformed(new ActionEvent(list, 0, ""));
      assertEquals(List.of(Map.of(), Map.of()), sent.getLast());
      named(form, "add-rows", JButton.class).doClick();
      assertEquals(List.of(Map.of(), Map.of(), Map.of()), sent.getLast());
      named(form, "remove-rows-2", JButton.class).doClick();
      assertEquals(List.of(Map.of(), Map.of()), sent.getLast());
    });
  }

  @Test
  void exactBoxesAndHeightsRefuseCoordinatesOutsideTheSite() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new EarthworkFixture(false);
      var form = new AtomicReference<MemberForm>();
      var writes = new ArrayList<MemberValue>();
      var panel =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (member, next, current, done) -> {
                writes.add(next.orElseThrow());
                done.accept(MemberForm.Submission.APPLIED);
              },
              id -> form.get().runAction(id),
              fixture,
              null,
              null);
      form.set(panel);
      panel.setSiteBounds(new Span(new Point(0, -64, 0), new Point(15, 10, 15)));
      assertNotNull(named(panel, "Area 1 Max X", JTextField.class));
      var x = named(panel, "Area 1 Max X", JTextField.class);
      String written = x.getText();
      x.setText("111");
      var number = (NumberField) x.getParent();
      x.postActionEvent();
      assertTrue(writes.isEmpty());
      assertEquals("Enter a value from 0 to 15.", number.invalidMessage());
      // The refused text never became the value, so Escape gives back the written one.
      escape(x);
      assertEquals(written, x.getText());
      assertNull(number.invalidMessage());
      assertTrue(writes.isEmpty());
      x.setText("12");
      x.postActionEvent();
      assertEquals(1, writes.size());
      var height = named(panel, "field-pads-0-level", JTextField.class);
      String level = height.getText();
      height.setText("-65");
      var padRefusal = named(panel, "refusal-pads-0-level", JTextArea.class);
      assertEquals("Y -65 is outside the site, -64 to 10.", padRefusal.getText());
      height.postActionEvent();
      assertEquals(1, writes.size());
      escape(height);
      assertEquals(level, height.getText());
      assertFalse(padRefusal.isVisible());
      assertEquals(1, writes.size());
      height.setText("-61");
      height.postActionEvent();
      assertEquals(2, writes.size());
      assertEquals(
          new MemberValue.IntegerValue(-61),
          ((MemberValue.RecordsValue) writes.getLast()).rows().getFirst().get("level"));
      panel.dispose();
    });
  }

  @Test
  void anExactBoxEditChangesOnlyItsAxisAndItsRefusalStaysOnThatInput() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new EarthworkFixture(false);
      var writes = new ArrayList<MemberValue>();
      var panel =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (member, next, current, done) -> {
                writes.add(next.orElseThrow());
                done.accept(new MemberForm.Submission(false, "The top is below the bottom."));
              },
              id -> {},
              fixture,
              null,
              null);
      var y = named(panel, "Area 1 Max Y", JTextField.class);
      y.setText("-58");
      y.postActionEvent();
      assertEquals(1, writes.size());
      var box = ((MemberValue.RecordsValue) writes.getFirst()).rows().getFirst().get("box");
      assertEquals(
          new MemberValue.BoxValue(new Span(new Point(4, -64, 4), new Point(10, -58, 10))), box);
      var number = (NumberField) y.getParent();
      assertEquals("The top is below the bottom.", number.invalidMessage());
      for (var other : List.of("Area 1 Max X", "Area 1 Max Z", "Area 1 Min Y")) {
        var input = named(panel, other, JTextField.class);
        assertNull(((NumberField) input.getParent()).invalidMessage(), other);
      }
      panel.dispose();
    });
  }

  @Test
  void conditionsHideUnwrittenSettingsAndKeepWrittenInactiveFieldsRemovable() throws Exception {
    var members = conditionalLandform();
    var closure = members.presentation().get("footprint").closedWhen().orElseThrow();
    assertEquals("shape", closure.member());
    assertTrue(closure.matches(new MemberValue.TextValue("hill")));
    assertFalse(closure.matches(new MemberValue.TextValue("ridge")));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var reference = new AtomicReference<MemberForm>();
      var writes = new ArrayList<MemberValue>();
      var form =
          new MemberForm(
              members.members(),
              List.of(),
              null,
              (name, value, current, done) -> {
                writes.add(value.orElseThrow());
                done.accept(MemberForm.Submission.APPLIED);
              },
              id -> reference.get().runAction(id),
              MemberPresentation.from(members),
              null,
              null);
      reference.set(form);
      try {
        assertNull(named(form, "field-floor", JTextField.class));
        assertInactiveRecordFieldsCanBeRemoved(form, writes);
        assertOnlyShapeCanBeAdded(form);
      } finally {
        form.dispose();
      }
    });
  }

  private static WorkspaceClient.Members conditionalLandform() {
    var reply =
        Json.parse(
            """
            {"compile":1,"snapshot":"%s","versions":{},"stale":false,
             "element":{"name":"berm","kind":"landform","component":"earthworks"},
             "members":[
              {"name":"shape","label":"Form","type":"CHOICE","presence":"optional",
               "words":["hill","bowl"],"choices":[{"word":"hill","label":"Rounded hill"}],
               "default":"hill","fields":null,"value":null,"range":null},
              {"name":"floor","label":"Bowl floor","type":"INTEGER","presence":"optional",
               "words":null,"fields":null,"value":null,"range":null,"coordinate":"y",
               "appliesWhen":{"member":"shape","words":["bowl"]}},
              {"name":"footprint","type":"POSITIONS","presence":"optional",
               "words":null,"fields":null,"value":[[0,0,0]],
               "range":{"start":{"line":1,"character":0},"end":{"line":2,"character":0}},
               "closedWhen":{"member":"shape","words":["hill","bowl"]}},
              {"name":"notes","type":"RECORDS","presence":"optional","words":null,
               "fields":[
                {"name":"mode","type":"CHOICE","presence":"optional","words":["hill","bowl"],"default":"hill"},
                {"name":"depth","type":"INTEGER","words":null,"presence":"optional",
                 "appliesWhen":{"member":"mode","words":["bowl"]}},
                {"name":"outline","type":"BOX","words":null,"presence":"optional",
                 "appliesWhen":{"member":"mode","words":["bowl"]}}],
               "value":[{"mode":"hill","depth":4,"outline":{"min":[0,0,0],"max":[1,0,1]}}],"range":{"start":{"line":1,"character":0},
               "end":{"line":2,"character":0}}}]}
            """
                .formatted("f".repeat(64)));
    var channel =
        new ServeChannel() {
          @Override
          public CompletableFuture<Object> request(String method, Map<String, Object> params) {
            assertEquals("ae/workspace/members", method);
            return CompletableFuture.completedFuture(reply);
          }

          @Override
          public boolean notify(String method, Map<String, Object> params, Object key) {
            return false;
          }

          @Override
          public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
            return () -> {};
          }
        };
    return new WorkspaceClient(channel).members("berm.ae", new WorkspaceEdit.Position(0, 0)).join();
  }

  private static void assertInactiveRecordFieldsCanBeRemoved(
      MemberForm form, List<MemberValue> writes) {
    var inactive = named(form, "field-notes-0-depth", JTextField.class);
    assertNotNull(inactive, "Written inactive fields remain visible");
    assertEquals("4", inactive.getText());
    assertFalse(inactive.isEnabled());
    assertNull(named(form, "shape-notes-0-outline", JComponent.class));
    var removeOutline = named(form, "remove-notes-0-outline", JButton.class);
    assertNotNull(removeOutline);
    removeOutline.doClick(0);
    var withoutOutline =
        assertInstanceOf(MemberValue.RecordsValue.class, writes.getFirst()).rows().getFirst();
    assertFalse(withoutOutline.containsKey("outline"));
    assertEquals(new MemberValue.IntegerValue(4), withoutOutline.get("depth"));
    var remove = named(form, "remove-notes-0-depth", JButton.class);
    assertEquals("Remove", remove.getText());
    remove.doClick(0);
    var record =
        assertInstanceOf(MemberValue.RecordsValue.class, writes.getLast()).rows().getFirst();
    assertFalse(record.containsKey("depth"));
    assertNull(named(form, "field-notes-0-depth", JTextField.class));
  }

  private static void assertOnlyShapeCanBeAdded(MemberForm form) {
    named(form, "addSetting", JButton.class).doClick(0);
    var choices = named(form, "unsetSettings", JList.class).getModel();
    assertEquals(
        List.of("shape"),
        IntStream.range(0, choices.getSize())
            .mapToObj(index -> ((Member) choices.getElementAt(index)).name())
            .toList());
  }

  @Test
  void wideFieldsStayCompactAndLockedValuesHaveNoEditAffordance() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.HIGH_CONTRAST);
      var form =
          new MemberForm(
              members(), List.of(), "Locked library", (m, v, c, d) -> fail(), id -> fail());
      var locked = named(form, "field-grade", JTextField.class);
      assertFalse(locked.isEnabled());
      assertEquals("1/6", locked.getText());
      assertNull(named(form, "addSetting", JButton.class));
      var edit = new MemberForm(members(), List.of(), null, (m, v, c, d) -> fail(), id -> fail());
      var field = named(edit, "field-grade", JTextField.class);
      edit.setSize(420, 280);
      layout(edit);
      int width = field.getWidth();
      assertTrue(width > 0);
      edit.setSize(1540, 800);
      layout(edit);
      assertTrue(field.getWidth() >= width);
      assertTrue(
          labels(edit).stream().anyMatch(text -> text != null && text.startsWith("2 points")));
    });
  }

  @Test
  void cancellingAnUnwrittenDraftNeverRunsARemoveOrSendsAnEdit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var member =
          new Member(
              "surface_slot", MemberType.SLOT, false, List.of(), List.of(), Optional.empty());
      var active = new AtomicReference<MemberForm>();
      var actions = new ArrayList<String>();
      var form =
          new MemberForm(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) -> fail("Cancel must not write the draft"),
              id -> {
                actions.add(id);
                active.get().runAction(id);
              });
      active.set(form);
      named(form, "addSetting", JButton.class).doClick(0);
      named(form, "settingSearch", JTextField.class)
          .getActionMap()
          .get("ENTER")
          .actionPerformed(null);
      var cancel = named(form, "remove-surface_slot--1", JButton.class);
      assertNotNull(cancel);
      assertEquals("Cancel", cancel.getText());
      assertFalse(form.canRunAction("inspector.removeSetting"));
      cancel.doClick(0);
      assertEquals(List.of("inspector.addSetting", "inspector.cancelSettingDraft"), actions);
      assertNull(named(form, "field-surface_slot", JTextField.class));
      form.dispose();
    });
  }

  @Test
  void pendingSiteSetupUsesProgressAndKeepsTheStagedValuesAfterFailure() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var member =
          new Member("count", MemberType.INTEGER, true, List.of(), List.of(), Optional.empty());
      var active = new AtomicReference<MemberForm>();
      var finish = new AtomicReference<Consumer<MemberForm.Submission>>();
      var form =
          MemberForm.siteSettings(
              List.of(member),
              List.of(),
              null,
              (name, value, current, done) -> fail("Required values are staged together"),
              id -> active.get().runAction(id),
              MemberPresentation::fallback,
              Map.of(),
              List.of(member),
              (values, current, done) -> {
                assertEquals(Map.of("count", new MemberValue.IntegerValue(3)), values);
                finish.set(done);
              });
      active.set(form);
      form.runAction("inspector.addSiteSetting");
      named(form, "field-count", JTextField.class).setText("3");
      form.runAction("inspector.saveRequiredSiteSettings");
      assertTrue(named(form, "requiredSiteSettingsProgress", JLabel.class).isVisible());
      assertFalse(named(form, "requiredSiteSettingsRefusal", JLabel.class).isVisible());
      finish.get().accept(MemberForm.Submission.NOT_APPLIED);
      assertFalse(named(form, "requiredSiteSettingsProgress", JLabel.class).isVisible());
      assertEquals("3", named(form, "field-count", JTextField.class).getText());
      assertTrue(form.canRunAction("inspector.saveRequiredSiteSettings"));
      form.dispose();
    });
  }

  private static void layout(Container c) {
    c.doLayout();
    for (var child : c.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private static List<String> labels(Component component) {
    var result = new ArrayList<String>();
    if (component instanceof JLabel label) result.add(label.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) result.addAll(labels(child));
    return result;
  }

  private static <T extends Component> T named(Component component, String name, Class<T> type) {
    if (name.equals(component.getName()) && type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name, type);
        if (found != null) return found;
      }
    return null;
  }

  private static List<AbstractButton> buttonsIn(Component component) {
    var result = new ArrayList<AbstractButton>();
    if (component instanceof AbstractButton button) result.add(button);
    if (component instanceof Container container)
      for (var child : container.getComponents()) result.addAll(buttonsIn(child));
    return result;
  }

  private static Prose prose(Component component, String text) {
    if (component instanceof Prose prose && text.equals(prose.getText())) return prose;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = prose(child, text);
        if (found != null) return found;
      }
    return null;
  }

  private static void assertWrappedDescription(Prose description, String text) {
    var metrics = description.getFontMetrics(description.getFont());
    assertEquals(text, description.getText());
    assertTrue(description.getWidth() < metrics.stringWidth(text));
    assertTrue(description.getHeight() > metrics.getHeight());
  }

  private static void assertNoteBelow(Component parent, Component control, Component note) {
    int controlBottom = SwingUtilities.convertPoint(control, 0, control.getHeight(), parent).y;
    int noteTop = SwingUtilities.convertPoint(note, 0, 0, parent).y;
    assertTrue(noteTop >= controlBottom + StudioTheme.px("space-4"));
  }

  private static FormRow findFormRow(Component component, String title) {
    if (component instanceof FormRow row && title.equals(row.label().getText())) return row;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = findFormRow(child, title);
        if (found != null) return found;
      }
    return null;
  }

  private static ShapeDrawing levelDrawing(Contributions.ReachableLevels reach) {
    return levelDrawing(() -> reach);
  }

  private static ShapeDrawing levelDrawing(Supplier<Contributions.ReachableLevels> answer) {
    return new ShapeDrawing() {
      @Override
      public void redraw(ElementShapes.ShapeId id) {}

      @Override
      public void add(String member) {}

      @Override
      public String pickReason(ElementShapes.ShapeId id) {
        return null;
      }

      @Override
      public String addReason(String member) {
        return null;
      }

      @Override
      public void pickLevel(ElementShapes.LevelId id) {}

      @Override
      public String pickLevelReason(ElementShapes.LevelId id) {
        return null;
      }

      @Override
      public LevelCheck reachableLevels(ElementShapes.LevelId id) {
        return new ShapeDrawing.LevelCheck(true, answer.get());
      }

      @Override
      public void changeHeight(ElementShapes.ShapeId id) {}

      @Override
      public String changeHeightReason(ElementShapes.ShapeId id) {
        return null;
      }

      @Override
      public void addPoint(ElementShapes.ShapeId id) {}

      @Override
      public String addPointReason(ElementShapes.ShapeId id) {
        return null;
      }
    };
  }

  /// Escape as the field's own key binding takes it.
  private static void escape(JTextField field) {
    var key = KeyStroke.getKeyStroke("ESCAPE");
    var action = field.getActionMap().get(field.getInputMap().get(key));
    assertTrue(action.isEnabled(), "Escape has something to give back");
    action.actionPerformed(new ActionEvent(field, 0, null));
  }
}
