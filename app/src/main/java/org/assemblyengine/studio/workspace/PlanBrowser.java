package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JDialog;
import javax.swing.JTabbedPane;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.RenderPanel;
import org.assemblyengine.studio.ui.Tabs;

/// Read-only inspection of explicitly selected stored plan manifests.
public final class PlanBrowser extends ArtifactBrowser {
  interface Backend {
    PlanInspection.Discovery discover();

    PlanInspection.Result inspect(String id);

    default InspectionRecordInspection.Result inspectRecord(String id, PlanInspection.Result plan) {
      return null;
    }
  }

  public static JDialog chooseDirectory(Component parent) {
    return chooseDirectory(parent, null);
  }

  public static JDialog chooseDirectory(Component parent, ActionContext actions) {
    return FilePickers.folder(parent, "Open plan folder", "Open plan folder", null)
        .map(directory -> {
          var dialog = showDirectory(parent, directory);
          if (actions != null) attachActions(dialog, actions);
          return dialog;
        })
        .orElse(null);
  }

  public static JDialog showDirectory(Component parent, Path directory) {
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
        return presentation(id, PlanInspection.inspectDirectory(selected), null, location);
      }
    };
  }

  PlanBrowser(Path directory, Runnable close) {
    this(directoryBackend(directory), new DirectoryRenders(directory), close);
  }

  private PlanBrowser(ArtifactBrowser.Backend backend, DirectoryRenders renders, Runnable close) {
    super("Plan", backend, close, renders, true);
    heading("Inspect the saved plan in this folder.");
    useDetailTabs(renders.tabs);
  }

  private static final class DirectoryRenders implements SelectionListener {
    private final JTabbedPane tabs = Tabs.create();
    private final RenderPanel panel;
    private String inspectedId;

    DirectoryRenders(Path directory) {
      Path selected = directory.toAbsolutePath().normalize();
      panel =
          RenderPanel.readOnly(
              new RenderPanel.Backend() {
                public RenderInspection.Result inspect(String id) {
                  return RenderInspection.inspectDirectory(selected, id);
                }

                public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
                  return RenderImage.readDirectory(selected, id, entry);
                }
              });
      tabs.getAccessibleContext().setAccessibleName("Plan evidence");
      tabs.addTab("Renders", panel);
      tabs.addChangeListener(event -> {
        if (inspectedId != null
            && tabs.getSelectedComponent() == panel
            && panel.selectedPlanId() == null) panel.showPlan(inspectedId);
      });
    }

    public void clear() {
      // Clearing the selection also invalidates any render read still on a worker.
      inspectedId = null;
      panel.clearPlan();
      int renderTab = tabs.indexOfComponent(panel);
      tabs.setEnabledAt(renderTab, false);
      if (renderTab > 0) tabs.setSelectedIndex(0);
    }

    public void inspected(String id, Object payload) {
      if (payload instanceof PlanInspection.Result plan && plan.manifest() != null) {
        inspectedId = id;
        tabs.setEnabledAt(tabs.indexOfComponent(panel), true);
      }
    }
  }

  interface Selection {
    void clear();

    void inspected(String id, PlanInspection.Result result);
  }

  PlanBrowser(Backend backend) {
    this(backend, () -> {});
  }

  PlanBrowser(Backend backend, Runnable close) {
    this(backend, close, null);
  }

  PlanBrowser(Backend backend, Runnable close, Selection selection) {
    super(
        "Plan",
        backend == null ? null : adapt(backend),
        close,
        new ArtifactBrowser.SelectionListener() {
          public void clear() {
            if (selection != null) selection.clear();
          }

          public void inspected(String id, Object payload) {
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
        return presentation(id, plan, record, null);
      }
    };
  }

  private static Inspection presentation(
      String id,
      PlanInspection.Result plan,
      InspectionRecordInspection.Result record,
      String location) {
    boolean standalone = location != null;
    boolean read = plan.manifest() != null;
    String summary = format(id, plan, location);
    String diagnostic =
        (read ? "" : "Plan ID: " + id + "\n" + plan.reason()) + formatRecord(record);
    var recovery =
        read || plan.usesOlderFormat()
            ? standalone ? Recovery.OPEN_SITE : Recovery.CREATE_PLAN
            : plan.readFailed()
                ? Recovery.RETRY
                : standalone ? Recovery.OPEN_PLAN_FOLDER : Recovery.CREATE_PLAN;
    return new Inspection(
        summary, plan, diagnostic.isBlank() ? null : diagnostic.stripLeading(), read, recovery);
  }

  static String formatRecord(InspectionRecordInspection.Result result) {
    if (result == null) return "";
    var text =
        new StringBuilder("\n\n")
            .append(
                switch (result.status()) {
                  case UNVERIFIED -> "Inspection record: Saved";
                  case ABSENT -> "No inspection record saved.";
                  case CANCELLED -> "Inspection stopped.";
                  default -> "Studio couldn't read the inspection record.";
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

  private static String format(String id, PlanInspection.Result result, String location) {
    var manifest = result.manifest();
    boolean standalone = location != null;
    if (manifest == null) {
      var problem = planProblem(id, result);
      return standalone ? problem + "\n\n" + location : problem;
    }
    var text = new StringBuilder("Saved plan ").append(manifest.planId());
    if (standalone)
      text.append("\n\n").append(PlanEvidence.inspect(result, false, false).summary());
    text.append("\n\n")
        .append(result.reason())
        .append("\n\nBlocking findings: ")
        .append(manifest.blocking() ? "Yes" : "No");
    if (standalone) text.append("\n\n").append(location);
    for (var fact : manifestFacts(manifest))
      text.append("\n\n").append(fact.label()).append(": ").append(fact.value());
    if (standalone)
      text.append("\n\nStudio can't look up this plan's inspection record without its site.");
    return text.toString();
  }

  private static String planProblem(String id, PlanInspection.Result result) {
    if (result.usesOlderFormat()) return "This plan uses an older file format.";
    if (result.status() == PlanInspection.Status.ABSENT
        || result.status() == PlanInspection.Status.PARTIAL)
      return "Plan " + CommandDefaults.shortId(id) + " is missing files.";
    return "Studio couldn't read plan " + CommandDefaults.shortId(id) + ".";
  }
}
