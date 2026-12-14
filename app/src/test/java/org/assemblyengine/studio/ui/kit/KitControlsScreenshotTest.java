package org.assemblyengine.studio.ui.kit;

import java.awt.Component;
import java.awt.Container;
import java.awt.GridLayout;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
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
      image[0] = paintControlsGallery();
    });
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    ImageIO.write(image[0], "png", output.resolve("kit-controls-" + theme.id() + ".png").toFile());
  }

  private static BufferedImage paintControlsGallery() {
    int gap = StudioTheme.px("space-8");
    var panel = new JPanel(new GridLayout(0, 3, gap, gap));
    panel.setBorder(BorderFactory.createEmptyBorder(gap, gap, gap, gap));
    // Keep the original card sequence so a row can be compared across themes and captures.
    for (var state : NumberState.values()) panel.add(card(state.title, padLevelRow(state)));
    addBasicControls(panel);
    addValidationAndPendingStates(panel);
    addCompoundControlStates(panel);
    var menu = addMenuPreview(panel);
    var search = addSearchPreview(panel);
    addRatioStates(panel);
    addPointerStates(panel);
    panel.setSize(StudioTheme.px("dialog-width-wide") * 2, StudioTheme.px("dialog-width-wide") * 4);
    layout(panel);
    menu.assertUnclipped();
    search.assertUnclipped();
    var image = new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      panel.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private enum NumberState {
    REST("Rest"),
    HOVER("Hover"),
    SCRUBBING("Scrubbing"),
    DISABLED("Disabled"),
    INVALID("Invalid"),
    PENDING("Pending"),
    MIXED("Mixed");

    private final String title;

    NumberState(String title) {
      this.title = title;
    }
  }

  private static FormRow padLevelRow(NumberState state) {
    var number = new NumberField("Pad level", -60, "blocks");
    number.setRange(-64, -56);
    switch (state) {
      case DISABLED -> number.setDisabledReason("Select one pad to edit its level.");
      case INVALID -> {
        number.input().setText("-52");
        number.commit();
      }
      case PENDING -> number.setPending(true);
      case MIXED -> number.setMixed(true);
      default -> {}
    }
    var row = new FormRow("Pad level", number);
    switch (state) {
      case HOVER -> hover(row.label());
      case SCRUBBING -> scrub(row.label(), 2);
      default -> {}
    }
    return row;
  }

  private static void addBasicControls(JPanel panel) {
    panel.add(card("Box", areaBox()));
    panel.add(card("Inherited", slopeRow("Cut slope", cutSlope(), ValueSource.Source.SITE)));
    panel.add(card("Choice", choice()));
    panel.add(card("Menu", menu()));
    var refs = new ReferenceList("Landforms to fit");
    refs.setReferences(
        List.of(
            new ReferenceList.Reference("berm", "landform", "landform in grade.ae", false),
            new ReferenceList.Reference("ridge_old", "landform", "", true)));
    panel.add(card("References", refs));
  }

  private static void addValidationAndPendingStates(JPanel panel) {
    var invalidBox = areaBox();
    invalidBox.maximum().axis(0).input().setText("2");
    invalidBox.maximum().axis(0).commit();
    panel.add(card("Box invalid", invalidBox));
    var disabledBox = areaBox();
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
    var disabledRefs = bermReference("Landforms to fit");
    disabledRefs.setDisabledReason("Solving. Edits wait until it finishes.");
    panel.add(card("References disabled", disabledRefs));
    var pendingRefs = bermReference("Landforms to fit");
    pendingRefs.setPending(true);
    panel.add(card("References pending", pendingRefs));
    panel.add(card("References empty", new ReferenceList("Landforms to fit")));
  }

  private static void addCompoundControlStates(JPanel panel) {
    for (var source : List.of(ValueSource.Source.HERE, ValueSource.Source.MIXED))
      panel.add(card("Source " + source, slopeRow("Cut slope", cutSlope(), source)));
    var mixedBox = areaBox();
    mixedBox.minimum().axis(0).setMixed(true);
    mixedBox.maximum().axis(0).setMixed(true);
    mixedBox.minimum().axis(2).setMixed(true);
    mixedBox.maximum().axis(2).setMixed(true);
    panel.add(card("Box mixed", mixedBox));
    var pendingBox = areaBox();
    pendingBox.maximum().axis(0).setPending(true);
    panel.add(card("Box pending", pendingBox));
    var disabledMenu = menu();
    disabledMenu.setDisabledReason("Nothing is cleared, so there is nothing to replant.");
    panel.add(card("Menu disabled", disabledMenu));
    var inheritedChoice = choice();
    var inheritedChoiceRow = new FormRow("Vegetation to clear", inheritedChoice);
    inheritedChoiceRow.setMeta(new ValueSource(inheritedChoice, ValueSource.Source.SITE, () -> {}));
    panel.add(card("Choice inherited", inheritedChoiceRow));
    var inheritedMenu = menu();
    var inheritedMenuRow = new FormRow("Replanting", inheritedMenu);
    inheritedMenuRow.setMeta(new ValueSource(inheritedMenu, ValueSource.Source.SITE, () -> {}));
    panel.add(card("Menu inherited", inheritedMenuRow));
    var pickingRefs = bermReference("Landforms to fit");
    pickingRefs.setPicking(true);
    panel.add(card("References picking", pickingRefs));
    panel.add(card("Pick banner", pickingRefs.pickBanner()));
  }

  private record PopupExample(String name, JComponent popup, JPanel preview) {
    void assertUnclipped() {
      if (preview.getWidth() < popup.getWidth())
        throw new AssertionError(
            name + " preview clipped: " + preview.getWidth() + " < " + popup.getWidth());
    }
  }

  private static PopupExample addMenuPreview(JPanel panel) {
    var popup = menu().createOptionsPopup();
    var preview = popupPreview(popup);
    panel.add(card("Menu open", preview));
    return new PopupExample("Menu", popup, preview);
  }

  private static PopupExample addSearchPreview(JPanel panel) {
    var searchRefs = new ReferenceList("Landforms to fit");
    searchRefs.setCandidates(
        List.of(
            new ReferenceList.Reference("berm", "landform", "landform in grade.ae", false),
            new ReferenceList.Reference("ridge_north", "landform", "landform in grade.ae", false)));
    var searchPopup = searchRefs.createSearchPopup();
    ((JTextField) searchPopup.getClientProperty("kit.search")).setText("ri");
    var searchPreview = popupPreview(searchPopup);
    panel.add(card("Reference search", searchPreview));
    return new PopupExample("Search", searchPopup, searchPreview);
  }

  private static void addRatioStates(JPanel panel) {
    var ratioInvalid = cutSlope();
    ratioInvalid.input().setText("1/0");
    ratioInvalid.commit();
    panel.add(card("Ratio invalid", new FormRow("Cut slope", ratioInvalid)));
    var ratioPending = cutSlope();
    ratioPending.setPending(true);
    panel.add(card("Ratio pending", new FormRow("Cut slope", ratioPending)));
    var ratioMixed = cutSlope();
    ratioMixed.setMixed(true);
    panel.add(card("Ratio mixed", new FormRow("Cut slope", ratioMixed)));
  }

  private static void addPointerStates(JPanel panel) {
    var hoveredChoice = choice();
    var track = (JPanel) hoveredChoice.getComponent(0);
    var option = (JToggleButton) track.getComponent(1);
    option.getModel().setRollover(true);
    hover(option);
    panel.add(card("Choice hover", hoveredChoice));

    var hoveredRefs = bermReference("Landforms");
    var list = hoveredRefs.listControl();
    list.setSize(
        StudioTheme.px("inspector-label-max-width") * 2, StudioTheme.px("row-height-compact"));
    int inset = StudioTheme.px("space-8");
    list.dispatchEvent(new MouseEvent(list, MouseEvent.MOUSE_MOVED, 0, 0, inset, inset, 0, false));
    panel.add(card("Reference hover", hoveredRefs));

    var coordinates = new CoordinateField("Min", 4, -64, 4);
    hover(coordinates.axis(1).input());
    panel.add(card("Coordinate hover", coordinates));
    var hoveredMenu = menu();
    hover(hoveredMenu.combo());
    panel.add(card("Menu hover", hoveredMenu));

    var scrubbedBox = areaBox();
    var axis = scrubbedBox.maximum().axis(0).input();
    scrub((JComponent) axis.getClientProperty("JTextField.leadingComponent"), 1);
    panel.add(card("Axis scrubbing", scrubbedBox));

    var inherited = cutSlope();
    var inheritedRow = slopeRow("Cut slope", inherited, ValueSource.Source.SITE);
    hover(inherited.input());
    panel.add(card("Inherited hover", inheritedRow));

    var local = NumberField.ratio("Fill slope", "1/2", "rise/run");
    var localRow = new FormRow("Fill slope", local);
    var source = new ValueSource(local, ValueSource.Source.HERE, () -> {});
    localRow.setMeta(source);
    for (var component : source.getComponents())
      if (component instanceof JButton button) button.getModel().setRollover(true);
    panel.add(card("Reset hover", localRow));
  }

  private static BoxField areaBox() {
    return new BoxField("Area", new BoxField.Point(4, -64, 4), new BoxField.Point(10, -56, 10));
  }

  private static ReferenceList bermReference(String label) {
    var refs = new ReferenceList(label);
    refs.setReferences(List.of(new ReferenceList.Reference("berm", "landform", "", false)));
    return refs;
  }

  private static NumberField cutSlope() {
    return NumberField.ratio("Cut slope", "1/3", "rise/run");
  }

  private static FormRow slopeRow(String label, NumberField field, ValueSource.Source source) {
    var row = new FormRow(label, field);
    row.setMeta(new ValueSource(field, source, () -> {}));
    return row;
  }

  private static void hover(Component target) {
    target.dispatchEvent(new MouseEvent(target, MouseEvent.MOUSE_ENTERED, 0, 0, 0, 0, 0, false));
  }

  private static void scrub(Component handle, int steps) {
    // A scrub uses screen coordinates. Keep the button pressed to capture the live gesture.
    int origin = 100;
    handle.dispatchEvent(
        new MouseEvent(
            handle, MouseEvent.MOUSE_PRESSED, 0, 0, 0, 0, origin, 0, 1, false, MouseEvent.BUTTON1));
    handle.dispatchEvent(
        new MouseEvent(
            handle,
            MouseEvent.MOUSE_DRAGGED,
            0,
            MouseEvent.BUTTON1_DOWN_MASK,
            0,
            0,
            origin + StudioTheme.px("scrub-step") * steps,
            0,
            0,
            false,
            MouseEvent.NOBUTTON));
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
