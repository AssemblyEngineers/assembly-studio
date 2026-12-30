package org.assemblyengine.studio.extensions;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.ui.DialogScaffold;

public final class TestModuleServices implements Jobs, ProposedEdits, Registration {
  final List<ProposedEdits.Proposal> reviews = new ArrayList<>();
  final List<ProposedEdits.Proposal> undoSteps = new ArrayList<>();
  final List<Job> jobs = new ArrayList<>();
  final List<Request> requests = new ArrayList<>();
  final List<SurveyRequest> surveys = new ArrayList<>();
  final List<Tool> tools = new ArrayList<>();
  final List<String> checkpointStores = new ArrayList<>();
  final List<Controls.PickRequest> picks = new ArrayList<>();
  final List<Contributions.ShapeTool> shapeDrawings = new ArrayList<>();
  Optional<Contributions.LevelSettings> levelSettings = Optional.empty();
  Optional<String> shapeToolUnavailable = Optional.empty();
  final List<String> hostRuns = new ArrayList<>();
  final List<DialogScaffold> questions = new ArrayList<>();
  String hostReason;
  // Thrown in place of showing a question.
  RuntimeException questionFailure;
  boolean closed;

  ModuleContext.Services bindings() {
    return bindings(new org.assemblyengine.studio.lsp.UnavailableLanguageServer());
  }

  ModuleContext.Services bindings(org.assemblyengine.studio.lsp.LanguageServer language) {
    return bindings(language, this::tool);
  }

  /// A context with a real host for drawing tools and empty selection and camera fixtures.
  public static ModuleContext withTools(
      java.nio.file.Path root, Function<Viewport.Tool, Viewport.ToolRegistration> tools) {
    var workspace = new org.assemblyengine.studio.testkit.FakeStudioContext();
    var services =
        new TestModuleServices()
            .bindings(new org.assemblyengine.studio.lsp.UnavailableLanguageServer(), tools);
    return new ModuleContext(
        root,
        workspace.selection(),
        workspace.camera(),
        services,
        failure -> {
          throw new AssertionError(failure);
        });
  }

  private ModuleContext.Services bindings(
      org.assemblyengine.studio.lsp.LanguageServer language,
      Function<Viewport.Tool, Viewport.ToolRegistration> tools) {
    return new ModuleContext.Services(
        "test.module",
        language,
        language::buffer,
        this,
        this,
        tools,
        this::store,
        (site, element) -> {
          throw new AssertionError("No receipt service in this fixture");
        },
        id -> {
          throw new AssertionError("No receipt view in this fixture");
        },
        request -> {
          picks.add(request);
          return () -> picks.remove(request);
        },
        new ModuleContext.ShapeServices(
            tool -> shapeToolUnavailable, shapeDrawings::add, address -> levelSettings),
        new ModuleContext.HostActions() {
          @Override
          public Optional<String> unavailableReason(String actionId) {
            return Optional.ofNullable(hostReason);
          }

          @Override
          public void run(String actionId) {
            hostRuns.add(actionId);
          }

          @Override
          public Optional<String> unavailableReason(String actionId, String kit) {
            return Optional.ofNullable(hostReason);
          }

          @Override
          public void run(String actionId, String kit) {
            hostRuns.add(actionId + " " + kit);
          }
        },
        question -> {
          if (questionFailure != null) throw questionFailure;
          questions.add(question);
        },
        this);
  }

  private Registration store(String directory) {
    requireOpen();
    checkpointStores.add(directory);
    return () -> checkpointStores.remove(directory);
  }

  private Viewport.ToolRegistration tool(Viewport.Tool declaration) {
    requireOpen();
    var tool = new Tool(declaration);
    tools.add(tool);
    return tool;
  }

  public OwnedJob start(Request request) {
    requireOpen();
    requests.add(request);
    var job = new Job();
    jobs.add(job);
    return job;
  }

  public OwnedJob startSurvey(SurveyRequest request) {
    requireOpen();
    surveys.add(request);
    var job = new Job();
    jobs.add(job);
    return job;
  }

  public void review(ProposedEdits.Proposal proposal) {
    requireOpen();
    reviews.add(proposal);
  }

  public void oneUndoStep(String toolId, ProposedEdits.Proposal proposal) {
    requireOpen();
    undoSteps.add(proposal);
  }

  public void close() {
    if (closed) return;
    closed = true;
    for (var job : jobs) job.close();
  }

  private void requireOpen() {
    if (closed) throw new IllegalStateException("Test services closed");
  }

  static final class Tool implements Viewport.ToolRegistration {
    final Viewport.Tool declaration;
    final List<Consumer<Viewport.Finished>> listeners = new ArrayList<>();

    public Registration listenFinished(Consumer<Viewport.Finished> listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }

    Map<String, List<String>> picks = Map.of();
    int activations;
    boolean closed;

    Tool(Viewport.Tool declaration) {
      this.declaration = declaration;
    }

    public java.util.Optional<String> unavailableReason() {
      return closed ? java.util.Optional.of("Tool closed") : java.util.Optional.empty();
    }

    public void requestActivation(Map<String, List<String>> picks) {
      requestActivation();
      this.picks = picks;
    }

    public void requestActivation() {
      if (closed) throw new IllegalStateException("Tool closed");
      activations++;
    }

    public void close() {
      closed = true;
    }
  }

  static final class Job implements OwnedJob {
    private final List<Consumer<Update>> listeners = new ArrayList<>();
    private Update update = new Update("running", "Running test work", 0);

    public Update current() {
      return update;
    }

    public Registration follow(Consumer<Update> listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }

    public void cancel() {
      update = new Update("cancelled", "Cancelled test work", 0);
      for (var listener : List.copyOf(listeners)) listener.accept(update);
    }

    public void close() {
      cancel();
      listeners.clear();
    }
  }
}
