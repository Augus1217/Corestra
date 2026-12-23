package dev.nquangit.corestra.scenario;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Reads and writes scenario files ({@code *.yaml}); the file on disk is the only copy. Blocking: call off the EDT. */
public final class ScenarioFolder {
    private final Path root;
    public ScenarioFolder(Path root) { this.root = root; }

    /** @param problem blank, or why the file cannot be used (scenario is then null); path null = bundled template */
    public record Entry(Path path, String group, Scenario scenario, String problem, long stamp) {
        public boolean bundled() { return path == null; }
    }

    /** Bundled templates, then every file under the folder by group (sub-folder) and name; broken files are listed too. */
    public List<Entry> list() { throw new UnsupportedOperationException(); }
    /** Writes atomically. {@code previous} null = new file named after the scenario; throws {@link Changed} when the file is not the one read. */
    public Entry save(Entry previous, Scenario scenario, boolean overwrite) throws IOException { throw new UnsupportedOperationException(); }
    public void delete(Entry entry) throws IOException { throw new UnsupportedOperationException(); }
    public static Scenario read(String yaml) throws IOException { throw new UnsupportedOperationException(); }
    public static String write(Scenario scenario) throws IOException { throw new UnsupportedOperationException(); }

    /** The file changed on disk since it was read. */
    public static final class Changed extends IOException { public Changed(String message) { super(message); } }
}
