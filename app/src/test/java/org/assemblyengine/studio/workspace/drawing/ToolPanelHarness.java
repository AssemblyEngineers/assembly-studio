package org.assemblyengine.studio.workspace.drawing;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;

/// Uses the action registry and panel dispatch together, as the workspace does. Construct on the
/// EDT after deciding which source the tool is allowed to edit.
public final class ToolPanelHarness implements ActionContext, AutoCloseable {
  public interface DesignBuffer {
    String text(String path);

    default void apply(WorkspaceEdit edit, Consumer<String> done) {
      throw new AssertionError("Unexpected design edit: " + edit);
    }
  }

  public final SiteActions actions = new SiteActions();
  final List<String> forwarded = new ArrayList<>();
  public final List<String> messages = new ArrayList<>();
  public final View3dPane view;
  public final ToolPanel panel;

  public ToolPanelHarness(ServeChannel channel) {
    this(Theme.DARK, channel, path -> "original");
  }

  public ToolPanelHarness(Theme theme, ServeChannel channel, DesignBuffer source) {
    this(theme, new CatalogLanguage().server, channel, source);
  }

  ToolPanelHarness(
      Theme theme, LanguageServer language, ServeChannel channel, DesignBuffer source) {
    StudioTheme.install(theme);
    view = new View3dPane(new SwitchingScene(null), ignored -> {});
    panel = new ToolPanel(language, channel, actions, this, view, source::text, source::apply);
  }

  @Override
  public void run(String id) {
    if (id.equals("scene.mode-3d")) view.setMode(ViewMode.SCENE);
    else if (actions.has(id)) actions.run(id);
    else if (id.startsWith("tools.")) panel.run(id);
    else forwarded.add(id);
  }

  @Override
  public String commandLine(String id) {
    return null;
  }

  @Override
  public void status(String text) {
    messages.add(text);
  }

  @Override
  public SiteActions siteActions() {
    return actions;
  }

  @Override
  public String unavailableReason(String id) {
    if (actions.has(id)) return actions.unavailableReason(id);
    return id.startsWith("tools.") ? panel.unavailableReason(id) : null;
  }

  @Override
  public void close() {
    if (SwingUtilities.isEventDispatchThread()) {
      dispose();
      return;
    }
    try {
      SwingUtilities.invokeAndWait(this::dispose);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(failure);
    } catch (InvocationTargetException failure) {
      throw new IllegalStateException(failure.getCause());
    }
  }

  private void dispose() {
    panel.close();
    view.close();
    actions.close();
  }

  /// These empty retained bindings are current even when their last compile had findings.
  static final class CatalogLanguage {
    private final List<Runnable> listeners = new ArrayList<>();
    private LanguageServer.State state;
    private final boolean findings;
    List<LanguageServer.Element> elements = List.of();
    final LanguageServer server;

    CatalogLanguage() {
      this(LanguageServer.State.READY, false);
    }

    CatalogLanguage(LanguageServer.State initialState, boolean findings) {
      this.state = initialState;
      this.findings = findings;
      var fallback = new UnavailableLanguageServer();
      server =
          (LanguageServer)
              Proxy.newProxyInstance(
                  LanguageServer.class.getClassLoader(),
                  new Class<?>[] {LanguageServer.class},
                  (proxy, method, args) ->
                      switch (method.getName()) {
                        case "state" -> state;
                        case "elements" -> elements;
                        case "elementsSnapshot" ->
                            elements.isEmpty()
                                ? java.util.Optional.empty()
                                : java.util.Optional.of("1");
                        case "connectionGeneration" -> 1L;
                        case "elementsStale" -> this.findings;
                        case "onChange" -> listen((Runnable) args[0]);
                        default -> method.invoke(fallback, args);
                      });
    }

    void setState(LanguageServer.State next) {
      state = next;
      List.copyOf(listeners).forEach(Runnable::run);
    }

    private Runnable listen(Runnable listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }
  }
}
