package org.assemblyengine.studio.workspace.command;

import java.nio.file.Path;
import java.util.Objects;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// The artifact a surface or form chose. A version binds the choice to inspected bytes.
public record CommandTarget(SiteScope scope, String id, @Nullable String version) {
  public CommandTarget(Path site, String id, @Nullable String version) {
    this(SiteScope.legacy(site.toAbsolutePath().normalize()), id, version);
  }

  public Path site() {
    return scope.root();
  }

  public CommandTarget inspected(@Nullable String version) {
    return new CommandTarget(scope, id, Objects.requireNonNull(version));
  }

  public boolean changed(@Nullable String currentVersion) {
    return version != null && !version.equals(currentVersion);
  }

  boolean affectedBy(CommandForm form, Path changedFile) {
    var catalog =
        site()
            .resolve(
                form.readsPlanTarget()
                    ? scope.store() + "/plans"
                    : scope.world() == null ? "receipts" : ".ae-world/history/entries");
    if (scope.world() != null && form.readsPlanTarget()) {
      // A second copy in the other namespace makes the selection ambiguous.
      var historical = site().resolve(".ae-world/history/legacy/plans").resolve(id);
      if (changedFile.startsWith(historical) || historical.startsWith(changedFile)) return true;
      if (changedFile.equals(site().resolve(".ae-world/format.json"))) return true;
    }
    var target = form == CommandForm.ROLLBACK ? catalog : catalog.resolve(id);
    if (form.readsPlanTarget() && changedFile.startsWith(target)) {
      var relative = target.relativize(changedFile);
      // Published renders and inspection output can change independently of the saved plan.
      if (relative.getNameCount() > 1
          && (relative.startsWith("renders") || relative.startsWith("ir"))) return false;
    }
    return changedFile.startsWith(target) || target.startsWith(changedFile);
  }
}
