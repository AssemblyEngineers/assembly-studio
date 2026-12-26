package org.assemblyengine.studio.extensions;

import java.awt.Toolkit;
import java.util.List;
import java.util.Optional;
import javax.swing.JLabel;
import javax.swing.Timer;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;

/// A second extension's Studio module, written only against studio-api, for tests of two modules in
/// one site. [StandInComponent] packs it into a component, so Studio loads it from its own jar.
public final class StandInModule implements StudioModule, ProfileSource {
  /// The width of its picture for a span's structure type, which tells it from another module's.
  public static final int PICTURE_WIDTH = 7;

  @Override
  public void start(StudioContext context) {
    context.action(action("measure", "Measure with the stand-in"));
    context.action(action("section", "Section with the stand-in"));
    context.toolbar(
        new Contributions.ToolbarGroup("tools", "Stand-in tools", List.of("measure", "section")));
    var details = new JLabel("Stand-in details");
    details.setName("standin.details");
    context.inspector(
        new Contributions.InspectorSection("details", "Stand-in details", () -> details));
    var marks = marks();
    context.overlay("marks", () -> marks);
    context.profile("outline", this);
    context.pictures(
        new Contributions.ElementPictures() {
          @Override
          public boolean pictures(String kind, String member) {
            return kind.equals("test_span") && member.equals("type");
          }

          @Override
          public Optional<Contributions.Picture> picture(String element) {
            var line =
                new Contributions.Picture.Stroke(
                    List.of(
                        new Contributions.Picture.Point(0, 0),
                        new Contributions.Picture.Point(PICTURE_WIDTH, 1)));
            return Optional.of(new Contributions.Picture(PICTURE_WIDTH, 1, List.of(line)));
          }
        });
  }

  private static Contributions.Action action(String id, String title) {
    return new Contributions.Action(
        id, title, title + ".", Optional.empty(), Optional.empty(), Optional::empty, () -> {});
  }

  /// A block beside the test extension's marks, keyed under the same word as one of its legends.
  private static Viewport.Overlay marks() {
    return new Viewport.Overlay(
        List.of(
            new Viewport.ShadedColumn(
                new Workspace.Point(8, 3, 4), new Workspace.Point(9, 6, 5), "cad-role-4")),
        List.of(new Viewport.LegendEntry("Fill", "cad-role-4")),
        "");
  }

  @Override
  public List<Line> lines() {
    return List.of(new Line("Target", List.of(new Point(0, 60), new Point(17, 62))));
  }

  @Override
  public Registration listen(Runnable changed) {
    return () -> {};
  }

  @Override
  public void close() {}

  /// A module that publishes its pictures and then lets events run before its start returns, as one
  /// that shows a dialog while it starts does.
  public static final class Pumping implements StudioModule {
    @Override
    public void start(StudioContext context) {
      new StandInModule().start(context);
      var loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
      var timer = new Timer(200, event -> loop.exit());
      timer.setRepeats(false);
      timer.start();
      loop.enter();
    }

    @Override
    public void close() {}
  }

  /// A module that loads and then fails to start.
  public static final class Broken implements StudioModule {
    @Override
    public void start(StudioContext context) {
      throw new IllegalStateException("The stand-in does not start");
    }

    @Override
    public void close() {}
  }
}
