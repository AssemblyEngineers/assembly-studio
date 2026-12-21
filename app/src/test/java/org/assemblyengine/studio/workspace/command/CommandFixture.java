package org.assemblyengine.studio.workspace.command;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection.RecordedStatus;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.CommandDefaults.Choices;
import org.assemblyengine.studio.workspace.command.CommandDefaults.PlanDetails;
import org.assemblyengine.studio.workspace.command.CommandDefaults.Regions;

/// Form tests name just the choices that matter. Real artifact discovery is tested separately.
public final class CommandFixture {
  public static final String PLAN_A = "p-aaaaaaaaaaaaaaaa";
  public static final String PLAN_B = "p-bbbbbbbbbbbbbbbb";

  private final Path site;
  private Choices snapshots = Choices.from(List.of());
  private Choices registries = Choices.from(List.of());
  private Choices plans = Choices.from(List.of());
  private Choices receipts = Choices.from(List.of());
  private List<String> rollback = List.of();
  private String receiptStoreProblem;
  private Map<String, RecordedStatus> receiptStatuses = Map.of();
  private Map<String, List<String>> views = Map.of();
  private Map<String, List<SavedRender>> renders = Map.of();
  private ServerChoices server;
  private Regions regions = new Regions(null, Map.of());
  private String archive = "";
  private InspectorStore inspector = new InspectorStore(null);

  public CommandFixture(Path site) {
    this.site = site;
    server = new ServerChoices(site.resolveSibling("servers.json"), List.of(), "", null);
  }

  public static CommandFixture recorded(Path site) {
    return new CommandFixture(site)
        .plans(List.of(PLAN_A, PLAN_B), PLAN_A)
        .receipts(List.of("r-000000000002", "r-000000000001"), "r-000000000002")
        .rollback(List.of("r-000000000002"));
  }

  public static CommandDefaults recorded(Path site, Map<String, List<String>> renders) {
    return recorded(site).renders(renders).build();
  }

  public CommandFixture servers(Path configuration, List<String> names, String preferred) {
    server = new ServerChoices(configuration, names, preferred, null);
    return this;
  }

  public CommandFixture regions(SiteState.Region current, Map<String, SiteState.Region> named) {
    regions = new Regions(current, named);
    return this;
  }

  public CommandFixture snapshots(List<String> ids, String preferred) {
    snapshots = new Choices(ids, preferred);
    return this;
  }

  public CommandFixture registries(List<String> ids, String preferred) {
    registries = new Choices(ids, preferred);
    return this;
  }

  public CommandFixture plans(List<String> ids, String preferred) {
    plans = new Choices(ids, preferred);
    return this;
  }

  public CommandFixture receipts(List<String> ids, String preferred) {
    receipts = new Choices(ids, preferred);
    return this;
  }

  public CommandFixture rollback(List<String> ids) {
    rollback = ids;
    return this;
  }

  /// Why Roll back can't use the site's receipt store, as the store inspection words it.
  public CommandFixture receiptStoreProblem(String problem) {
    receiptStoreProblem = problem;
    return this;
  }

  public CommandFixture receiptStatuses(Map<String, RecordedStatus> recorded) {
    receiptStatuses = recorded;
    return this;
  }

  public CommandFixture views(Map<String, List<String>> saved) {
    views = saved;
    return this;
  }

  public CommandFixture savedRenders(String plan) {
    plans(List.of(plan), plan);
    var manifest = PlanInspection.inspect(site, plan).manifest();
    views = manifest == null ? Map.of() : Map.of(plan, manifest.views());
    renders = Map.of(plan, SavedRender.listed(site, plan));
    return this;
  }

  public CommandFixture renders(Map<String, List<String>> saved) {
    var index = new java.util.HashMap<String, List<SavedRender>>();
    saved.forEach(
        (plan, paths) -> index.put(plan, paths.stream().map(path -> render(plan, path)).toList()));
    renders = index;
    return this;
  }

  private static SavedRender render(String plan, String path) {
    var parts = Path.of(path).getFileName().toString().split("\\.");
    var point = new RenderInspection.Position(0, 0, 0);
    var entry =
        new RenderInspection.Rendered(
            parts[0],
            parts[1],
            new RenderInspection.Provenance("sha256:" + "0".repeat(64), "0".repeat(16)),
            new RenderInspection.Frame(point, point),
            new RenderInspection.Counts(0, 0, 0, 0));
    return new SavedRender(
        plan,
        entry,
        new SavedRender.FileStamp(null, 0, java.nio.file.attribute.FileTime.fromMillis(0)));
  }

  public CommandFixture archive(String path) {
    archive = path;
    return this;
  }

  CommandFixture inspector(InspectorStore store) {
    inspector = store;
    return this;
  }

  public CommandDefaults build() {
    return new CommandDefaults(
        site,
        snapshots,
        registries,
        plans,
        new PlanDetails(views, renders, Map.of()),
        new ReceiptChoices(receipts, rollback, receiptStatuses, receiptStoreProblem),
        server,
        regions,
        new CommandDefaults.LocalFiles(
            AssetArchiveStore.NONE, archive, inspector, inspector.read()),
        Map.of());
  }
}
