package org.assemblyengine.studio.workspace;

import java.nio.file.Path;

/// The artifact a surface asked to use. A version is present when that surface inspected it.
record CommandTarget(Path site, String id, String version) {
  CommandTarget {
    site = site.toAbsolutePath().normalize();
  }

  boolean changed(String currentVersion) {
    return version != null && !version.equals(currentVersion);
  }

  boolean affectedBy(CommandForm form, Path changedFile) {
    var catalog = site.resolve(form.usesPlan() ? ".ae/plans" : "receipts");
    var target = form == CommandForm.ROLLBACK ? catalog : catalog.resolve(id);
    if (form.usesPlan() && changedFile.startsWith(target)) {
      var relative = target.relativize(changedFile);
      // Published renders and inspection output can change independently of the saved plan.
      if (relative.getNameCount() > 1
          && (relative.startsWith("renders") || relative.startsWith("ir"))) return false;
    }
    return changedFile.startsWith(target) || target.startsWith(changedFile);
  }
}
