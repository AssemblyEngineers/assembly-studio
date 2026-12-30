package org.assemblyengine.studio.workspace.command;

import java.nio.file.Path;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The artifact a surface or form chose. A version binds the choice to inspected bytes.
public record CommandTarget(Path site, String id, @Nullable String version) {
  public CommandTarget {
    site = site.toAbsolutePath().normalize();
  }

  public CommandTarget inspected(@Nullable String version) {
    return new CommandTarget(site, id, Objects.requireNonNull(version));
  }

  public boolean changed(@Nullable String currentVersion) {
    return version != null && !version.equals(currentVersion);
  }

  boolean affectedBy(CommandForm form, Path changedFile) {
    var catalog = site.resolve(form.readsPlanTarget() ? ".ae/plans" : "receipts");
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
