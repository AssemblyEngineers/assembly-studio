/// Headless tests for Studio extensions. Use [FakeStudioContext] to drive a module with recorded
/// inputs and read back its overlays and profiles, [StudioModuleChecks] to check what it releases,
/// [PaneScreenshots] to paint its pane, [DrawingScreenshots] to paint its profile, overlays and
/// pictures, and [TokenLint] to check its source for common token mistakes.
///
/// This selection pane reads the initial selection, updates from workspace notifications and owns
/// both registrations. Test shutdown before painting a fresh instance in all three themes.
///
/// ```java
/// import java.io.IOException;
/// import java.nio.file.Path;
/// import java.util.ArrayList;
/// import java.util.List;
/// import java.util.function.Consumer;
/// import javax.swing.DefaultListModel;
/// import javax.swing.JList;
/// import javax.swing.JScrollPane;
/// import org.assemblyengine.studio.api.Contributions.Pane;
/// import org.assemblyengine.studio.api.Registration;
/// import org.assemblyengine.studio.api.StudioContext;
/// import org.assemblyengine.studio.api.StudioModule;
/// import org.assemblyengine.studio.api.Workspace;
/// import org.assemblyengine.studio.testkit.PaneScreenshots;
/// import org.assemblyengine.studio.testkit.StudioModuleChecks;
/// import org.junit.jupiter.api.Test;
/// import org.junit.jupiter.api.io.TempDir;
///
/// class SelectionPaneTest {
///   @Test
///   void checksAndPaintsSelectionPane(@TempDir Path output) throws IOException {
///     StudioModuleChecks.assertClosesCleanly(new SelectionPane());
///     PaneScreenshots.paint(new SelectionPane(), "selected-elements", output);
///   }
///
///   private static final class SelectionPane implements StudioModule {
///     private final List<Registration> registrations = new ArrayList<>();
///
///     @Override
///     public void start(StudioContext context) {
///       var names = new DefaultListModel<String>();
///       Consumer<Workspace.Selected> update = snapshot -> {
///         names.clear();
///         snapshot.elements().forEach(element -> names.addElement(element.id()));
///       };
///       var selection = context.selection();
///       update.accept(selection.current());
///       registrations.add(selection.listen(update));
///       registrations.add(context.pane(new Pane(
///           "selected-elements", "Selected elements", "right",
///           () -> new JScrollPane(new JList<>(names)))));
///     }
///
///     @Override
///     public void close() {
///       registrations.reversed().forEach(Registration::close);
///       registrations.clear();
///     }
///   }
/// }
/// ```
package org.assemblyengine.studio.testkit;
