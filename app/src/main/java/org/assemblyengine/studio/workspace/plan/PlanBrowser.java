package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import javax.swing.JDialog;
import javax.swing.JTabbedPane;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.RenderPanel;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.jspecify.annotations.Nullable;

/// Read-only inspection of explicitly selected stored plan manifests.
public final class PlanBrowser extends ArtifactBrowser {
  interface Backend {
    PlanInspection.Discovery discover();

    PlanInspection.Result inspect(String id);

    default InspectionRecordInspection.@Nullable Result inspectRecord(
        String id, PlanInspection.Result plan) {
      return null;
    }
  }

  public static @Nullable JDialog chooseDirectory(@Nullable Component parent) {
    return chooseDirectory(parent, null);
  }

  public static @Nullable JDialog chooseDirectory(
      @Nullable Component parent, @Nullable ActionContext actions) {
    return FilePickers.folder(parent, "Open plan folder", "Open plan folder", null)
        .map(directory -> {
          var dialog = showDirectory(parent, directory);
          if (actions != null) attachActions(dialog, actions);
          return dialog;
        })
        .orElse(null);
  }

  public static JDialog showDirectory(@Nullable Component parent, Path directory) {
    return show(parent, "Open plan folder", close -> new PlanBrowser(directory, close));
  }

  private static ArtifactBrowser.Backend directoryBackend(Path directory) {
    Path selected = directory.toAbsolutePath().normalize();
    String id =
        selected.getFileName() == null ? selected.toString() : selected.getFileName().toString();
    String location = "Selected folder: " + selected + "\nPlan ID from folder name: " + id;
    return new ArtifactBrowser.Backend() {
      public Listing discover() {
        return new Listing(List.of(id), location + "\n\nSelect the plan to see what it contains.");
      }

      public String inspect(String id) {
        return inspectSelection(id).text();
      }

      public Inspection inspectSelection(String id) {
        var manifest = observeManifest(selected, id);
        var plan = PlanInspection.inspectDirectory(selected);
        var renders = new DirectoryRenderAccess(selected, manifest, plan.version());
        return presentation(id, plan, null, location, renders);
      }
    };
  }

  PlanBrowser(Path directory, Runnable close) {
    this(directoryBackend(directory), new DirectoryRenders(), close);
  }

  private PlanBrowser(ArtifactBrowser.Backend backend, DirectoryRenders renders, Runnable close) {
    super("Plan", backend, close, renders, true);
    heading("Inspect the saved plan in this folder.");
    useDetailTabs(renders.tabs);
  }

  private static final class DirectoryRenders implements SelectionListener {
    private final JTabbedPane tabs = Tabs.create();
    private final StudioPanel unselected = new StudioPanel();
    private @Nullable RenderPanel panel;
    private @Nullable String inspectedId;

    DirectoryRenders() {
      tabs.getAccessibleContext().setAccessibleName("Plan details and renders");
      tabs.addTab("Renders", unselected);
      tabs.addChangeListener(event -> {
        if (inspectedId != null
            && panel != null
            && tabs.getSelectedComponent() == panel
            && panel.selectedPlanId() == null) panel.showPlan(inspectedId);
      });
    }

    public void clear() {
      // Clearing the selection also invalidates any render read still on a worker.
      inspectedId = null;
      if (panel != null) {
        panel.close();
        panel = null;
        tabs.setComponentAt(renderTab(), unselected);
      }
      tabs.setEnabledAt(renderTab(), false);
      if (tabs.getTabCount() > 1) tabs.setSelectedIndex(0);
    }

    public void inspected(String id, @Nullable Object payload) {
      if (payload instanceof DirectoryRenderAccess access && access.version() != null) {
        inspectedId = id;
        panel = RenderPanel.readOnly(access);
        tabs.setComponentAt(renderTab(), panel);
        tabs.setEnabledAt(renderTab(), true);
      }
    }

