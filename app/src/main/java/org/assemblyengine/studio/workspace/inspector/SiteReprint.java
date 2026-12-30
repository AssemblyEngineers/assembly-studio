package org.assemblyengine.studio.workspace.inspector;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintResult;
import org.assemblyengine.studio.serve.WorkspaceClient.SettingsGroup;
import org.jspecify.annotations.Nullable;

/// Prints a held site settings edit from the settings as they are after the check, only while what
/// the person saw of each setting it writes still stands.
///
/// @param seen the group the form was filled from
/// @param shown each setting the edit writes, and what the person saw it hold
/// @param readOnly why a group can't be edited, or null when it can
/// @param print writes the edit into the group as read at a snapshot
record SiteReprint(
    WorkspaceClient workspace,
    SettingsGroup seen,
    Map<String, Supplier<Optional<MemberValue>>> shown,
    BiFunction<SettingsGroup, Retained, @Nullable String> readOnly,
    String label,
    BiFunction<SettingsGroup, String, CompletableFuture<PrintResult>> print)
    implements Function<EditSource, CompletableFuture<PrintResult>> {
  @Override
  public CompletableFuture<PrintResult> apply(EditSource source) {
    return workspace
        .settings(source.snapshot().orElse(null))
        .thenComposeAsync(this::print, SwingUtilities::invokeLater);
  }

  private CompletableFuture<PrintResult> print(WorkspaceClient.Settings reply) {
    var group =
        reply.groups().stream()
            .filter(each ->
                each.component().equals(seen.component()) && each.group().equals(seen.group()))
            .findFirst();
    if (group.isEmpty() || !stands(group.get()))
      return WaitingPrint.refused(label + " wasn’t updated because the design changed.");
    var reason = readOnly.apply(group.get(), reply.retained());
    return reason != null
        ? WaitingPrint.refused(reason)
        : print.apply(group.get(), reply.retained().snapshot());
  }

  private boolean stands(SettingsGroup now) {
    return shown.entrySet().stream()
        .allMatch(setting -> {
          var saw = named(seen, setting.getKey());
          var is = named(now, setting.getKey());
          return saw.isPresent()
              && is.isPresent()
              && SeenValues.stands(
                  saw.get(),
                  seen.presentation().get(setting.getKey()),
                  setting.getValue().get(),
                  is.get(),
                  now.presentation().get(setting.getKey()));
        });
  }

  static Optional<Member> named(SettingsGroup group, String member) {
    return group.members().stream().filter(each -> each.name().equals(member)).findFirst();
  }
}
