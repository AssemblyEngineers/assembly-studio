package org.assemblyengine.studio.workspace.site;

import java.awt.Component;
import java.nio.file.Path;
import java.util.Objects;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.PathText;

/// The question Studio asks before it starts a site's Engine or loads its approved extensions. A
/// site that New world from a server made and finished is not asked about: the wizard records trust
/// for it when it finishes.
public final class TrustDialog {
  private static final String RUN = "Trust this site";

  private TrustDialog() {}

  /// Returns true only for Trust this site. Escape is the same as Cancel.
  public static boolean ask(Component parent, Path site) {
    return ask(parent, SiteScope.legacy(site));
  }

  public static boolean ask(Component parent, SiteScope scope) {
    var scaffold = createScaffold(scope);
    var trusted = new boolean[1];
    // createScaffold gives it a primary button.
    Objects.requireNonNull(scaffold.primaryButton()).addActionListener(event -> trusted[0] = true);
    scaffold.showModal(parent, scope.world() == null ? "Trust site" : "Trust world");
    return trusted[0];
  }

  public static DialogScaffold createScaffold(Path site) {
    return createScaffold(SiteScope.legacy(site));
  }

  public static DialogScaffold createScaffold(SiteScope scope) {
    var site = scope.root();
    boolean world = scope.world() != null;
    var scaffold = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    scaffold.heading("Trust " + scope.label() + " to run the engine?");
    scaffold.intro(
        "The engine checks your designs and builds the preview. It receives unsaved edits "
            + (world
                ? "and can run code from this world’s extensions. "
                : "and can run code from this site’s extensions. ")
            + "Studio can also load extensions you’ve already approved. "
            + (world ? "Trust only worlds you know." : "Trust only sites you know."));
    Objects.requireNonNull(scaffold.introText())
        .getAccessibleContext()
        .setAccessibleName(
            world ? "What trusting this world allows" : "What trusting this site allows");
    // One line with the home folder as ~: a wrapped absolute path took three lines and showed the
    // account name. The full path stays in the tooltip, the accessible description and Copy.
    var path = PathText.of(site, "text-primary");
    path.setName("trustSitePath");
    path.getAccessibleContext().setAccessibleName(world ? "World path" : "Site path");
    scaffold.body(FormLayout.form().field(world ? "World" : "Site", path));
    scaffold.closeLabel("Cancel").cancelByDefault();
    var run = scaffold.primary(world ? "Trust this world" : RUN);
    run.setName("trustSite");
    // Trusting closes the dialog; the caller reads which button did it.
    run.addActionListener(event -> scaffold.dismiss());
    return scaffold;
  }
}
