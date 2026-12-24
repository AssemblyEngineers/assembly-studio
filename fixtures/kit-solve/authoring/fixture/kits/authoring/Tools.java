package fixture.kits.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;

public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(new Name("panel"), List.of(new Name("test_panel")), new Panel()));
  }

  /// Writes the bytes of the panel's kit, which is what its lowerer compares.
  public static final class Panel implements Solver {
    @Override
    public Outcome solve(Problem problem, Job job) {
      var element = problem.element();
      var kit = Member.optional(Member.kitFile(new Name("kit")));
      return new Solution(
          new Name("solution"),
          element.dataFileOrDefault(kit).duplicate(),
          "Fitted " + element.name().text(),
          List.of());
    }
  }
}
