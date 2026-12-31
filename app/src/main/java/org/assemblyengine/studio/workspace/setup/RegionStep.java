package org.assemblyengine.studio.workspace.setup;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.contracts.TileGrid;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Choose the part of the world to fetch: a box of chunks, by its corner and its size, or a name
/// the person saved earlier.
///
/// A chunk is 16 by 16 blocks and as high as the dimension. The step says how many chunks the box
/// holds and how many tiles the fetch cuts it into, since a tile is the unit the Engine stores and
/// the 3D view draws from. A name is kept with the site, in Studio's configuration folder, so the
/// same box can be fetched again.
final class RegionStep implements WizardStep {
  private static final String CHOOSE = "Choose a saved region";
  private static final int MAX_NAME = 64;

  private final Journey journey;
  private final JPanel panel;
  private final JTextField x = WizardStep.field("startRegionX", 8, "Chunk x of the first corner");
  private final JTextField z = WizardStep.field("startRegionZ", 8, "Chunk z of the first corner");
  private final JTextField countX = WizardStep.field("startRegionCountX", 8, "Chunks along x");
  private final JTextField countZ = WizardStep.field("startRegionCountZ", 8, "Chunks along z");
  private final JTextArea size = WizardStep.text("startRegionSize", "text-primary");
  private final JTextArea bounds = WizardStep.text("startRegionBounds", "text-secondary");
  private final JTextArea problem = WizardStep.text("startRegionProblem", "danger-text");
  private final DefaultComboBoxModel<String> names = new DefaultComboBoxModel<>();
  private final JComboBox<String> saved = new JComboBox<>(names);
  private final JTextField name = WizardStep.field("startRegionName", 20, "Name for this region");
  private final JButton save = Buttons.secondary("Save name");
  private final JTextArea saveNote = WizardStep.text("startRegionSaveNote", "text-secondary");
  private final JTextArea saveProblem = WizardStep.text("startRegionSaveProblem", "danger-text");
  private final JButton saveDetails = Buttons.link("Details", Buttons.Height.COMPACT);
  private @Nullable Throwable saveFailure;
  private @Nullable Runnable retrySave;
  private boolean filled;
  private boolean filling;

  RegionStep(Journey journey) {
    this.journey = journey;
    saved.setName("startRegionSaved");
    saved.getAccessibleContext().setAccessibleName("Saved regions");
    save.setName("startRegionSave");
    save.addActionListener(e -> saveName());
    saveDetails.setName("startRegionSaveDetails");
    saveDetails.setVisible(false);
    saveDetails.addActionListener(event ->
        ProblemDetails.show(
            panel(),
            "Save region name",
            saveProblem.getText(),
            SiteMemory.SETTINGS_FOLDER,
            // The button shows only while there is a failure.
            Objects.requireNonNull(saveFailure).toString(),
            "status.retry",
            retrySave));
    var listener =
        new DocumentListener() {
          public void insertUpdate(DocumentEvent e) {
            edited();
          }

          public void removeUpdate(DocumentEvent e) {
            edited();
          }

          public void changedUpdate(DocumentEvent e) {
            edited();
          }
        };
    for (var field : new JTextField[] {x, z, countX, countZ}) {
      field.getDocument().addDocumentListener(listener);
    }
    saved.addActionListener(e -> {
      if (filling) return;
      var chosen = (String) saved.getSelectedItem();
      var region = chosen == null ? null : journey.saved.get(chosen);
      if (region != null) fill(region);
    });

    panel =
        WizardStep.page(
            FormLayout.form()
                .field("Use a saved region", saved)
                .pair("Chunk x of the first corner", x, "Chunk z of the first corner", z)
                .pair("Chunks along x", countX, "Chunks along z", countZ),
            size,
            bounds,
            problem,
            FormLayout.form().field("Save this region as", FormLayout.inline(name, save)),
            saveNote,
            Ui.row(StudioTheme.px("space-8"), saveProblem, saveDetails));
  }

  @Override
  public String title() {
    return "Choose a region";
  }

  @Override
  public String explanation() {
    return "Give the first corner and how many chunks to fetch each way. One chunk is 16 by 16"
        + " blocks, and the fetch covers the dimension’s whole height.";
  }

  @Override
  public JComponent panel() {
    return panel;
  }

  @Override
  public void enter() {
    if (journey.memory == null) {
      // The name and assembly are fixed before choosing bounds. Save state where the opened world
      // reads it, including named regions the person saves before confirming creation.
      var folder = Objects.requireNonNull(journey.siteFolder);
      var settings =
          SiteScope.worldSettings(
              journey.preferences.siteStatesDirectory(),
              SiteFile.blockName(folder.getFileName().toString()),
              "main");
      journey.memory =
          SiteMemory.open(
              SiteMemory.prepare(settings, folder),
              400,
              (failure, retry) -> {
                saveFailure = failure;
                retrySave = retry;
                saveProblem.setText(
                    failure == null ? "" : "Studio couldn’t save this region’s name.");
                saveDetails.setVisible(failure != null);
              });
      journey.memory.begin(state -> state);
      journey.saved.clear();
      journey.saved.putAll(journey.memory.saved().regions());
    }
    refreshNames();
    if (!filled) {
      filled = true;
      var before = journey.memory.saved().region();
      fill(
          before != null && before.dimension().equals(dimension().id())
              ? before
              : new SiteState.Region(dimension().id(), 0, 0, 16, 16));
    }
    edited();
  }