    private int renderTab() {
      return tabs.getTabCount() - 1;
    }
  }

  private static SitePath.@Nullable Observation observeManifest(Path directory, String id) {
    if (!id.matches("p-[0-9a-f]{16}")) return null;
    try {
      return SitePath.observe(directory, Path.of("manifest.json"));
    } catch (IOException | SecurityException unavailable) {
      // Plan inspection supplies the summary diagnostic. Without this observation renders are
      // refused.
      return null;
    }
  }

  /// A render read belongs to the folder and manifest that supplied the summary.
  private record DirectoryRenderAccess(
      Path directory, SitePath.@Nullable Observation manifest, @Nullable String version)
      implements RenderPanel.Backend {
    public RenderInspection.Result inspect(String id) {
      try {
        verifyPlan(id);
        var result = RenderInspection.inspectDirectory(directory, id);
        verifyPlan(id);
        return result;
      } catch (IOException changed) {
        return new RenderInspection.Result(
            RenderInspection.Status.REFUSED,
            Objects.requireNonNullElse(changed.getMessage(), changed.toString()),
            List.of());
      }
    }

    public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
      try {
        verifyPlan(id);
        verifyEntry(id, entry);
        var image = RenderImage.readDirectory(directory, id, entry);
        if (image.image() == null) return image;
        verifyEntry(id, entry);
        verifyPlan(id);
        return image;
      } catch (IOException changed) {
        return new RenderImage.Result(
            RenderImage.Status.REFUSED,
            Objects.requireNonNullElse(changed.getMessage(), changed.toString()),
            null);
      }
    }

    private void verifyPlan(String id) throws IOException {
      if (Thread.currentThread().isInterrupted())
        throw new InterruptedIOException("Render reading stopped.");
      try {
        // Renders are only shown for a selection that has a version.
        if (Objects.requireNonNull(version)
            .equals(PlanDesignInputs.readManifest(manifest, id).manifestFingerprint())) return;
      } catch (IOException | IllegalArgumentException | SecurityException changed) {
        throw new IOException("The plan’s files changed. Refresh to inspect it again.", changed);
      }
      throw new IOException("The saved plan changed. Refresh to inspect it again.");
    }

