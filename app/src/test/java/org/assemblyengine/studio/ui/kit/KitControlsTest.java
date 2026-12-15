package org.assemblyengine.studio.ui.kit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.accessibility.AccessibleRole;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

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

  @Test
  void boxRejectsConflictingAxis() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var box =
          new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
      var result = new AtomicReference<BoxField.Point>();
      box.onCommit((min, max) -> result.set(max));
      box.maximum().axis(0).input().setText("2");
      box.maximum().axis(0).commit();
      assertNull(result.get());
      assertTrue(box.maximum().axis(0).invalidMessage().contains("Max X"));
      box.maximum().axis(0).input().setText("12");
      box.maximum().axis(0).commit();
      assertEquals(12, result.get().x());
    });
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
      search.setText("outside_site");
      search.getActionMap().get("accept").actionPerformed(new ActionEvent(search, 0, ""));
      assertEquals(
          List.of(new ReferenceList.Reference("outside_site", "", "", true)), submitted.get());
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

  private static void layout(java.awt.Component component) {
    if (component instanceof java.awt.Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }
}
