package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.CommandDefaults.Choices;
import org.assemblyengine.studio.workspace.CommandDefaults.PlanDetails;
import org.assemblyengine.studio.workspace.CommandDefaults.Regions;

/// Form tests name just the choices that matter. Real artifact discovery is tested separately.
final class CommandFixture {
  static final String PLAN_A = "p-aaaaaaaaaaaaaaaa";
  static final String PLAN_B = "p-bbbbbbbbbbbbbbbb";

  private final Path site;
  private Choices snapshots = Choices.from(List.of());
  private Choices registries = Choices.from(List.of());
  private Choices plans = Choices.from(List.of());
  private Choices receipts = Choices.from(List.of());
  private List<String> rollback = List.of();
  private Map<String, String> kinds = Map.of();
  private Map<String, List<String>> views = Map.of();
  private Map<String, List<String>> renders = Map.of();
  private ServerChoices server;
  private Regions regions = new Regions(null, Map.of());
  private String archive = "";

  CommandFixture(Path site) {
    this.site = site;
    server = new ServerChoices(site.resolveSibling("servers.json"), List.of(), "", null);
  }

  static CommandFixture recorded(Path site) {
    return new CommandFixture(site)
        .plans(List.of(PLAN_A, PLAN_B), PLAN_A)
        .receipts(List.of("r-000000000002", "r-000000000001"), "r-000000000002")
        .rollback(List.of("r-000000000002"));
  }

  static CommandDefaults recorded(Path site, Map<String, List<String>> renders) {
    return recorded(site).renders(renders).build();
  }

  CommandFixture servers(Path configuration, List<String> names, String preferred) {
    server = new ServerChoices(configuration, names, preferred, null);
    return this;
  }

  CommandFixture regions(SiteState.Region current, Map<String, SiteState.Region> named) {
    regions = new Regions(current, named);
    return this;
  }

  CommandFixture snapshots(List<String> ids, String preferred) {
    snapshots = new Choices(ids, preferred);
    return this;
  }

  CommandFixture registries(List<String> ids, String preferred) {
    registries = new Choices(ids, preferred);
    return this;
  }

  CommandFixture plans(List<String> ids, String preferred) {
    plans = new Choices(ids, preferred);
    return this;
  }

  CommandFixture receipts(List<String> ids, String preferred) {
    receipts = new Choices(ids, preferred);
    return this;
  }

  CommandFixture rollback(List<String> ids) {
    rollback = ids;
    return this;
  }

  CommandFixture kinds(Map<String, String> recorded) {
    kinds = recorded;
    return this;
  }

  CommandFixture views(Map<String, List<String>> saved) {
    views = saved;
    return this;
  }

  CommandFixture renders(Map<String, List<String>> saved) {
    renders = saved;
    return this;
  }

  CommandFixture archive(String path) {
    archive = path;
    return this;
  }

  CommandDefaults build() {
    return new CommandDefaults(
        site,
        snapshots,
        registries,
        plans,
        new PlanDetails(views, renders, Map.of()),
        new ReceiptChoices(receipts, rollback, kinds),
        server,
        regions,
        new CommandDefaults.LocalFiles(AssetArchiveStore.NONE, archive, new InspectorStore(null)),
        Map.of());
  }
}
