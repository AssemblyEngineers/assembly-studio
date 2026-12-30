package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.contracts.TileGrid;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandPickers;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// Confirms the fetch of a world's region and registry as two commands that run in order.
final class FetchWorldPanel extends LocalCommandPanel {
  private static final String LAST = "Last fetched";
  private static final String SITE = "Site bounds";
  private static final String CUSTOM = "Custom";

  private final Function<List<Invocation>, LocalCommandRuns.BatchRun> batches;
  // The superclass constructor calls addFields, which sets these.
  @SuppressWarnings("NullAway.Init")
  private JTextField configuration, server, dimension, cx, cz, countX, countZ;
  @SuppressWarnings("NullAway.Init")
  private Prose dimensionHint, cxHint, czHint, countXHint, countZHint, regionHint;

  @SuppressWarnings("NullAway.Init")
  private JComboBox<String> regionChoice;

  private Map<String, SiteState.Region> regions = Map.of();
  private boolean choosingRegion;

  static JDialog show(
      Component parent,
      Path site,
      @Nullable StudioPreferences preferences,
      LocalCommandRuns owner,
      @Nullable SiteMemory memory,
      WorkspaceEngine engines,
      CommandDefaults defaults) {
    var panel = new FetchWorldPanel(site, preferences, () -> {}, FetchWorldPanel::batch);
    panel.remember(memory);
    return showDialog(
        parent,
        "Fetch world",
        withEngine(withOwner(withDefaults(panel, defaults), owner), engines));
  }

  FetchWorldPanel(
      Path site,
      @Nullable StudioPreferences preferences,
      Runnable closeDialog,
      Function<List<Invocation>, LocalCommandRuns.BatchRun> batches) {
    super(
        Risk.WORLD_OR_SERVER,
        site,
        () -> {
          throw new IllegalStateException("Batch runner required.");
        },
        closeDialog,
        10 * 60_000,
        "fetchWorld",
        "Fetch saved world data from the selected server.",
        "Fetch a world snapshot and block list from this server, in that order. Both are saved"
            + " locally without changing the world.",
        "Fetch world",
        "Cancel fetch");
    this.batches = Objects.requireNonNull(batches);
    defaultsPreferences(preferences);
  }

