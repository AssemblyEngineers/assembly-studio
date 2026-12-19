package org.assemblyengine.studio.agent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.studio.agent.AgentProtocol.PermissionRequest;

/// Studio's own answer to a permission request, for every agent.
///
/// An agent other than the Claude adapter ignores the rules Studio sends in `_meta`, so Studio
/// judges each request itself, by the fields the agent reports. It cannot see what actually runs:
/// this is a policy on what the agent says, not confinement.
///
/// The rules run in order and the first that applies decides:
///
/// 1. Deny a request whose choices share an id.
/// 2. Deny a command that runs an engine subcommand in [AgentPolicy#REFUSED]. No grant changes it.
/// 3. Deny a call that names a servers file or Studio's settings, and a command that has one as an
///    argument. No grant changes it.
/// 4. Allow a read or search of the site's own files.
/// 5. Allow an edit of a design file or a data file in the site, outside hidden directories.
/// 6. Allow a quiet engine command: one that only reads or checks.
/// 7. Allow what a grant of this session covers.
/// 8. Ask the builder.
public final class AgentGate {
  /// The word after `ae` of a subcommand the Always allow button can name.
  private static final Pattern WORD = Pattern.compile("[a-z][a-z-]*");

  private AgentGate() {}

  /// What Studio does with a request.
  public enum Verdict {
    ALLOW,
    DENY,
    ASK
  }

  /// Which rule decided, so a test and a record can say why.
  public enum Rule {
    AMBIGUOUS,
    REFUSED_COMMAND,
    REFUSED_PATH,
    SITE_READ,
    SITE_EDIT,
    QUIET_COMMAND,
    GRANT,
    ASKED
  }

  /// The answer and the reason for it, in Studio's words.
  ///
  /// @param verdict what to do
  /// @param rule the rule that decided
  /// @param reason a short sentence for the builder
  public record Ruling(Verdict verdict, Rule rule, String reason) {}

  /// Judges `request` by the fields in its own tool call.
  public static Ruling judge(
      PermissionRequest request, AgentPolicy policy, Collection<AgentGrant> grants) {
    return judge(request, request.tool().fields(), policy, grants);
  }

  /// Judges `request` by `call`, the fields of its tool call merged with what the agent reported of
  /// the call before, which is what the builder would be shown.
  public static Ruling judge(
      PermissionRequest request,
      AgentFields call,
      AgentPolicy policy,
      Collection<AgentGrant> grants) {
    if (request.sameIds())
      return new Ruling(
          Verdict.DENY, Rule.AMBIGUOUS, "Two of the agent’s choices had the same id.");
    var asked = AgentCall.of(request.network(), call, policy.site());
    var forbidden = forbidden(asked, policy);
    if (forbidden != null) return forbidden;
    var allowed = allowed(asked, policy);
    if (allowed != null) return allowed;
    for (var grant : grants)
      if (grant.covers(asked))
        return new Ruling(Verdict.ALLOW, Rule.GRANT, "You chose Always allow for this earlier.");
    return new Ruling(Verdict.ASK, Rule.ASKED, "Studio can’t tell that this is safe.");
  }

  /// Rules 2 and 3, which nothing overrides.
  private static Ruling forbidden(AgentCall asked, AgentPolicy policy) {
    var command = asked.command();
    if (command != null) {
      var word = command.refused(policy);
      if (word.isPresent())
        return new Ruling(
            Verdict.DENY,
            Rule.REFUSED_COMMAND,
            "Studio doesn’t let an agent run ae "
                + word.get()
                + ". It changes or reaches a world, so you run it from Studio.");
    }
    return namesRefusedPath(asked, policy)
        ? new Ruling(
            Verdict.DENY,
            Rule.REFUSED_PATH,
            "Studio keeps agents out of servers files and Studio’s settings.")
        : null;
  }

  private static boolean namesRefusedPath(AgentCall asked, AgentPolicy policy) {
    var refused = new RefusedPaths(policy);
    for (var place : asked.files())
      if (place.real().filter(refused::holds).isPresent()) return true;
    var command = asked.command();
    if (command == null) return false;
    var words = command.arguments();
    // A long command is read as far as a person would read it. The rest goes to the builder.
    for (var word : words.subList(0, Math.min(words.size(), AgentLimits.ENTRIES))) {
      if (word.startsWith("-") && !word.contains("=")) continue;
      var value = word.contains("=") ? word.substring(word.indexOf('=') + 1) : word;
      if (AgentPaths.real(value, policy.site()).filter(refused::holds).isPresent()) return true;
    }
    return false;
  }

  /// Rules 4 to 6.
  private static Ruling allowed(AgentCall asked, AgentPolicy policy) {
    if (readsOnlyTheSite(asked, policy))
      return new Ruling(
          Verdict.ALLOW,
          Rule.SITE_READ,
          asked.kind() == AgentToolText.Kind.SEARCH
              ? "Searches only files in this site."
              : "Reads only files in this site.");
    if (editsOnlyDesignAndData(asked, policy))
      return new Ruling(
          Verdict.ALLOW,
          Rule.SITE_EDIT,
          "Edits a design file or a data file in this site. Review shows the change.");
    return quiet(asked.command(), policy)
        ? new Ruling(
            Verdict.ALLOW, Rule.QUIET_COMMAND, "Runs an engine command that only reads or checks.")
        : null;
  }