  private void refreshNames() {
    filling = true;
    names.removeAllElements();
    names.addElement(CHOOSE);
    for (var entry : journey.saved.entrySet()) {
      if (entry.getValue().dimension().equals(dimension().id())) {
        names.addElement(entry.getKey());
      }
    }
    saved.setEnabled(names.getSize() > 1);
    filling = false;
  }

  private void fill(SiteState.Region region) {
    filling = true;
    x.setText(Integer.toString(region.chunkX()));
    z.setText(Integer.toString(region.chunkZ()));
    countX.setText(Integer.toString(region.countX()));
    countZ.setText(Integer.toString(region.countZ()));
    filling = false;
    edited();
  }

  private void edited() {
    if (filling) return;
    var found = new ArrayList<String>();
    var region = read(found);
    problem.setText(String.join("\n", found));
    size.setText(region == null ? "" : sizeText(region));
    bounds.setText(region == null ? "" : boundsText(region));
    journey.changed.run();
  }

  private static String boundsText(SiteState.Region region) {
    long minX = (long) region.chunkX() * 16;
    long minZ = (long) region.chunkZ() * 16;
    long maxX = minX + (long) region.countX() * 16 - 1;
    long maxZ = minZ + (long) region.countZ() * 16 - 1;
    return "Blocks from X " + minX + " to " + maxX + ", Z " + minZ + " to " + maxZ + ".";
  }

  private static String sizeText(SiteState.Region region) {
    var number = NumberFormat.getIntegerInstance();
    long chunks = (long) region.countX() * region.countZ();
    long tiles = TileGrid.tiles(region.chunkX(), region.chunkZ(), region.countX(), region.countZ());
    return number.format(chunks)
        + (chunks == 1 ? " chunk" : " chunks")
        + " ("
        + region.countX()
        + " by "
        + region.countZ()
        + "), cut into "
        + number.format(tiles)
        + (tiles == 1 ? " tile" : " tiles")
        + ". That is "
        + number.format((long) region.countX() * 16)
        + " by "
        + number.format((long) region.countZ() * 16)
        + " blocks on the ground.";
  }

  /// The wizard reaches this step only with a dimension chosen, and nothing clears it while the
  /// step shows.
  private ServerInfo.Dimension dimension() {
    return Objects.requireNonNull(journey.dimension);
  }

  /// The region the fields hold, or null with the reasons it is not one.
  private SiteState.@Nullable Region read(List<String> found) {
    var numbers = new long[4];
    var labels = new String[] {"chunk x", "chunk z", "chunks along x", "chunks along z"};
    var fields = new JTextField[] {x, z, countX, countZ};
    for (int i = 0; i < 4; i++) {
      try {
        numbers[i] = Long.parseLong(fields[i].getText().strip());
      } catch (NumberFormatException notANumber) {
        found.add("Give " + labels[i] + " as a whole number.");
      }
    }
    if (!found.isEmpty()) return null;
    found.addAll(TileGrid.problems(numbers[0], numbers[1], numbers[2], numbers[3]));
    if (!found.isEmpty()) return null;
    return new SiteState.Region(
        dimension().id(), (int) numbers[0], (int) numbers[1], (int) numbers[2], (int) numbers[3]);
  }

  private void saveName() {
    if (journey.closed()) return;
    var text = name.getText().strip();
    var found = new ArrayList<String>();
    var region = read(found);
    if (region == null) {
      saveNote.setText("Fix the region before saving it.");
      return;
    }
    if (text.isEmpty()
        || text.length() > MAX_NAME
        || text.chars().anyMatch(Character::isISOControl)) {
      saveNote.setText("A saved name is one to 64 characters, with no control characters.");
      return;
    }
    if (!journey.saved.containsKey(text) && journey.saved.size() >= SiteState.MAX_REGIONS) {
      saveNote.setText("A world keeps at most " + SiteState.MAX_REGIONS + " saved regions.");
      return;
    }
    journey.saved.put(text, region);
    // Names stay in the order they were saved.
    var ordered = new LinkedHashMap<>(journey.saved);
    // Entering the step opened the site's memory, and only closing the wizard drops it.
    Objects.requireNonNull(journey.memory).update(state -> state.withRegions(ordered));
    saveNote.setText("");
    refreshNames();
  }

  /// The region the fields hold, or null when they do not hold one the Engine would take.
  SiteState.@Nullable Region region() {
    var found = new ArrayList<String>();
    return read(found);
  }

  @Override
  public @Nullable String blocker() {
    var found = new ArrayList<String>();
    // The first problem is the one shown first under the fields.
    return read(found) == null ? found.getFirst() : null;
  }

  @Override
  public String nextLabel() {
    return "Use this region";
  }

  @Override
  public void next() {
    journey.region = region();
    if (journey.region != null) journey.advance.run();
  }
}