  private static LocalCommandRuns.BatchRun batch(List<Invocation> frozen) {
    var fetch = new FetchWorld(frozen);
    return new LocalCommandRuns.BatchRun() {
      public List<Invocation> invocations() {
        return frozen;
      }

      public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
        return fetch.run(progress::fetchProgress);
      }

      public void cancel() {
        fetch.cancel();
      }
    };
  }

  @Override
  protected void addFields(FormLayout.Form form) {
    configuration = newField("fetchWorldConfiguration");
    server = newField("fetchWorldServer");
    serverFields(form, configuration, server);
    regionChoice = new JComboBox<>();
    regionChoice.setName("fetchWorldRegion");
    regionChoice.addActionListener(event -> chooseRegion());
    registerInput(regionChoice);
    form.field("Region preset", regionChoice);
    var dimensionRow = FormLayout.form();
    dimension = choiceField(dimensionRow, "Dimension", "fetchWorldDimension", "");
    dimensionHint = Objects.requireNonNull(dimensionRow.hintAt(0, 0)); // Its hint is empty.
    form.full(dimensionRow);
    cx = newField("fetchWorldCx");
    cz = newField("fetchWorldCz");
    countX = newField("fetchWorldCountX");
    countZ = newField("fetchWorldCountZ");
    var x = coordinate("Chunk X", cx);
    var z = coordinate("Chunk Z", cz);
    var width = coordinate("Chunks along X", countX);
    var depth = coordinate("Chunks along Z", countZ);
    form.pair(null, x, null, z);
    form.pair(null, width, null, depth);
    // coordinate() gives each of these an empty hint.
    cxHint = Objects.requireNonNull(x.hintAt(0, 0));
    czHint = Objects.requireNonNull(z.hintAt(0, 0));
    countXHint = Objects.requireNonNull(width.hintAt(0, 0));
    countZHint = Objects.requireNonNull(depth.hintAt(0, 0));
    regionHint = Prose.small("", "danger-text");
    form.full(regionHint);
    var changes =
        new DocumentListener() {
          public void insertUpdate(DocumentEvent event) {
            markCustom();
          }

          public void removeUpdate(DocumentEvent event) {
            markCustom();
          }

          public void changedUpdate(DocumentEvent event) {
            markCustom();
          }
        };
    for (var field : List.of(dimension, cx, cz, countX, countZ)) {
      field.getDocument().addDocumentListener(changes);
    }
  }

  private static FormLayout.Form coordinate(String label, JTextField field) {
    field.setFont(StudioTheme.font("numeric"));
    return FormLayout.form().field(label, field, "");
  }

  private void markCustom() {
    if (!choosingRegion && !CUSTOM.equals(regionChoice.getSelectedItem()))
      regionChoice.setSelectedItem(CUSTOM);
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    serverPickers(defaults);
    regions = new LinkedHashMap<>();
    var remembered = siteMemory() == null ? null : siteMemory().state();
    var last = remembered != null && remembered.region() != null ? remembered.region() : null;
    if (last != null) regions.put(LAST, last);
    if (defaults.regions().current() != null && !defaults.regions().current().equals(last))
      regions.put(
          defaults.scope().world() == null ? SITE : "Assembly bounds",
          defaults.regions().current());
    regions.putAll(defaults.regions().named());
    var current = regionChoice.getSelectedItem();
    var presets = new ArrayList<>(regions.keySet());
    presets.add(CUSTOM);
    choosingRegion = true;
    try {
      regionChoice.setModel(new DefaultComboBoxModel<>(presets.toArray(String[]::new)));
      if (current != null)
        regionChoice.setSelectedItem(presets.contains(current) ? current : CUSTOM);
    } finally {
      choosingRegion = false;
    }
    if (current == null && dimension.getText().isBlank()) chooseRegion();
    var dimensions = regions.values().stream().map(SiteState.Region::dimension).distinct().toList();
    if (!dimensions.isEmpty()) {
      choosingRegion = true;
      try {
        registerControl(CommandPickers.editableChoices(dimension, dimensions));
      } finally {
        choosingRegion = false;
      }
    }
  }

  private void chooseRegion() {
    if (choosingRegion || !(regionChoice.getSelectedItem() instanceof String name)) return;
    var region = regions.get(name);
    if (region == null) return;
    choosingRegion = true;
    try {
      dimension.setText(region.dimension());
      if (dimension.getClientProperty("commandPicker") instanceof JComboBox<?> picker)
        picker.setSelectedItem(region.dimension());
      cx.setText(Integer.toString(region.chunkX()));
      cz.setText(Integer.toString(region.chunkZ()));
      countX.setText(Integer.toString(region.countX()));
      countZ.setText(Integer.toString(region.countZ()));
    } finally {
      choosingRegion = false;
    }
  }

  @Override
  protected String effect(List<Invocation> frozen) {
    return "Studio will read "
        + countX.getText()
        + " by "
        + countZ.getText()
        + " chunks of "
        + dimension.getText()
        + " from "
        + server.getText()
        + ", starting at chunk "
        + cx.getText()
        + ", "
        + cz.getText()
        + ", then the server’s block list."
        + (scope().world() == null
            ? " Both are saved in this site."
            : " Studio saves the files in "
                + scope().label()
                + " under .ae-world/snapshots, .ae-world/manifests and .ae-world/registry.")
        + " The world is not"
        + " changed.";
  }

  @Override
  protected String commandName(Invocation invocation) {
    return invocation.arguments().get(2).equals("snapshot")
        ? "Fetch world snapshot"
        : "Fetch block list";
  }

  @Override
  protected @Nullable String inputProblem() {
    var x = coordinateValue(cx, cxHint, false);
    var z = coordinateValue(cz, czHint, false);
    var width = coordinateValue(countX, countXHint, true);
    var depth = coordinateValue(countZ, countZHint, true);
    boolean noDimension = dimension.getText().isBlank();
    inputHint(dimensionHint, dimension, noDimension ? "Enter the world’s dimension." : null, false);
    var regionProblems =
        x == null || z == null || width == null || depth == null
            ? List.<String>of()
            : TileGrid.problems(x, z, width, depth);
    regionHint.setText(String.join("\n", regionProblems));
    regionHint.setVisible(!regionProblems.isEmpty());
    try {
      if (!Path.of(configuration.getText()).isAbsolute())
        return "Choose an absolute path to a servers file.";
    } catch (InvalidPathException invalid) {
      return "Choose a valid servers file.";
    }
    if (!ServerConfiguration.validName(server.getText())) return "Choose a valid server name.";
    if (noDimension) return "Choose a dimension.";
    if (x == null || z == null || width == null || depth == null) return "Check the chunk fields.";
    return regionProblems.isEmpty() ? null : "Choose a region within the limits shown above.";
  }

  private static @Nullable Integer coordinateValue(JTextField field, Prose hint, boolean count) {
    var input = field.getText().strip();
    try {
      int value = Integer.parseInt(input);
      if (!count || value > 0) {
        inputHint(hint, field, null, false);
        return value;
      }
    } catch (NumberFormatException invalid) {
      // An unfinished coordinate belongs with the field, not in the command.
    }
    inputHint(
        hint,
        field,
        count ? "Enter a whole number of at least 1." : "Enter a whole number.",
        !input.isEmpty());
    return null;
  }

  @Override
  protected List<Invocation> invocations() {
    var engine = engine();
    return FetchWorld.invocations(
            engine,
            site(),
            Path.of(configuration.getText()),
            server.getText(),
            dimension.getText(),
            TileGrid.argument(integer(cx), integer(cz), integer(countX), integer(countZ)))
        .stream()
        .map(read -> read.inWorld(scope().inspection()))
        .toList();
  }

  @Override
  protected LocalCommandRuns.Entry submit(List<Invocation> frozen) {
    var entry = submitBatch(frozen, batches.apply(frozen), () -> null);
    rememberRegion();
    return entry;
  }

  /// The servers file and server are remembered by every form alike; the region is this form's.
  private void rememberRegion() {
    var memory = siteMemory();
    if (memory == null) return;
    try {
      var region =
          new SiteState.Region(
              dimension.getText().strip(),
              Integer.parseInt(cx.getText().strip()),
              Integer.parseInt(cz.getText().strip()),
              Integer.parseInt(countX.getText().strip()),
              Integer.parseInt(countZ.getText().strip()));
      memory.update(state -> state.withRegion(region));
    } catch (IllegalArgumentException unusable) {
      // The command was built from these, so this is a box the store would not keep.
    }
  }

  private static int integer(JTextField field) {
    return Integer.parseInt(field.getText().strip());
  }
}
