package org.assemblyengine.studio.ui.kit;

import java.awt.Component;
import java.awt.Container;
import java.awt.GridLayout;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

final class KitControlsScreenshotTest {
  @ParameterizedTest
  @EnumSource(Theme.class)
  void controls(Theme theme) throws Exception {
    var image = new BufferedImage[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var panel =
          new JPanel(new GridLayout(0, 3, StudioTheme.px("space-8"), StudioTheme.px("space-8")));
      panel.setBorder(
          BorderFactory.createEmptyBorder(
              StudioTheme.px("space-8"),
              StudioTheme.px("space-8"),
              StudioTheme.px("space-8"),
              StudioTheme.px("space-8")));
      for (var state :
          List.of("Rest", "Hover", "Scrubbing", "Disabled", "Invalid", "Pending", "Mixed")) {
        var number = new NumberField("Pad level", -60, "blocks");
        number.setRange(-64, -56);
        if (state.equals("Disabled")) number.setDisabledReason("Select one pad to edit its level.");
        if (state.equals("Invalid")) {
          number.input().setText("-52");
          number.commit();
        }
        if (state.equals("Pending")) number.setPending(true);
        if (state.equals("Mixed")) number.setMixed(true);
        var row = new FormRow("Pad level", number);
        if (state.equals("Hover"))
          row.label()
              .dispatchEvent(
                  new java.awt.event.MouseEvent(
                      row.label(), java.awt.event.MouseEvent.MOUSE_ENTERED, 0, 0, 0, 0, 0, false));
        if (state.equals("Scrubbing")) {
          var handle = row.label();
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
                  100 + StudioTheme.px("scrub-step") * 2,
                  0,
                  0,
                  false,
                  java.awt.event.MouseEvent.NOBUTTON));
        }
        panel.add(card(state, row));
      }
      var box =
          new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
      panel.add(card("Box", box));
      var field = NumberField.ratio("Cut slope", "1/3", "rise/run");
      var row = new FormRow("Cut slope", field);
      row.setMeta(new ValueSource(field, ValueSource.Source.SITE, () -> {}));
      panel.add(card("Inherited", row));
      panel.add(
          card(
              "Choice",
              new SegmentedChoice<>(
                  "Vegetation to clear",
                  List.of(
                      new SegmentedChoice.Option<>(
                          "changed", "Changed", "Clears vegetation where ground changes."),
                      new SegmentedChoice.Option<>(
                          "all", "All", "Clears vegetation across the area.")),
                  "changed")));
      panel.add(
          card(
              "Menu",
              new DescribedMenu<>(
                  "Replanting",
                  List.of(
                      new DescribedMenu.Option<>(
                          "none", "Do not replant", "Leaves cleared ground bare."),
                      new DescribedMenu.Option<>(
                          "match", "Match nearby ground", "Plants what grows nearby.")),
                  "none")));
      var refs = new ReferenceList("Landforms to fit");
      refs.setReferences(
          List.of(
              new ReferenceList.Reference("berm", "landform", "landform in grade.ae", false),
              new ReferenceList.Reference("ridge_old", "landform", "", true)));
      panel.add(card("References", refs));
      var invalidBox =
          new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
      invalidBox.maximum().axis(0).input().setText("2");
      invalidBox.maximum().axis(0).commit();
      panel.add(card("Box invalid", invalidBox));
      var disabledBox =
          new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
      disabledBox.setDisabledReason("Areas are read only while solving.");
      panel.add(card("Box disabled", disabledBox));
      var mixedChoice = choice();
      mixedChoice.setMixed(true);
      panel.add(card("Choice mixed", mixedChoice));
      var pendingChoice = choice();
      pendingChoice.setPending(true);
      panel.add(card("Choice pending", pendingChoice));
      var disabledChoice = choice();
      disabledChoice.setDisabledReason("Add an area first.");
      panel.add(card("Choice disabled", disabledChoice));
      var mixedMenu = menu();
      mixedMenu.setMixed(true);
      panel.add(card("Menu mixed", mixedMenu));
      var invalidMenu = menu();
      invalidMenu.setInvalidMessage("Choose a source box to replant from.");
      panel.add(card("Menu invalid", invalidMenu));
      var pendingMenu = menu();
      pendingMenu.setPending(true);
      panel.add(card("Menu pending", pendingMenu));
      var disabledRefs = new ReferenceList("Landforms to fit");
      disabledRefs.setReferences(
          List.of(new ReferenceList.Reference("berm", "landform", "", false)));
      disabledRefs.setDisabledReason("Solving. Edits wait until it finishes.");
      panel.add(card("References disabled", disabledRefs));
      var pendingRefs = new ReferenceList("Landforms to fit");
      pendingRefs.setReferences(
          List.of(new ReferenceList.Reference("berm", "landform", "", false)));
      pendingRefs.setPending(true);
      panel.add(card("References pending", pendingRefs));
      panel.add(card("References empty", new ReferenceList("Landforms to fit")));
      for (var source : List.of(ValueSource.Source.HERE, ValueSource.Source.MIXED)) {
        var sourceField = NumberField.ratio("Cut slope", "1/3", "rise/run");
        var sourceRow = new FormRow("Cut slope", sourceField);
        sourceRow.setMeta(new ValueSource(sourceField, source, () -> {}));
        panel.add(card("Source " + source, sourceRow));
      }
      var mixedBox =
          new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
      mixedBox.minimum().axis(0).setMixed(true);
      mixedBox.maximum().axis(0).setMixed(true);
      mixedBox.minimum().axis(2).setMixed(true);
      mixedBox.maximum().axis(2).setMixed(true);
      panel.add(card("Box mixed", mixedBox));
      var pendingBox =
          new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
      pendingBox.maximum().axis(0).setPending(true);
      panel.add(card("Box pending", pendingBox));
      var disabledMenu = menu();
      disabledMenu.setDisabledReason("Nothing is cleared, so there is nothing to replant.");
      panel.add(card("Menu disabled", disabledMenu));
      var inheritedChoice = choice();
      var inheritedChoiceRow = new FormRow("Vegetation to clear", inheritedChoice);
      inheritedChoiceRow.setMeta(
          new ValueSource(inheritedChoice, ValueSource.Source.SITE, () -> {}));
      panel.add(card("Choice inherited", inheritedChoiceRow));
      var inheritedMenu = menu();
      var inheritedMenuRow = new FormRow("Replanting", inheritedMenu);
      inheritedMenuRow.setMeta(new ValueSource(inheritedMenu, ValueSource.Source.SITE, () -> {}));
      panel.add(card("Menu inherited", inheritedMenuRow));
      var pickingRefs = new ReferenceList("Landforms to fit");
      pickingRefs.setReferences(
          List.of(new ReferenceList.Reference("berm", "landform", "", false)));
      pickingRefs.setPicking(true);
      panel.add(card("References picking", pickingRefs));
      panel.add(card("Pick banner", pickingRefs.pickBanner()));
      var openMenu = menu();
      var menuPopup = openMenu.createOptionsPopup();
      var menuPreview = popupPreview(menuPopup);
      panel.add(card("Menu open", menuPreview));
      var searchRefs = new ReferenceList("Landforms to fit");
      searchRefs.setCandidates(
          List.of(
              new ReferenceList.Reference("berm", "landform", "landform in grade.ae", false),
              new ReferenceList.Reference(
                  "ridge_north", "landform", "landform in grade.ae", false)));
      var searchPopup = searchRefs.createSearchPopup();
      ((javax.swing.JTextField) searchPopup.getClientProperty("kit.search")).setText("ri");
      var searchPreview = popupPreview(searchPopup);
      panel.add(card("Reference search", searchPreview));
      var ratioInvalid = NumberField.ratio("Cut slope", "1/3", "rise/run");
      ratioInvalid.input().setText("1/0");
      ratioInvalid.commit();
      panel.add(card("Ratio invalid", new FormRow("Cut slope", ratioInvalid)));
      var ratioPending = NumberField.ratio("Cut slope", "1/3", "rise/run");
      ratioPending.setPending(true);
      panel.add(card("Ratio pending", new FormRow("Cut slope", ratioPending)));
      var ratioMixed = NumberField.ratio("Cut slope", "1/3", "rise/run");
      ratioMixed.setMixed(true);
      panel.add(card("Ratio mixed", new FormRow("Cut slope", ratioMixed)));
      var hoveredChoice = choice();
      var hoveredTrack = (javax.swing.JPanel) hoveredChoice.getComponent(0);
      var hoveredOption = (javax.swing.JToggleButton) hoveredTrack.getComponent(1);
      hoveredOption.getModel().setRollover(true);
      hoveredOption.dispatchEvent(
          new java.awt.event.MouseEvent(
              hoveredOption, java.awt.event.MouseEvent.MOUSE_ENTERED, 0, 0, 0, 0, 0, false));
      panel.add(card("Choice hover", hoveredChoice));
      var hoveredRefs = new ReferenceList("Landforms");
      hoveredRefs.setReferences(
          List.of(new ReferenceList.Reference("berm", "landform", "", false)));
      var hoveredList = hoveredRefs.listControl();
      hoveredList.setSize(
          StudioTheme.px("inspector-label-max-width") * 2, StudioTheme.px("row-height-compact"));
      hoveredList.dispatchEvent(
          new java.awt.event.MouseEvent(
              hoveredList,
              java.awt.event.MouseEvent.MOUSE_MOVED,
              0,
              0,
              StudioTheme.px("space-8"),
              StudioTheme.px("space-8"),
              0,
              false));
      panel.add(card("Reference hover", hoveredRefs));
      var hoveredCoordinates = new CoordinateField("Min", 4, -64, 4);
      var hoveredAxis = hoveredCoordinates.axis(1).input();
      hoveredAxis.dispatchEvent(
          new java.awt.event.MouseEvent(
              hoveredAxis, java.awt.event.MouseEvent.MOUSE_ENTERED, 0, 0, 0, 0, 0, false));
      panel.add(card("Coordinate hover", hoveredCoordinates));
      var hoveredMenu = menu();
      hoveredMenu
          .combo()
          .dispatchEvent(
              new java.awt.event.MouseEvent(
                  hoveredMenu.combo(),
                  java.awt.event.MouseEvent.MOUSE_ENTERED,
                  0,
                  0,
                  0,
                  0,
                  0,
                  false));
      panel.add(card("Menu hover", hoveredMenu));
      var scrubbedBox =
          new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
      var scrubAxis =
          (javax.swing.JComponent)
              scrubbedBox
                  .maximum()
                  .axis(0)
                  .input()
                  .getClientProperty("JTextField.leadingComponent");
      int scrubStep = StudioTheme.px("scrub-step");
      scrubAxis.dispatchEvent(
          new java.awt.event.MouseEvent(
              scrubAxis,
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
      scrubAxis.dispatchEvent(
          new java.awt.event.MouseEvent(
              scrubAxis,
              java.awt.event.MouseEvent.MOUSE_DRAGGED,
              0,
              java.awt.event.MouseEvent.BUTTON1_DOWN_MASK,
              0,
              0,
              100 + scrubStep,
              0,
              0,
              false,
              java.awt.event.MouseEvent.NOBUTTON));
      panel.add(card("Axis scrubbing", scrubbedBox));
      var inheritedHover = NumberField.ratio("Cut slope", "1/3", "rise/run");
      var inheritedHoverRow = new FormRow("Cut slope", inheritedHover);
      inheritedHoverRow.setMeta(new ValueSource(inheritedHover, ValueSource.Source.SITE, () -> {}));
      inheritedHover
          .input()
          .dispatchEvent(
              new java.awt.event.MouseEvent(
                  inheritedHover.input(),
                  java.awt.event.MouseEvent.MOUSE_ENTERED,
                  0,
                  0,
                  0,
                  0,
                  0,
                  false));
      panel.add(card("Inherited hover", inheritedHoverRow));
      var localHover = NumberField.ratio("Fill slope", "1/2", "rise/run");
      var localHoverRow = new FormRow("Fill slope", localHover);
      var localSource = new ValueSource(localHover, ValueSource.Source.HERE, () -> {});
      localHoverRow.setMeta(localSource);
      for (var component : localSource.getComponents())
        if (component instanceof javax.swing.JButton button) button.getModel().setRollover(true);
      panel.add(card("Reset hover", localHoverRow));
      panel.setSize(
          StudioTheme.px("dialog-width-wide") * 2, StudioTheme.px("dialog-width-wide") * 4);
      layout(panel);
      if (menuPreview.getWidth() < menuPopup.getWidth())
        throw new AssertionError(
            "Menu preview clipped: " + menuPreview.getWidth() + " < " + menuPopup.getWidth());
      if (searchPreview.getWidth() < searchPopup.getWidth())
        throw new AssertionError(
            "Search preview clipped: " + searchPreview.getWidth() + " < " + searchPopup.getWidth());
      image[0] = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
      var graphics = image[0].createGraphics();
      panel.printAll(graphics);
      graphics.dispose();
    });
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    ImageIO.write(image[0], "png", output.resolve("kit-controls-" + theme.id() + ".png").toFile());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void longPopupOptions(Theme theme) throws Exception {
    var image = new BufferedImage[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      String detail =
          "Plants vegetation from the source box you choose, including a very long element name that remains readable.";
      var menu =
          new DescribedMenu<>(
              "Replanting",
              List.of(
                  new DescribedMenu.Option<>(
                      "source", "Replant from a source box with a long descriptive name", detail)),
              "source");
      int anchorWidth = StudioTheme.px("dock-properties-min-width");
      menu.combo().setSize(anchorWidth, StudioTheme.px("control-height-compact"));
      var options = menu.createOptionsPopup();
      var refs = new ReferenceList("Landforms to fit");
      refs.setSize(anchorWidth, StudioTheme.px("control-height"));
      refs.setCandidates(
          List.of(
              new ReferenceList.Reference(
                  "ridge_north_with_a_very_long_design_name", "landform", detail, false)));
      var search = refs.createSearchPopup();
      options.setSize(options.getPreferredSize());
      search.setSize(search.getPreferredSize());
      layout(options);
      layout(search);
      int gap = StudioTheme.px("space-8");
      image[0] =
          new BufferedImage(
              options.getWidth() + search.getWidth() + gap,
              Math.max(options.getHeight(), search.getHeight()),
              BufferedImage.TYPE_INT_RGB);
      var graphics = image[0].createGraphics();
      try {
        graphics.setColor(StudioTheme.color("surface-panel"));
        graphics.fillRect(0, 0, image[0].getWidth(), image[0].getHeight());
        options.printAll(graphics);
        var right =
            graphics.create(options.getWidth() + gap, 0, search.getWidth(), search.getHeight());
        try {
          search.printAll(right);
        } finally {
          right.dispose();
        }
      } finally {
        graphics.dispose();
      }
    });
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    ImageIO.write(image[0], "png", output.resolve("kit-popups-" + theme.id() + ".png").toFile());
  }

  private record FocusExample(String name, javax.swing.JComponent component, Component target) {}

  @ParameterizedTest
  @EnumSource(Theme.class)
  void focusStates(Theme theme) throws Exception {
    var image = new BufferedImage[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var original = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new ScreenshotFocusManager();
      java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      try {
        var number = new NumberField("Pad level", -60, "blocks");
        number.setRange(-64, -56);
        var coordinate = new CoordinateField("Min", 4, -64, 4);
        var segmented = choice();
        var track = (javax.swing.JPanel) segmented.getComponent(0);
        var menu = menu();
        var refs = new ReferenceList("Landforms");
        refs.setReferences(List.of(new ReferenceList.Reference("berm", "landform", "", false)));
        refs.listControl().setSelectedIndex(0);
        var slope = NumberField.ratio("Cut slope", "1/3", "rise/run");
        var row = new FormRow("Cut slope", slope);
        row.setMeta(new ValueSource(slope, ValueSource.Source.SITE, () -> {}));
        var localSlope = NumberField.ratio("Fill slope", "1/2", "rise/run");
        var localRow = new FormRow("Fill slope", localSlope);
        var local = new ValueSource(localSlope, ValueSource.Source.HERE, () -> {});
        localRow.setMeta(local);
        var resetButton =
            java.util.Arrays.stream(local.getComponents())
                .filter(javax.swing.JButton.class::isInstance)
                .map(javax.swing.JButton.class::cast)
                .findFirst()
                .orElseThrow();
        var examples =
            List.of(
                new FocusExample("Number focus", new FormRow("Pad level", number), number.input()),
                new FocusExample("Coordinate focus", coordinate, coordinate.axis(1).input()),
                new FocusExample("Segment focus", segmented, track.getComponent(0)),
                new FocusExample("Menu focus", menu, menu.combo()),
                new FocusExample("Reference focus", refs, refs.listControl()),
                new FocusExample("Inherited focus", row, slope.input()),
                new FocusExample("Reset focus", localRow, resetButton));
        int width = StudioTheme.px("dialog-width-compact");
        int height = StudioTheme.px("control-height") * 4;
        image[0] =
            new BufferedImage(
                width * 2, height * ((examples.size() + 1) / 2), BufferedImage.TYPE_INT_RGB);
        var graphics = image[0].createGraphics();
        try {
          graphics.setColor(StudioTheme.color("surface-base"));
          graphics.fillRect(0, 0, image[0].getWidth(), image[0].getHeight());
          for (int i = 0; i < examples.size(); i++) {
            var example = examples.get(i);
            var card = card(example.name(), example.component());
            card.setSize(width, height);
            layout(card);
            focus.assign(example.target());
            for (var listener : example.target().getFocusListeners())
              listener.focusGained(
                  new java.awt.event.FocusEvent(
                      example.target(), java.awt.event.FocusEvent.FOCUS_GAINED));
            layout(card);
            if (!example.target().hasFocus())
              throw new AssertionError("Could not assign screenshot focus: " + example.name());
            var child = graphics.create((i % 2) * width, (i / 2) * height, width, height);
            try {
              card.printAll(child);
            } finally {
              child.dispose();
            }
          }
        } finally {
          graphics.dispose();
        }
      } finally {
        java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(original);
      }
    });
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    ImageIO.write(image[0], "png", output.resolve("kit-focus-" + theme.id() + ".png").toFile());
  }

  private static final class ScreenshotFocusManager extends java.awt.DefaultKeyboardFocusManager {
    void assign(Component component) {
      setGlobalFocusOwner(component);
      setGlobalPermanentFocusOwner(component);
    }
  }

  private static SegmentedChoice<String> choice() {
    return new SegmentedChoice<>(
        "Vegetation to clear",
        List.of(
            new SegmentedChoice.Option<>(
                "changed", "Changed", "Clears vegetation where ground changes."),
            new SegmentedChoice.Option<>("all", "All", "Clears vegetation across the area.")),
        "changed");
  }

  private static DescribedMenu<String> menu() {
    return new DescribedMenu<>(
        "Replanting",
        List.of(
            new DescribedMenu.Option<>("none", "Do not replant", "Leaves cleared ground bare."),
            new DescribedMenu.Option<>(
                "match", "Match nearby ground", "Plants what grows nearby.")),
        "none");
  }

  private static JPanel popupPreview(javax.swing.JComponent popup) {
    popup.setSize(popup.getPreferredSize());
    layout(popup);
    var preview =
        new JPanel() {
          @Override
          protected void paintComponent(java.awt.Graphics graphics) {
            super.paintComponent(graphics);
            popup.printAll(graphics);
          }
        };
    preview.setPreferredSize(popup.getSize());
    preview.setMaximumSize(popup.getSize());
    preview.setAlignmentX(Component.LEFT_ALIGNMENT);
    return preview;
  }

  private static JPanel card(String name, Component content) {
    var panel = new JPanel();
    panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
    panel.setBorder(
        BorderFactory.createEmptyBorder(
            StudioTheme.px("space-8"),
            StudioTheme.px("space-8"),
            StudioTheme.px("space-8"),
            StudioTheme.px("space-8")));
    StudioTheme.bg(panel, "surface-panel");
    panel.add(new JLabel(name));
    panel.add(content);
    return panel;
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }
}