  private static boolean readsOnlyTheSite(AgentCall asked, AgentPolicy policy) {
    boolean read = asked.kind() == AgentToolText.Kind.READ;
    if (!read && asked.kind() != AgentToolText.Kind.SEARCH) return false;
    // A read that names no file says nothing Studio can check. A search with none runs in the site.
    if (read && asked.files().isEmpty()) return false;
    if (asked.widePattern()) return false;
    var site = realSite(policy);
    return asked.files().stream().allMatch(place -> inside(place, site));
  }

  private static boolean editsOnlyDesignAndData(AgentCall asked, AgentPolicy policy) {
    if (asked.kind() != AgentToolText.Kind.WRITE || asked.files().isEmpty()) return false;
    var site = realSite(policy);
    return asked.files().stream()
        .allMatch(place -> inside(place, site) && reviewed(site.relativize(place.real().get())));
  }

  /// Whether Review shows a change to the file at `relative`, which is also what Studio's rules for
  /// the Claude adapter allow without asking: a `.ae` file or a file under `data`, and in no
  /// directory whose name starts with a dot.
  private static boolean reviewed(Path relative) {
    int names = relative.getNameCount();
    for (int at = 0; at < names - 1; at++)
      if (relative.getName(at).toString().startsWith(".")) return false;
    var file = relative.getFileName().toString();
    if (file.equals(".ae")) return false;
    return file.endsWith(".ae") || (names > 1 && relative.getName(0).toString().equals("data"));
  }

  private static boolean inside(AgentCall.Place place, Path site) {
    return place.real().filter(real -> real.startsWith(site)).isPresent();
  }

  private static Path realSite(AgentPolicy policy) {
    return AgentPaths.real(policy.site().toString(), policy.site()).orElse(policy.site());
  }

  /// Rule 6: exactly one of the engine forms that only reads or checks, run as Studio's own engine.
  private static boolean quiet(AgentCommand command, AgentPolicy policy) {
    if (command == null || !command.simple() || command.tokens().isEmpty()) return false;
    // An engine whose folder the sandbox would shut may fail, so it is asked about.
    if (policy.engineShut() || !AgentCommand.studioEngine(command.tokens().getFirst(), policy))
      return false;
    var rest = command.afterJson();
    if (rest.isEmpty()) return false;
    boolean plain = !command.json();
    if (rest.equals(List.of("fmt", "--check"))) return true;
    if (plain && rest.equals(List.of("--help"))) return true;
    if (plain && rest.size() == 2 && rest.get(1).equals("--help"))
      return AgentPolicy.HELP.contains(rest.getFirst());
    return AgentPolicy.QUIET.contains(rest.getFirst());
  }

  /// The Always allow Studio can offer for a request it would ask about, or nothing.
  public static Optional<AgentGrant> offer(PermissionRequest request, AgentPolicy policy) {
    return offer(request, request.tool().fields(), policy);
  }

  /// The Always allow Studio can offer for `request`, judged by `call` as [#judge] does.
  public static Optional<AgentGrant> offer(
      PermissionRequest request, AgentFields call, AgentPolicy policy) {
    if (judge(request, call, policy, List.of()).verdict() != Verdict.ASK) return Optional.empty();
    var asked = AgentCall.of(request.network(), call, policy.site());
    if (asked.command() != null) return commandGrant(asked.command(), policy);
    if (asked.host() != null) return Optional.of(new AgentGrant.Host(asked.host()));
    return asked.kind() == AgentToolText.Kind.WRITE ? fileGrant(asked, policy) : Optional.empty();
  }

  private static Optional<AgentGrant> commandGrant(AgentCommand command, AgentPolicy policy) {
    if (!command.simple()) return Optional.empty();
    var program = command.tokens().getFirst();
    var subcommand = command.subcommand();
    if (AgentCommand.studioEngine(program, policy)
        && subcommand.isPresent()
        && WORD.matcher(subcommand.get()).matches())
      return Optional.of(new AgentGrant.EngineCommand(program, subcommand.get()));
    return Optional.of(new AgentGrant.ExactCommand(command.tokens()));
  }

  /// An edit that Review does not show can be allowed for one file, when the file is in the site.
  private static Optional<AgentGrant> fileGrant(AgentCall asked, AgentPolicy policy) {
    if (asked.files().size() != 1) return Optional.empty();
    var site = realSite(policy);
    var place = asked.files().getFirst();
    if (!inside(place, site) || place.real().get().getFileName() == null) return Optional.empty();
    var real = place.real().get();
    return Optional.of(new AgentGrant.FileEdits(real, AgentSaid.of(real.getFileName().toString())));
  }

  /// The servers files and Studio's settings, where they really are.
  private static final class RefusedPaths {
    private final List<Path> refused = new ArrayList<>();
    private final List<Path> exempt = new ArrayList<>();

    RefusedPaths(AgentPolicy policy) {
      var site = realSite(policy);
      for (var secret : policy.secrets()) {
        var places = new ArrayList<Path>(List.of(secret));
        AgentPaths.real(secret.toString(), policy.site()).ifPresent(places::add);
        // A folder that holds the site is not refused whole, or the agent could touch nothing. The
        // servers files in it are listed by name, and each is refused as the file it is.
        for (var place : places) if (!site.startsWith(place)) refused.add(place);
      }
      // The engine's own folders are open to the agent's commands unless the policy shut them.
      if (!policy.engineShut() && policy.engine().isPresent())
        exempt.addAll(AgentPolicy.engineFolders(policy.engine().get()));
    }

    boolean holds(Path path) {
      if (exempt.stream().anyMatch(path::startsWith)) return false;
      return refused.stream().anyMatch(path::startsWith);
    }
  }
}