    private void verifyEntry(String id, RenderInspection.Rendered entry) throws IOException {
      if (Thread.currentThread().isInterrupted())
        throw new InterruptedIOException("Render reading stopped.");
      var current = RenderInspection.inspectDirectory(directory, id);
      if (current.status() != RenderInspection.Status.UNVERIFIED)
        throw new IOException(current.reason());
      if (!current.entries().contains(entry))
        throw new IOException("The saved render list changed. Refresh to read it again.");
    }
  }

  interface Selection {
    void clear();

    void inspected(String id, PlanInspection.Result result);
  }

  PlanBrowser(@Nullable Backend backend) {
    this(backend, () -> {});
  }

  PlanBrowser(@Nullable Backend backend, Runnable close) {
    this(backend, close, null);
  }

  PlanBrowser(@Nullable Backend backend, Runnable close, @Nullable Selection selection) {
    super(
        "Plan",
        backend == null ? null : adapt(backend),
        close,
        new ArtifactBrowser.SelectionListener() {
          public void clear() {
            if (selection != null) selection.clear();
          }

          public void inspected(String id, @Nullable Object payload) {
            if (selection != null && payload instanceof PlanInspection.Result result)
              selection.inspected(id, result);
          }
        });
  }

  private static ArtifactBrowser.Backend adapt(Backend backend) {
    return new ArtifactBrowser.Backend() {
      public Listing discover() {
        var result = backend.discover();
        if (result.status() != PlanInspection.DiscoveryStatus.AVAILABLE
            && result.status() != PlanInspection.DiscoveryStatus.ABSENT)
          return new Listing(List.of(), result.reason(), false);
        return new Listing(
            result.planIds(),
            result.planIds().isEmpty()
                ? "Saved plans appear here."
                : "Select a plan to see what it contains.");
      }

      public String inspect(String id) {
        return inspectSelection(id).text();
      }

      public Inspection inspectSelection(String id) {
        var plan = backend.inspect(id);
        var record = backend.inspectRecord(id, plan);
        return presentation(id, plan, record, null, plan);
      }
    };
  }

  private static Inspection presentation(
      String id,
      PlanInspection.Result plan,
      InspectionRecordInspection.@Nullable Result record,
      @Nullable String location,
      Object payload) {
    boolean standalone = location != null;
    boolean read = plan.manifest() != null;
    String summary = format(id, plan, location);
    String diagnostic =
        (read ? "" : "Plan ID: " + id + "\n" + plan.reason()) + formatRecord(record);
    var recovery =
        read || plan.usesOlderFormat()
            ? standalone ? Recovery.NONE : Recovery.CREATE_PLAN
            : plan.readFailed()
                ? Recovery.RETRY
                : standalone ? Recovery.OPEN_PLAN_FOLDER : Recovery.CREATE_PLAN;
    return new Inspection(
        summary, payload, diagnostic.isBlank() ? null : diagnostic.stripLeading(), read, recovery);
  }

  static String formatRecord(InspectionRecordInspection.@Nullable Result result) {
    if (result == null) return "";
    var text =
        new StringBuilder("\n\n")
            .append(
                switch (result.status()) {
                  case UNVERIFIED -> "Inspection record: Saved";
                  case ABSENT -> "No inspection record saved.";
                  case CANCELLED -> "Inspection stopped.";
                  default -> "Studio couldn’t read the inspection record.";
                });
    if (result.status() != InspectionRecordInspection.Status.ABSENT) {
      text.append("\n").append(result.reason());
    }
    if (result.record() != null) {
      var record = result.record();
      text.append("\nName recorded on the inspection: ")
          .append(record.by())
          .append("\nWorld snapshot: ")
          .append(record.snapshot());
      for (var render : record.renders())
        text.append("\n\nRecorded render: ")
            .append(render.file())
            .append("\nRecorded hash: ")
            .append(render.hash());
    }
    return text.toString();
  }

  record ManifestFact(String label, String value) {}

  static List<ManifestFact> manifestFacts(PlanInspection.Manifest manifest) {
    var source = manifest.provenance();
    return List.of(
        new ManifestFact("Elements", Integer.toString(manifest.elementCount())),
        new ManifestFact("Engine model ID", source.model()),
        new ManifestFact("World snapshot", source.snapshot()),
        new ManifestFact("Engine build", source.engineBuild()));
  }

  private static String format(String id, PlanInspection.Result result, @Nullable String location) {
    var manifest = result.manifest();
    boolean standalone = location != null;
    if (manifest == null) {
      var problem = planProblem(id, result);
      return standalone ? problem + "\n\n" + location : problem;
    }
    var text = new StringBuilder("Saved plan ").append(manifest.planId());
    if (standalone) text.append("\n\n").append(PlanEvidence.inspect(result).summary());
    text.append("\n\n")
        .append(result.reason())
        .append("\n\nBlocking findings: ")
        .append(manifest.blocking() ? "Yes" : "No");
    if (standalone) text.append("\n\n").append(location);
    for (var fact : manifestFacts(manifest))
      text.append("\n\n").append(fact.label()).append(": ").append(fact.value());
    if (standalone)
      text.append("\n\nStudio can’t look up this plan’s inspection record without its site.");
    return text.toString();
  }

  private static String planProblem(String id, PlanInspection.Result result) {
    if (result.usesOlderFormat()) return "This plan uses an older file format.";
    if (result.status() == PlanInspection.Status.ABSENT
        || result.status() == PlanInspection.Status.PARTIAL)
      return "Plan " + CommandDefaults.shortId(id) + " is missing files.";
    return "Studio couldn’t read plan " + CommandDefaults.shortId(id) + ".";
  }
}
