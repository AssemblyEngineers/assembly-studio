package org.assemblyengine.studio.ui.kit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.accessibility.AccessibleRole;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JRadioButton;
import javax.swing.JRootPane;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicPopupMenuUI;
import org.assemblyengine.studio.forms.EarthworkFixture;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.ExtensionUiFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

final class KitControlsTest {
  @Test
  void numbersCommitAndRestore() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new NumberField("Pad level", -60, "blocks");
      field.setRange(-64, -56);
      var submitted = new AtomicLong();
      field.onCommit(submitted::set);
      field.input().setText("-64+3");
      field.input().postActionEvent();
      assertEquals(-61, submitted.get());
      field.input().setText("-52");
      field.commit();
      assertEquals("-52", field.input().getText());
      assertNotNull(field.invalidMessage());
      field.input().getActionMap().get("restore").actionPerformed(new ActionEvent(field, 0, ""));
      assertEquals("-60", field.input().getText());
      field.input().getActionMap().get("stepUpFour").actionPerformed(new ActionEvent(field, 0, ""));
      assertEquals("-56", field.input().getText());
      assertEquals("Pad level", field.input().getAccessibleContext().getAccessibleName());
    });
  }

  @Test
  void escapeRestoresPendingSubmissionBeforeCancellingAfterRelayout() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var original = NumberField.ratio("Cut slope", "1/3", "rise/run");
      var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
      original.onRatioCommit(value -> original.setPending(true));
      original.cancelPendingSave(() -> cancelled.set(true));
      original.input().setText("3/4");
      original.commit();

      var replacement = NumberField.ratio("Cut slope", "1/3", "rise/run");
      replacement.input().setText(original.input().getText());
      replacement.copyPendingFrom(original);
      replacement.input().setText("4/5");
      var escape = replacement.input().getActionMap().get("restore");
      escape.actionPerformed(new ActionEvent(replacement, 0, ""));
      assertEquals("3/4", replacement.input().getText());
      assertFalse(cancelled.get());
      escape.actionPerformed(new ActionEvent(replacement, 0, ""));
      assertTrue(cancelled.get());
    });
  }

  @Test
  void ratiosKeepExactEngineSpellings() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = NumberField.ratio("Slope", "-0.50", "rise/run");
      var submitted = new java.util.ArrayList<String>();
      field.onRatioCommit(submitted::add);
      for (var spelling : List.of("1.50", "-2/6", "0")) {
        field.input().setText(spelling);
        field.commit();
        field.setRatio(spelling);
      }
      assertEquals(List.of("1.50", "-2/6", "0"), submitted);
      field.input().setText("1/0");
      field.commit();
      assertNotNull(field.invalidMessage());
      assertEquals(List.of("1.50", "-2/6", "0"), submitted);
    });
  }

  @Test
  void aRangeRefreshUsesTheCurrentExplanationWithoutSubmittingTheDraft() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new NumberField("Count", 3, "blocks");
      var submissions = new ArrayList<Long>();
      field.onCommit(submissions::add);
      field.setRangeValidation(new NumberField.WholeRange(0, 5), text -> "The limit is 5.");
      field.input().setText("3 + 3");
      field.commit();
      assertEquals("The limit is 5.", field.invalidMessage());

      field.setRangeValidation(new NumberField.WholeRange(0, 4), text -> "The limit is 4.");
      assertEquals("The limit is 4.", field.invalidMessage());
      field.setRangeValidation(new NumberField.WholeRange(0, 6), text -> null);
      assertNull(field.invalidMessage());
      assertNull(field.input().getClientProperty("JComponent.outline"));
      assertEquals("3 + 3", field.input().getText());
      assertTrue(submissions.isEmpty());

      field.commit();
      assertEquals(List.of(6L), submissions);
    });
  }

  @Test
  void aRangeRefreshKeepsAnIndependentSaveRefusal() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new NumberField("Count", 3, "blocks");
      field.setRange(0, 5);
      field.onCommit(value -> field.setInvalidMessage("The design changed."));
      field.input().setText("4");
      field.commit();

      field.setRangeValidation(new NumberField.WholeRange(0, 2), text -> "The limit is 2.");
      assertEquals("The design changed.", field.invalidMessage());
      assertEquals("error", field.input().getClientProperty("JComponent.outline"));
      assertEquals("4", field.input().getText());
      assertTrue(
          field
              .input()
              .getAccessibleContext()
              .getAccessibleDescription()
              .contains("The design changed."));
    });
  }

  @Test
  void ratioRangeChangesOnlyRecheckRangeRefusals() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = NumberField.ratio("Slope", "1/3", "rise/run");
      var submissions = new java.util.ArrayList<String>();
      field.onRatioCommit(submissions::add);
      field.setRatioRange("0", "1/2");
      field.input().setText("6/8");
      field.commit();
      assertEquals("Enter a value from 0/1 to 1/2.", field.invalidMessage());

      field.setRatioRange("0", "2/3");
      assertEquals("Enter a value from 0/1 to 2/3.", field.invalidMessage());
      field.setRatioRange("0", "3/4");
      assertNull(field.invalidMessage());
      assertNull(field.input().getClientProperty("JComponent.outline"));
      assertEquals("6/8", field.input().getText());
      assertTrue(submissions.isEmpty());

      field.input().setText("1/0");
      field.commit();
      String parseError = field.invalidMessage();
      assertNotNull(parseError);
      field.clearRange();
      assertEquals(parseError, field.invalidMessage());
      assertEquals("error", field.input().getClientProperty("JComponent.outline"));
      assertTrue(
          field.input().getAccessibleContext().getAccessibleDescription().contains(parseError));
      assertEquals("1/0", field.input().getText());
      assertTrue(submissions.isEmpty());
    });
  }

  @Test
  void blockRatiosUseRiseRunInTheField() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = NumberField.ratio("Cut slope", "1/3", "blocks per block");
      var suffix = (JLabel) field.input().getClientProperty("JTextField.trailingComponent");
      assertNotNull(suffix);
      assertEquals("rise/run", suffix.getText());
    });
  }

  @Test
  void ratiosValidateStepScrubAndRestore() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = NumberField.ratio("Cut slope", "1/3", "rise/run");
      field.setRatioRange("0/1", "3/1");
      var source = new ValueSource(field, ValueSource.Source.SITE, () -> {});
      var submitted = new AtomicReference<String>();
      field.onRatioCommit(submitted::set);
      field.input().setText("1/0");
      field.commit();
      assertEquals("1/0", field.input().getText());
      assertNotNull(field.invalidMessage());
      field.restore();
      assertEquals("1/3", field.input().getText());
      assertEquals(ValueSource.Source.SITE, source.source());
      field.input().getActionMap().get("stepUpFour").actionPerformed(new ActionEvent(field, 0, ""));
      assertEquals("5/3", field.input().getText());
      field.commit();
      assertEquals("5/3", submitted.get());
      field.setRatio("5/3");
      var label = new javax.swing.JLabel("Cut slope");
      field.setScrubHandle(label);
      int step = StudioTheme.px("scrub-step");
      label.dispatchEvent(
          new java.awt.event.MouseEvent(
              label,
              java.awt.event.MouseEvent.MOUSE_PRESSED,
              0,
              0,
              0,
              0,
              100,
              0,
              1,
              false,
              java.awt.event.MouseEvent.BUTTON1));
      label.dispatchEvent(
          new java.awt.event.MouseEvent(
              label,
              java.awt.event.MouseEvent.MOUSE_DRAGGED,
              0,
              java.awt.event.MouseEvent.BUTTON1_DOWN_MASK,
              0,
              0,
              100 + step * 2,
              0,
              0,
              false,
              java.awt.event.MouseEvent.NOBUTTON));
      label.dispatchEvent(
          new java.awt.event.MouseEvent(
              label,
              java.awt.event.MouseEvent.MOUSE_RELEASED,
              0,
              0,
              0,
              0,
              100 + step * 2,
              0,
              1,
              false,
              java.awt.event.MouseEvent.BUTTON1));
      assertEquals("7/3", submitted.get());
      assertEquals("Cut slope", field.input().getAccessibleContext().getAccessibleName());
    });
  }

  @Test
  void unchangedOrAlreadySubmittedEditsAreNotSavedTwice() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new NumberField("Pad level", -60, "blocks");
      var submissions = new java.util.ArrayList<Long>();
      field.onCommit(submissions::add);
      field.commit();
      assertTrue(submissions.isEmpty());
      field.input().setText("-59");
      field.commit();
      field.commit();
      assertEquals(List.of(-59L), submissions);
      field.setInvalidMessage("The edit was refused.");
      field.commit();
      assertEquals(List.of(-59L, -59L), submissions);
    });
  }

  @Test
  void scrubUsesTokenStepAndCommitsOnRelease() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new NumberField("Pad level", -60, "blocks");
      field.setRange(-64, -56);
      var handle = new javax.swing.JLabel("Pad level");
      field.setScrubHandle(handle);
      var submitted = new AtomicLong(Long.MIN_VALUE);
      field.onCommit(submitted::set);
      int step = StudioTheme.px("scrub-step");
      handle.dispatchEvent(
          new java.awt.event.MouseEvent(
              handle,
              java.awt.event.MouseEvent.MOUSE_PRESSED,
              0,
              0,
              0,
              0,
              100,
              0,
              1,
              false,
              java.awt.event.MouseEvent.BUTTON1));
      handle.dispatchEvent(
          new java.awt.event.MouseEvent(
              handle,
              java.awt.event.MouseEvent.MOUSE_DRAGGED,
              0,
              java.awt.event.MouseEvent.BUTTON1_DOWN_MASK,
              0,
              0,
              100 + step * 2,
              0,
              0,
              false,
              java.awt.event.MouseEvent.NOBUTTON));
      assertEquals("-58", field.input().getText());
      assertEquals(Long.MIN_VALUE, submitted.get());
      handle.dispatchEvent(
          new java.awt.event.MouseEvent(
              handle,
              java.awt.event.MouseEvent.MOUSE_RELEASED,
              0,
              0,
              0,
              0,
              100 + step * 2,
              0,
              1,
              false,
              java.awt.event.MouseEvent.BUTTON1));
      assertEquals(-58, submitted.get());
    });
  }

  /// Min and Max are words of different widths; their coordinates still start in one column.
  @ParameterizedTest
  @CsvSource({"false", "true"})
  void boxCornersStartInOneColumn(boolean readOnly) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var box =
          new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
      if (readOnly) box.setDisabledReason("Studio is reading the design file.");
      box.setSize(320, box.getPreferredSize().height);
      layout(box);
      int min = SwingUtilities.convertPoint(box.minimum(), 0, 0, box).x;
      int max = SwingUtilities.convertPoint(box.maximum(), 0, 0, box).x;
      assertEquals(min, max, "Min and Max fields start at the same x");
    });
  }

  @Test
  void boxRejectsMaximumBelowAcceptedMinimum() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var box =
          new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
      var result = new AtomicReference<BoxField.Point>();
      box.onCommit((min, max) -> result.set(max));
      box.maximum().axis(0).input().setText("2");
      box.maximum().axis(0).commit();
      assertNull(result.get());
      assertEquals("Max X must be 4 or more.", box.maximum().axis(0).invalidMessage());
      box.maximum().axis(0).input().setText("12");
      box.maximum().axis(0).commit();
      assertEquals(12, result.get().x());
    });
  }

  @Test
  void boxCorrectsTheSubmittedMinimumWithoutIncludingOtherDrafts() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var acceptedMin = new BoxField.Point(34, 66, 99);
      var acceptedMax = new BoxField.Point(34, 69, 99);
      var box = new BoxField("Box", acceptedMin, acceptedMax);
      var minY = box.minimum().axis(1);
      var maxY = box.maximum().axis(1);
      var commits = new AtomicInteger();
      box.onCommit((min, max) -> {
        assertEquals(acceptedMax, min);
        assertEquals(acceptedMax, max);
        commits.incrementAndGet();
      });

      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var previousOwner = previous.getFocusOwner();
      var focus =
          new DefaultKeyboardFocusManager() {
            void assign(Component component) {
              setGlobalFocusOwner(component);
            }
          };
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      try {
        maxY.input().setText("75");
        focus.assign(minY.input());
        minY.input().setText("74");
        minY.input().postActionEvent();
        assertEquals("Min Y must be 69 or less.", minY.invalidMessage());
        assertNull(maxY.invalidMessage());
        assertTrue(minY.input().isFocusOwner());
        assertEquals("74", minY.input().getText());
        assertEquals(66, minY.value());
        assertEquals(acceptedMin, box.minimumValue());
        assertEquals(acceptedMax, box.maximumValue());
        assertEquals("1 × 4 × 1", box.sizeText());
        assertEquals(0, commits.get());

        focus.assign(maxY.input());
        maxY.input().postActionEvent();
        assertEquals(0, commits.get());
        focus.assign(minY.input());
        minY.input().setText("69");
        minY.input().postActionEvent();
        minY.input().postActionEvent();
        assertEquals(1, commits.get());
        assertNull(minY.invalidMessage());
        assertEquals("75", maxY.input().getText());
      } finally {
        focus.assign(previousOwner);
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
  }

  @Test
  void interruptedCornerScrubKeepsTheDraftButCannotSubmitOnRelease() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var box =
          new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
      var axis = box.maximum().axis(0);
      var handle = new JLabel("X");
      axis.setScrubHandle(handle);
      var submissions = new ArrayList<BoxField.Point>();
      box.onCommit((low, high) -> submissions.add(high));
      scrub(handle, MouseEvent.MOUSE_PRESSED, 100);
      int dragged = 100 + 2 * StudioTheme.px("scrub-step");
      scrub(handle, MouseEvent.MOUSE_DRAGGED, dragged);
      assertEquals("12", axis.input().getText());
      box.setPending(true);
      scrub(handle, MouseEvent.MOUSE_DRAGGED, dragged * 2);
      box.setPending(false);
      scrub(handle, MouseEvent.MOUSE_RELEASED, dragged);
      assertTrue(submissions.isEmpty());
      assertEquals("12", axis.input().getText());
      axis.input().postActionEvent();
      assertEquals(List.of(new BoxField.Point(12, -56, 10)), submissions);
    });
  }

  private static void scrub(JLabel handle, int event, int screenX) {
    boolean dragging = event == MouseEvent.MOUSE_DRAGGED;
    handle.dispatchEvent(
        new MouseEvent(
            handle,
            event,
            0,
            dragging ? MouseEvent.BUTTON1_DOWN_MASK : 0,
            0,
            0,
            screenX,
            0,
            dragging ? 0 : 1,
            false,
            dragging ? MouseEvent.NOBUTTON : MouseEvent.BUTTON1));
  }

  @Test
  void choiceIsAccessibleAndUsesArrows() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var choice =
          new SegmentedChoice<>(
              "Clear",
              List.of(
                  new SegmentedChoice.Option<>("changed", "Changed", "Changes only."),
                  new SegmentedChoice.Option<>("all", "All", "Everything.")),
              "changed");
      var selected = new AtomicReference<String>();
      choice.onCommit(selected::set);
      assertEquals(AccessibleRole.GROUP_BOX, choice.getAccessibleContext().getAccessibleRole());
      var track = (javax.swing.JPanel) choice.getComponent(0);
      var first = (javax.swing.JToggleButton) track.getComponent(0);
      assertEquals(AccessibleRole.RADIO_BUTTON, first.getAccessibleContext().getAccessibleRole());
      first.getActionMap().get("RIGHT").actionPerformed(new ActionEvent(first, 0, ""));
      assertEquals("all", selected.get());
      choice.setPending(true);
      assertTrue(first.isEnabled());
      first.doClick();
      assertEquals("all", choice.value());
      assertEquals("all", selected.get());
    });
  }

  @Test
  void disabledSegmentsAndInterruptedPressesCannotSelectAnOption() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var choice =
          new SegmentedChoice<>(
              "Clear",
              List.of(
                  new SegmentedChoice.Option<>("changed", "Changed", "Changes only."),
                  new SegmentedChoice.Option<>("all", "All", "Everything.")),
              "changed");
      var submissions = new ArrayList<String>();
      choice.onCommit(submissions::add);
      var first = choice.focusTarget();
      var second = (JToggleButton) first.getParent().getComponent(1);
      choice.setDisabledReason("Editing is unavailable.");
      invoke(first, "RIGHT");
      choice.setDisabledReason(null);
      var actions = new AtomicInteger();
      for (var button : List.of(first, second)) {
        button.addActionListener(event -> actions.incrementAndGet());
        var press = button.getModel();
        press.setArmed(true);
        press.setPressed(true);
        choice.setPending(true);
        assertFalse(press.isArmed());
        assertFalse(press.isPressed());
        assertTrue(first.isSelected());
        assertFalse(second.isSelected());
        choice.setValue("all");
        choice.setPending(false);
        press.setPressed(false);
        assertEquals("all", choice.value());
        assertTrue(second.isSelected());
        assertTrue(submissions.isEmpty());
        choice.setValue("changed");
      }
      assertEquals(0, actions.get());
      second.doClick(0);
      assertEquals(List.of("all"), submissions);
    });
  }

  @ParameterizedTest
  @CsvSource({"false, all", "true, changed"})
  void aHeldSpaceCannotSelectAnUnselectedSegmentAfterSaving(boolean mixed, String expectedValue)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var choice = clearChoice();
      choice.setMixed(mixed);
      var first = (JRadioButton) choice.focusTarget();
      var second = (JRadioButton) first.getParent().getComponent(1);
      var target = mixed ? first : second;
      var actions = new AtomicInteger();
      var submissions = new ArrayList<String>();
      target.addActionListener(event -> actions.incrementAndGet());
      choice.onCommit(submissions::add);

      space(target, KeyEvent.KEY_PRESSED);
      assertTrue(target.getModel().isPressed());
      assertFalse(target.isSelected());
      choice.setPending(true);
      choice.setPending(false);
      space(target, KeyEvent.KEY_PRESSED);
      space(target, KeyEvent.KEY_RELEASED);

      assertEquals(mixed ? null : "changed", choice.value());
      assertEquals(!mixed, first.isSelected());
      assertFalse(second.isSelected());
      assertEquals(0, actions.get());
      assertTrue(submissions.isEmpty());

      space(target, KeyEvent.KEY_PRESSED);
      space(target, KeyEvent.KEY_RELEASED);
      assertEquals(expectedValue, choice.value());
      assertTrue(target.isSelected());
      assertEquals(1, actions.get());
      assertEquals(List.of(expectedValue), submissions);
    });
  }

  @Test
  void movingFocusWhileSpaceIsHeldDoesNotCommitTheNewSegmentAfterSaving() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var choice = clearChoice();
      var root = new JRootPane();
      root.getContentPane().add(choice);
      var first = choice.focusTarget();
      var second = (JRadioButton) first.getParent().getComponent(1);
      var submissions = new ArrayList<String>();
      choice.onCommit(submissions::add);
      var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager();

      dispatchSpace(focus, first, KeyEvent.KEY_PRESSED);
      assertTrue(first.getModel().isArmed());
      choice.setPending(true);
      choice.setValue("all");
      focus.redispatchEvent(first, new FocusEvent(first, FocusEvent.FOCUS_LOST, false, second));
      focus.redispatchEvent(second, new FocusEvent(second, FocusEvent.FOCUS_GAINED, false, first));
      choice.setPending(false);

      dispatchSpace(focus, second, KeyEvent.KEY_PRESSED);
      assertFalse(second.getModel().isArmed());
      dispatchSpace(focus, second, KeyEvent.KEY_RELEASED);
      assertEquals("all", choice.value());
      assertTrue(submissions.isEmpty());

      dispatchSpace(focus, second, KeyEvent.KEY_PRESSED);
      dispatchSpace(focus, second, KeyEvent.KEY_RELEASED);
      assertEquals(List.of("all"), submissions);
    });
  }

  @Test
  void losingFocusCancelsAPressedSegmentBeforeSwingReleasesIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var choice = clearChoice();
      choice.setMixed(true);
      var segment = (JRadioButton) choice.focusTarget();
      var submissions = new ArrayList<String>();
      choice.onCommit(submissions::add);
      var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var other = new JPanel();

      space(segment, KeyEvent.KEY_PRESSED);
      assertTrue(segment.getModel().isArmed());
      focus.redispatchEvent(segment, new FocusEvent(segment, FocusEvent.FOCUS_LOST, false, other));
      assertFalse(segment.getModel().isPressed());
      assertFalse(segment.getModel().isArmed());
      assertFalse(segment.isSelected());
      assertNull(choice.value());
      assertTrue(submissions.isEmpty());

      focus.redispatchEvent(
          segment, new FocusEvent(segment, FocusEvent.FOCUS_GAINED, false, other));
      space(segment, KeyEvent.KEY_PRESSED);
      space(segment, KeyEvent.KEY_RELEASED);
      assertTrue(segment.isSelected());
      assertEquals(List.of("changed"), submissions);
    });
  }

  private static SegmentedChoice<String> clearChoice() {
    return new SegmentedChoice<>(
        "Clear",
        List.of(
            new SegmentedChoice.Option<>("changed", "Changed", "Changes only."),
            new SegmentedChoice.Option<>("all", "All", "Everything.")),
        "changed");
  }

  private static void space(JRadioButton button, int event) {
    assertTrue(
        SwingUtilities.processKeyBindings(
            new KeyEvent(button, event, 0, 0, KeyEvent.VK_SPACE, ' ')));
  }

  private static void dispatchSpace(KeyboardFocusManager focus, JToggleButton button, int event) {
    focus.redispatchEvent(button, new KeyEvent(button, event, 0, 0, KeyEvent.VK_SPACE, ' '));
  }

  @Test
  void anInterruptedTilePressCannotSelectAPicture() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var picker =
          new PicturePicker(
              "Cover",
              List.of(
                  new PicturePicker.Choice("stone", "Stone", java.util.Optional.empty()),
                  new PicturePicker.Choice("grass", "Grass", java.util.Optional.empty())),
              "stone");
      var submissions = new ArrayList<String>();
      picker.onCommit(submissions::add);
      var tile = (JToggleButton) picker.focusTarget().getParent().getComponent(1);
      var press = tile.getModel();
      press.setArmed(true);
      press.setPressed(true);
      picker.setPending(true);
      picker.setPending(false);
      press.setPressed(false);
      assertEquals("stone", picker.value());
      assertTrue(submissions.isEmpty());
      tile.doClick(0);
      assertEquals(List.of("grass"), submissions);
    });
  }

  @Test
  void resetCallsOwner() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var reset = new java.util.concurrent.atomic.AtomicBoolean();
      var source =
          new ValueSource(
              new NumberField("Slope", 1, ""), ValueSource.Source.HERE, () -> reset.set(true));
      for (var component : source.getComponents())
        if (component instanceof javax.swing.JButton button) button.doClick();
      assertTrue(reset.get());
    });
  }

  @Test
  void resetRequiresAnEnabledLocalOverrideAndAFreshPress() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var calls = new AtomicInteger();
      var source =
          new ValueSource(
              new NumberField("Slope", 1, ""), ValueSource.Source.HERE, calls::incrementAndGet);
      var button = (JButton) source.getComponent(1);
      var press = button.getModel();
      press.setArmed(true);
      press.setPressed(true);
      source.setSource(ValueSource.Source.SITE);
      button.getActionListeners()[0].actionPerformed(new ActionEvent(button, 0, ""));
      source.setSource(ValueSource.Source.HERE);
      press.setPressed(false);
      source.setResetEnabled(false);
      button.getActionListeners()[0].actionPerformed(new ActionEvent(button, 0, ""));
      assertEquals(0, calls.get());
      source.setResetEnabled(true);
      button.doClick(0);
      assertEquals(1, calls.get());
    });
  }

  @Test
  void inheritedAssemblyValuesNameTheirOriginAndResetForAccessibility() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new javax.swing.JTextField();
      var source = new ValueSource(field, ValueSource.Source.SITE, () -> {}, true);
      assertEquals("Assembly", ((JLabel) source.getComponent(0)).getText());
      assertEquals(
          "Inherited from assembly settings.",
          field.getAccessibleContext().getAccessibleDescription());
      source.setSource(ValueSource.Source.HERE);
      source.setSiteValueDescription("7");
      var reset = (JButton) source.getComponent(1);
      assertEquals("Reset to assembly value 7", reset.getAccessibleContext().getAccessibleName());
      assertEquals("Reset to assembly value 7", reset.getToolTipText());
    });
  }

  @Test
  void inheritedSourceTracksTypingAndEscape() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new NumberField("Pad level", -60, "blocks");
      var source = new ValueSource(field, ValueSource.Source.SITE, () -> {});
      JLabel site = null;
      javax.swing.JButton reset = null;
      for (var component : source.getComponents()) {
        if (component instanceof JLabel label && "Site".equals(label.getText())) site = label;
        if (component instanceof javax.swing.JButton button) reset = button;
      }
      assertNotNull(site);
      assertNotNull(site.getIcon());
      assertNotNull(reset);
      assertTrue(field.input().getAccessibleContext().getAccessibleDescription().contains("site"));
      field.input().setText("-59");
      assertEquals(ValueSource.Source.HERE, source.source());
      assertTrue(reset.isVisible());
      field.restore();
      assertEquals("-60", field.input().getText());
      assertEquals(ValueSource.Source.SITE, source.source());
      field.input().setText("-58");
      field.setValue(-58);
      field.restore();
      assertEquals(ValueSource.Source.HERE, source.source());
    });
  }

  @Test
  void referencesRemoveWithoutLosingOtherEntriesAndCancelPicking() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var refs = new ReferenceList("Landforms to fit");
      var first = new ReferenceList.Reference("berm", "landform", "", false);
      var missing = new ReferenceList.Reference("old", "landform", "", true);
      refs.setReferences(List.of(first, missing));
      var changed = new AtomicReference<List<ReferenceList.Reference>>();
      refs.onCommit(changed::set);
      var list = refs.listControl();
      assertEquals("Landforms to fit", list.getAccessibleContext().getAccessibleName());
      assertEquals(2, list.getVisibleRowCount());
      assertEquals("Pick an element.", ((JLabel) refs.pickBanner().getComponent(0)).getText());
      var layers = (org.assemblyengine.studio.ui.StudioLayers) list.getParent();
      javax.swing.JButton remove = null;
      for (var component : layers.getComponents())
        if (component instanceof javax.swing.JButton button) remove = button;
      assertNotNull(remove);
      assertTrue(remove.isVisible());
      assertEquals("Remove old", remove.getAccessibleContext().getAccessibleName());
      remove.doClick();
      assertEquals(List.of(first), changed.get());
      list.setSelectedIndex(1);
      list.getActionMap()
          .get("inspector.removeReference")
          .actionPerformed(new ActionEvent(list, 0, ""));
      assertEquals(List.of(first), changed.get());
      var picking = new java.util.ArrayList<Boolean>();
      refs.onPick(picking::add);
      refs.setPicking(true);
      assertTrue(refs.pickBanner().isVisible());
      refs.pickBanner()
          .getActionMap()
          .get("inspector.cancelPick")
          .actionPerformed(new ActionEvent(refs, 0, ""));
      assertEquals(List.of(true, false), picking);
      assertFalse(refs.pickBanner().isVisible());
      refs.setReferences(List.of(first));
      assertEquals(1, list.getVisibleRowCount());
      var picked = new ReferenceList.Reference("ridge", "landform", "", false);
      refs.setPicking(true);
      refs.acceptPicked(picked);
      assertEquals(List.of(first, picked), changed.get());
      assertEquals(List.of(true, false, true, false), picking);
      assertFalse(refs.pickBanner().isVisible());
    });
  }

  @Test
  void referenceSearchWritesLocalNamesAndPreservesUnknownNames() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var member =
          new Member(
              "type",
              MemberType.ELEMENT,
              true,
              List.of(),
              List.of(),
              Optional.of(EarthworkFixture.written(new MemberValue.TextValue("arch"))));
      var references =
          new MemberForm.References(
              List.of("other.arch", "other.yard.wall", "yard.arch", "yard.wall", "yard.beam"),
              Map.of(),
              MemberForm.SettingPictures.NONE,
              null,
              null,
              Map.of("yard.arch", "arch", "yard.wall", "wall", "yard.beam", "beam"));
      var writes = new ArrayList<Optional<MemberValue>>();
      var form =
          MemberForm.elementSettings(
              List.of(member),
              references,
              null,
              (name, value, current, done) -> {
                writes.add(value);
                done.accept(MemberForm.Submission.APPLIED);
              },
              action -> {},
              MemberPresentation::fallback,
              null,
              null,
              null,
              new MemberForm.ElementControls(
                  null, null, null, null, () -> null, null, null, MemberForm.EditAvailability.ALL),
              null);
      try {
        var list = (ReferenceList) ExtensionUiFixture.named(form, "field-type");
        for (var name :
            List.of("yard.wall", "arch", "other.arch", "yard.beam", "other.wall", "missing")) {
          var search = (JTextField) list.createSearchPopup().getClientProperty("kit.search");
          search.setText(name);
          invoke(search, "accept");
        }
        assertEquals(
            List.of("wall", "arch", "other.arch", "beam", "other.wall", "missing"),
            writes.stream()
                .map(value -> ((MemberValue.TextValue) value.orElseThrow()).text())
                .toList());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void referenceSearchFiltersAndEnterAddsTheMatchingElement() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var refs = new ReferenceList("Landforms to fit");
      var berm = new ReferenceList.Reference("berm", "landform", "grade.ae", false);
      var ridge = new ReferenceList.Reference("ridge_north", "landform", "grade.ae", false);
      refs.setCandidates(List.of(berm, ridge));
      var submitted = new AtomicReference<List<ReferenceList.Reference>>();
      refs.onCommit(submitted::set);
      var popup = refs.createSearchPopup();
      var search = (javax.swing.JTextField) popup.getClientProperty("kit.search");
      search.setText("ridge");
      search.getActionMap().get("accept").actionPerformed(new ActionEvent(search, 0, ""));
      assertEquals(List.of(ridge), submitted.get());
      var nextSearch = (JTextField) refs.createSearchPopup().getClientProperty("kit.search");
      nextSearch.setText("outside_site");
      invoke(nextSearch, "accept");
      assertEquals(
          List.of(new ReferenceList.Reference("outside_site", "", "", true)), submitted.get());
    });
  }

  @Test
  void referenceSearchFromBeforeDisableCannotSubmitAfterReenable() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var refs = new ReferenceList("Landforms to fit");
      var ridge = new ReferenceList.Reference("ridge", "landform", "", false);
      refs.setCandidates(List.of(ridge));
      var submitted = new ArrayList<List<ReferenceList.Reference>>();
      refs.onCommit(submitted::add);
      var old = refs.createSearchPopup();
      var search = (JTextField) old.getClientProperty("kit.search");
      showWithoutWindow(old);
      refs.setDisabledReason("Editing is unavailable.");
      assertFalse(old.isVisible());
      invoke(search, "accept");
      refs.setDisabledReason(null);
      invoke(search, "accept");
      assertTrue(submitted.isEmpty());
      var fresh = (JTextField) refs.createSearchPopup().getClientProperty("kit.search");
      invoke(fresh, "accept");
      assertEquals(List.of(List.of(ridge)), submitted);
    });
  }

  @Test
  void popupsRespectAnchorWidthAndWrapLongOptions() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      String longDescription =
          "A long description with details that need to remain readable without truncation.";
      var menu =
          new DescribedMenu<>(
              "Replanting",
              List.of(new DescribedMenu.Option<>("one", "Option", longDescription)),
              "one");
      int anchor = StudioTheme.px("inspector-label-max-width") * 2;
      menu.combo().setSize(anchor, StudioTheme.px("control-height-compact"));
      var popup = menu.createOptionsPopup();
      assertTrue(popup.getPreferredSize().width >= anchor);
      assertPopupFits(popup);
      menu.combo().setSize(0, StudioTheme.px("control-height-compact"));
      assertPopupFits(menu.createOptionsPopup());
      var metrics = menu.combo().getFontMetrics(StudioTheme.font("ui-small"));
      int available = StudioTheme.px("inspector-label-max-width");
      String wrapped = PopupText.wrap(longDescription, metrics, available);
      assertTrue(wrapped.contains("<br>"));
      for (String line : wrapped.split("<br>")) assertTrue(metrics.stringWidth(line) <= available);
      var shortMenu =
          new DescribedMenu<>(
              "Replanting",
              List.of(
                  new DescribedMenu.Option<>(
                      "none", "Do not replant", "Leaves cleared ground bare."),
                  new DescribedMenu.Option<>(
                      "match", "Match nearby ground", "Plants what grows nearby.")),
              "none");
      assertPopupFits(shortMenu.createOptionsPopup());
      var refs = new ReferenceList("Landforms");
      refs.setSize(anchor, StudioTheme.px("control-height"));
      refs.setCandidates(
          List.of(new ReferenceList.Reference("ridge", "landform", longDescription, false)));
      var referencePopup = refs.createSearchPopup();
      assertTrue(referencePopup.getPreferredSize().width >= anchor);
      assertPopupFits(referencePopup);
    });
  }

  @Test
  void describedMenuSearchKeepsSelectionUntilEnter() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var menu =
          new DescribedMenu<>(
              "Replanting",
              List.of(
                  new DescribedMenu.Option<>("none", "Do not replant", "Leaves ground bare."),
                  new DescribedMenu.Option<>(
                      "match", "Match nearby ground", "Plants nearby vegetation.")),
              "none");
      var chosen = new AtomicReference<String>();
      menu.onCommit(chosen::set);
      menu.setSearchable(true);
      var popup = menu.createOptionsPopup();
      var search = (javax.swing.JTextField) popup.getClientProperty("kit.focus");
      search.setText("nearby");
      assertNull(chosen.get());
      search.getActionMap().get("ENTER").actionPerformed(new ActionEvent(search, 0, ""));
      assertEquals("match", chosen.get());
      var cancelled = menu.createOptionsPopup();
      var nextSearch = (javax.swing.JTextField) cancelled.getClientProperty("kit.focus");
      nextSearch.setText("do not");
      nextSearch.getActionMap().get("ESCAPE").actionPerformed(new ActionEvent(nextSearch, 0, ""));
      assertEquals("match", chosen.get());
    });
  }

  @Test
  void menuPopupFromBeforeSaveCannotSelectAfterSave() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var menu =
          new DescribedMenu<>(
              "Replanting",
              List.of(
                  new DescribedMenu.Option<>("none", "Do not replant", "Leaves ground bare."),
                  new DescribedMenu.Option<>("match", "Match nearby ground", "Plants vegetation.")),
              "none");
      var submissions = new ArrayList<String>();
      menu.onCommit(submissions::add);
      menu.setSearchable(true);
      var old = menu.createOptionsPopup();
      var search = (JTextField) old.getClientProperty("kit.focus");
      search.setText("nearby");
      showWithoutWindow(old);
      menu.setPending(true);
      assertFalse(old.isVisible());
      invoke(search, "ENTER");
      menu.combo().setSelectedIndex(1);
      menu.setPending(false);
      invoke(search, "ENTER");
      assertEquals(0, menu.combo().getSelectedIndex());
      assertTrue(submissions.isEmpty());
      var fresh = (JTextField) menu.createOptionsPopup().getClientProperty("kit.focus");
      fresh.setText("nearby");
      invoke(fresh, "ENTER");
      assertEquals(List.of("match"), submissions);
    });
  }

  private static void invoke(JComponent component, String action) {
    component.getActionMap().get(action).actionPerformed(new ActionEvent(component, 0, ""));
  }

  private static void showWithoutWindow(JPopupMenu popup) {
    // FlatLaf places popups against a physical screen. Exercise Swing's popup lifecycle headless.
    popup.setUI(new BasicPopupMenuUI());
    popup.setVisible(true);
    assertTrue(popup.isVisible());
  }

  private static void assertPopupFits(javax.swing.JPopupMenu popup) {
    popup.setSize(popup.getPreferredSize());
    layout(popup);
    var panel = (java.awt.Container) popup.getComponent(0);
    javax.swing.JScrollPane scroll = null;
    for (var child : panel.getComponents())
      if (child instanceof javax.swing.JScrollPane found) scroll = found;
    assertNotNull(scroll);
    @SuppressWarnings("unchecked")
    var list = (javax.swing.JList<Object>) scroll.getViewport().getView();
    for (int i = 0; i < list.getModel().getSize(); i++) {
      var value = list.getModel().getElementAt(i);
      var row = list.getCellRenderer().getListCellRendererComponent(list, value, i, false, false);
      int available = Math.min(scroll.getViewport().getWidth(), list.getFixedCellWidth());
      assertTrue(
          row.getPreferredSize().width <= available,
          "Option width "
              + row.getPreferredSize().width
              + " exceeds cell "
              + available
              + " (popup "
              + popup.getWidth()
              + ", viewport "
              + scroll.getViewport().getWidth()
              + ", fixed "
              + list.getFixedCellWidth()
              + ")");
      var bounds = list.getCellBounds(i, i);
      assertNotNull(bounds);
      assertTrue(
          row.getPreferredSize().height <= bounds.height,
          "Option height " + row.getPreferredSize().height + " exceeds row " + bounds.height);
    }
  }

  @Test
  void aReferenceListSaysWhileItsSearchIsOpenAndWhenItCloses() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var list = new ReferenceList("Pieces");
      var chosen = new AtomicInteger();
      list.onChosen(chosen::incrementAndGet);
      assertFalse(list.choosing());

      var popup = list.createSearchPopup();
      assertTrue(list.choosing());
      popup.setVisible(false);
      assertFalse(list.choosing());
      assertEquals(1, chosen.get());

      popup.setVisible(false);
      assertEquals(1, chosen.get(), "a popup ends once");
    });
  }

  private static void layout(java.awt.Component component) {
    if (component instanceof java.awt.Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }
}
