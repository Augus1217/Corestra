package dev.nquangit.corestra.scenario;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Functions and scenario tests of the current Burp project (extension data). Thread-safe. */
public interface ScenarioProject {
    List<ProjectFunction> functions();
    Optional<ProjectFunction> function(String id);
    void saveFunction(ProjectFunction function);
    /** Also takes the function out of every test that uses it. */
    void deleteFunction(String id);
    List<ScenarioTest> tests();
    Optional<ScenarioTest> test(String id);
    /** Stores all of it, or nothing when that fails. */
    void save(Collection<ProjectFunction> functions, Collection<ScenarioTest> tests);
    default void saveTest(ScenarioTest test) { save(List.of(), List.of(test)); }
    /** The test and its last run. */
    void deleteTest(String id);
    /** The last run stored for the test; request texts of OK cases are not in it. */
    Optional<ScenarioRun> lastRun(String testId);
    /** {@code run} null = forget it. */
    void saveRun(String testId, ScenarioRun run);
}
