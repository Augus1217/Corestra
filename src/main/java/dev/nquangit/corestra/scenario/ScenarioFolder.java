package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import com.fasterxml.jackson.dataformat.yaml.YAMLParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Reads and writes scenario files ({@code *.yaml}); the file on disk is the only copy. Blocking: call off the EDT. */
public final class ScenarioFolder {
    private static final long MAX_BYTES = 256L * 1024;
    private static final List<String> BUNDLED = List.of("break-the-flow.yaml", "swap-people.yaml", "approve-own-request.yaml", "both-roles.yaml", "skip-approval.yaml", "edit-after-approval.yaml", "odd-amounts.yaml", "broken-values.yaml", "currency-rounding.yaml",
            "same-time.yaml", "used-value-again.yaml", "profit-loop.yaml", "guess-a-code.yaml");
    private static final ObjectMapper YAML = new ObjectMapper(YAMLFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
            .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
            .disable(YAMLGenerator.Feature.SPLIT_LINES) // a text continued on the next line could look like an anchor there
            .build())
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    /** Bundled templates first, then by group and name; files that cannot be read come last in their group. */
    public static final Comparator<Entry> ORDER = Comparator.comparing(Entry::bundled).reversed().thenComparing(Entry::group, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(entry -> entry.scenario() == null || !entry.scenario().run().isEmpty()) // one just begun comes first in its group
            .thenComparing(entry -> entry.scenario() == null ? "~" + entry.path() : entry.scenario().name(), String.CASE_INSENSITIVE_ORDER);
    private final Path root;
    private final Map<Path, Cached> cache = new HashMap<>();
    public ScenarioFolder(Path root) { this.root = Objects.requireNonNull(root).toAbsolutePath().normalize(); }

    /** @param problem blank, or why the file cannot be used (scenario is then null); path null = bundled template */
    public record Entry(Path path, String group, Scenario scenario, String problem, long stamp) {
        public boolean bundled() { return path == null; }
    }

    /** Bundled templates, then every file under the folder by group (sub-folder) and name; broken files are listed too. */
    public List<Entry> list() {
        List<Entry> entries = new ArrayList<>();
        for (String name : BUNDLED) {
            try (InputStream in = ScenarioFolder.class.getResourceAsStream("/scenarios/" + name)) {
                if (in == null) { entries.add(new Entry(null, "Basic templates", null, "Bundled scenario is missing", 0)); continue; }
                String yaml = new String(readLimited(in), StandardCharsets.UTF_8);
                entries.add(new Entry(null, "Basic templates", read(yaml), "", hash(yaml.getBytes(StandardCharsets.UTF_8))));
            } catch (Exception failed) { entries.add(new Entry(null, "Basic templates", null, oneLine(failed), 0)); }
        }
        if (Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            List<Path> files = new ArrayList<>();
            try {
                Files.walkFileTree(root, java.util.Set.of(), 3, new SimpleFileVisitor<>() {
                    @Override public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
                        return hidden(root.relativize(folder)) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                        if (attributes.isRegularFile() && yaml(file) && !hidden(root.relativize(file))) files.add(file);
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFileFailed(Path path, IOException failed) { // one closed folder must not hide the others
                        if (!hidden(root.relativize(path))) entries.add(new Entry(path, group(path), null, "It could not be read: " + (failed instanceof AccessDeniedException ? "access denied" : oneLine(failed)), 0));
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult postVisitDirectory(Path folder, IOException failed) {
                        return failed == null ? FileVisitResult.CONTINUE : visitFileFailed(folder, failed);
                    }
                });
                files.stream().sorted().forEach(path -> entries.add(fileEntry(path)));
            } catch (IOException failed) {
                entries.add(new Entry(root, "", null, oneLine(failed), 0));
            }
        }
        Map<String, Integer> ids = new LinkedHashMap<>();
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.scenario() == null) continue;
            Integer first = ids.putIfAbsent(entry.scenario().id(), i);
            if (first != null) entries.set(i, new Entry(entry.path(), entry.group(), entry.scenario(),
                    "Duplicate scenario id " + entry.scenario().id(), entry.stamp()));
        }
        entries.sort(ORDER);
        return List.copyOf(entries);
    }
    /** Saves a new scenario in {@code group} (blank = none), under a file name nothing else uses. */
    public Entry create(Scenario scenario, String group) throws IOException {
        Entry saved = save(null, scenario, false);
        return group.isBlank() ? saved : move(saved, group);
    }

    /** Renames the sub-folder {@code group} and so moves everything in it; refuses a name another folder with files already has. */
    public void renameGroup(String group, String name) throws IOException {
        String next = name.strip();
        if (!groupProblem(next).isEmpty()) throw new IOException(groupProblem(next));
        if (group.isBlank() || group.equals(next)) return;
        Path from = inside(root.resolve(group)), to = inside(root.resolve(next));
        if (!Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS)) throw new Changed("The group's folder is no longer there");
        if (Files.exists(to, LinkOption.NOFOLLOW_LINKS) && !Files.isSameFile(from, to)) {
            try { Files.delete(to); } // a group emptied earlier leaves its folder behind, unseen in the list
            catch (DirectoryNotEmptyException used) { throw new IOException("The scenario folder already has a folder “" + next + "” with files in it"); }
        }
        if (!from.toFile().renameTo(to.toFile())) throw new IOException("The folder could not be renamed; a program may have a file in it open"); // unlike Files.move, also changes only upper/lower case
        cache.clear();
    }

    /** Writes atomically, and never what could not be read back. {@code previous} null = new file named after the scenario; throws {@link Changed} when the file is not the one read. */
    public Entry save(Entry previous, Scenario scenario, boolean overwrite) throws IOException {
        Objects.requireNonNull(scenario, "scenario");
        String output = write(scenario);
        try { read(output); }
        catch (IOException unreadable) { throw new IOException("It could not be read back: " + unreadable.getMessage(), unreadable); }
        Files.createDirectories(root);
        Path target;
        if (previous != null) {
            if (previous.bundled()) throw new IOException("Bundled templates cannot be overwritten");
            target = inside(previous.path());
            if (Files.isSymbolicLink(target)) throw new IOException("Symbolic links are not scenario files");
            if (!overwrite && (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || stamp(target) != previous.stamp())) throw new Changed("The scenario changed on disk");
        } else {
            String base = slug(scenario.name()); if (base.isBlank()) base = slug(scenario.id()); if (base.isBlank()) base = "scenario";
            target = root.resolve(base + ".yaml");
            for (int suffix = 2; Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !overwrite; suffix++)
                target = root.resolve(base + "-" + suffix + ".yaml");
            target = inside(target);
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !overwrite) throw new IOException("Scenario file already exists");
        }
        Files.createDirectories(target.getParent());
        Path temp = Files.createTempFile(target.getParent(), ".corestra-scenario-", ".tmp");
        try {
            Files.writeString(temp, output, StandardCharsets.UTF_8);
            try { Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
        cache.remove(target);
        return fileEntry(target);
    }

    /** Where {@code entry} is once its group was renamed. The stamp stays the old one, so a change from outside is still noticed. */
    public Entry afterRename(Entry entry, String group, String name) {
        if (entry == null || entry.bundled() || !entry.group().equals(group)) return entry;
        Path relative = root.relativize(entry.path());
        String next = name.strip();
        return new Entry(root.resolve(next).resolve(relative.subpath(1, relative.getNameCount())), next, entry.scenario(), entry.problem(), entry.stamp());
    }

    /** Blank, or why {@code group} cannot be a group: it becomes a folder name, also on Windows. */
    public static String groupProblem(String group) {
        String name = group == null ? "" : group.strip();
        if (name.isEmpty()) return "Type a name";
        if (name.length() > 60) return "Use at most 60 characters";
        if (name.equalsIgnoreCase("My scenarios") || name.equalsIgnoreCase("Basic templates")) return "“" + name + "” is already used by the list itself";
        if (name.startsWith(".") || name.endsWith(".")) return "A group name cannot start or end with a dot";
        if (Pattern.compile("[<>:\"/\\\\|?*\\p{Cntrl}]").matcher(name).find()) return "A group name cannot contain < > : \" / \\ | ? *";
        if (name.matches("(?i)(con|prn|aux|nul|com\\d|lpt\\d)(\\..*)?")) return "Windows does not allow a folder called “" + name + "”";
        return "";
    }

    /** Moves the file into the sub-folder {@code group} (blank = none); never overwrites, and throws {@link Changed} when it is not the file read. */
    public Entry move(Entry entry, String group) throws IOException {
        if (entry == null || entry.bundled()) throw new IOException("Bundled templates cannot be moved");
        String name = group == null ? "" : group.strip();
        if (!name.isEmpty() && !groupProblem(name).isEmpty()) throw new IOException(groupProblem(name));
        Path source = inside(entry.path());
        if (Files.isSymbolicLink(source)) throw new IOException("Symbolic links are not scenario files");
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS) || stamp(source) != entry.stamp()) throw new Changed("The scenario changed on disk");
        Path target = name.isEmpty() ? root : root.resolve(name);
        if (group(source).equalsIgnoreCase(name)) return entry;
        inside(target.resolve("x"));
        Files.createDirectories(target);
        String file = source.getFileName().toString();
        int dot = file.lastIndexOf('.');
        Path moved = target.resolve(file);
        for (int suffix = 2; Files.exists(moved, LinkOption.NOFOLLOW_LINKS); suffix++)
            moved = target.resolve(file.substring(0, dot) + "-" + suffix + file.substring(dot));
        Files.move(source, inside(moved));
        cache.remove(source);
        return fileEntry(moved);
    }

    public void delete(Entry entry) throws IOException {
        if (entry == null || entry.bundled()) throw new IOException("Bundled templates cannot be deleted");
        Path path = inside(entry.path());
        if (Files.isSymbolicLink(path)) throw new IOException("Symbolic links are not scenario files");
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("This is a folder, not a scenario file");
        Files.deleteIfExists(path); cache.remove(path);
    }

    public static Scenario read(String yaml) throws IOException {
        if (yaml == null) throw new IOException("Empty scenario");
        byte[] bytes = yaml.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("Scenario files may not exceed 256 KB");
        int aliasLine = anchorLine(yaml);
        if (aliasLine > 0) throw new IOException("Line " + aliasLine + ": YAML anchors and aliases are not allowed");
        try {
            Scenario scenario = YAML.readValue(yaml, Scenario.class);
            if (scenario == null) throw new IOException("Empty scenario");
            if (!Scenario.KIND.equals(scenario.corestra())) throw new IOException("This is not a Corestra scenario");
            if (scenario.version() > Scenario.VERSION) throw new IOException("This scenario was made by a newer Corestra");
            if (scenario.version() < 1) throw new IOException("Unsupported scenario version");
            for (Scenario.Block block : ScenarioPlanner.flatten(scenario.run())) if (block.kind() == null)
                throw new IOException("Every block needs exactly one of call, mutate, repeat or vary");
            misplaced(yaml);
            return scenario;
        } catch (JsonProcessingException failed) { throw parseError(yaml, failed); }
        catch (IllegalArgumentException failed) { throw new IOException("" + oneLine(failed), failed); }
    }

    public static String write(Scenario scenario) throws IOException {
        String yaml = YAML.writeValueAsString(scenario.withVersion(scenario.fileVersion()));
        if (yaml.startsWith("---")) yaml = yaml.substring(yaml.indexOf('\n') + 1);
        return yaml.endsWith("\n") ? yaml : yaml + "\n";
    }

    /** The file changed on disk since it was read. */
    public static final class Changed extends IOException { public Changed(String message) { super(message); } }

    private Entry fileEntry(Path path) {
        try {
            Path absolute = inside(path); long modified = Files.getLastModifiedTime(absolute, LinkOption.NOFOLLOW_LINKS).toMillis();
            long size = Files.size(absolute); Cached old = cache.get(absolute);
            if (old != null && old.modified == modified && old.size == size) return old.entry;
            if (size > MAX_BYTES) return broken(absolute, "Scenario files may not exceed 256 KB", modified, size);
            byte[] bytes = Files.readAllBytes(absolute); long stamp = hash(bytes);
            String group = group(absolute);
            Entry entry;
            try { entry = new Entry(absolute, group, read(new String(bytes, StandardCharsets.UTF_8)), "", stamp); }
            catch (Exception failed) { entry = new Entry(absolute, group, null, oneLine(failed), stamp); }
            cache.put(absolute, new Cached(modified, size, entry)); return entry;
        } catch (Exception failed) { return new Entry(path, "", null, oneLine(failed), 0); }
    }

    private Entry broken(Path path, String problem, long modified, long size) {
        Entry entry = new Entry(path, group(path), null, problem, modified ^ size); cache.put(path, new Cached(modified, size, entry)); return entry;
    }

    private String group(Path path) {
        Path relative = root.relativize(path); return relative.getNameCount() <= 1 ? "" : relative.getName(0).toString();
    }

    private Path inside(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        if (!absolute.startsWith(root)) throw new IOException("Scenario file is outside the folder");
        Path realRoot = Files.exists(root, LinkOption.NOFOLLOW_LINKS) ? root.toRealPath() : root;
        Path existing = Files.exists(absolute, LinkOption.NOFOLLOW_LINKS) ? absolute : absolute.getParent();
        if (existing != null && Files.exists(existing, LinkOption.NOFOLLOW_LINKS)
                && !existing.toRealPath().startsWith(realRoot)) throw new IOException("Scenario file is outside the folder");
        return absolute;
    }

    private long stamp(Path path) throws IOException {
        if (Files.size(path) > MAX_BYTES) return Files.getLastModifiedTime(path).toMillis() ^ Files.size(path);
        return hash(Files.readAllBytes(path));
    }

    private static boolean yaml(Path path) { String name = path.getFileName().toString().toLowerCase(Locale.ROOT); return name.endsWith(".yaml") || name.endsWith(".yml"); }
    private static boolean hidden(Path relative) { for (Path part : relative) if (part.toString().startsWith(".")) return true; return false; }
    private static String slug(String value) {
        String text = Normalizer.normalize(Objects.requireNonNullElse(value, "").replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return text.length() > 80 ? text.substring(0, 80).replaceAll("-$", "") : text;
    }

    /** Line of the first anchor, alias or merge key, 0 = none. What cannot be parsed is reported by the reading itself. */
    private static int anchorLine(String yaml) {
        try (YAMLParser parser = (YAMLParser) YAML.getFactory().createParser(yaml)) {
            while (parser.nextToken() != null)
                if (parser.isCurrentAlias() || parser.getObjectId() != null || parser.currentToken() == JsonToken.FIELD_NAME && parser.currentName().equals("<<"))
                    return parser.currentTokenLocation().getLineNr();
        } catch (IOException invalid) { /* see above */ }
        return 0;
    }

    /** The kinds of block each option means something on; "together" = a repeat with together: true. */
    private static final Map<String, List<String>> OPTIONS = new LinkedHashMap<>();
    static {
        for (String option : List.of("name", "must-accept", "blocked-after", "blocked-text", "ended-is-refused")) OPTIONS.put(option, List.of("call"));
        OPTIONS.put("as", List.of("call", "mutate")); OPTIONS.put("with", List.of("call", "mutate")); OPTIONS.put("allow", List.of("call", "together"));
        OPTIONS.put("changes", List.of("mutate")); OPTIONS.put("together", List.of("repeat")); OPTIONS.put("prepare-once", List.of("together"));
        OPTIONS.put("values", List.of("vary")); OPTIONS.put("in-one-case", List.of("vary")); OPTIONS.put("do", List.of("repeat", "vary", "orders"));
    }

    /** Refuses an option where it means nothing: it would be left out without a word. Only for files; a scenario stored in a project keeps loading. */
    private static void misplaced(String yaml) throws IOException {
        JsonNode root = YAML.readTree(yaml); Map<String, String> wrong = new HashMap<>();
        misplaced(root.path("run"), "/run", wrong);
        for (int i = 0; i < root.path("rules").size(); i++) if (root.path("rules").get(i).hasNonNull("refuse"))
            for (String field : List.of("value", "of", "with", "measure", "must", "than", "fee", "when")) if (set(root.path("rules").get(i).path(field)))
                wrong.put("/rules/" + i + "/" + field, "“" + field + "” does nothing beside “refuse”, which only says who must be refused. Delete it, or make it a rule of its own");
        if (wrong.isEmpty()) return;
        try (var parser = YAML.getFactory().createParser(yaml)) {
            while (parser.nextToken() != null) if (parser.currentToken() == JsonToken.FIELD_NAME) {
                String why = wrong.get(parser.getParsingContext().pathAsPointer().toString());
                if (why != null) throw new IOException("Line " + parser.currentTokenLocation().getLineNr() + ": " + why);
            }
        }
        throw new IOException(wrong.values().iterator().next());
    }
    private static void misplaced(JsonNode blocks, String at, Map<String, String> wrong) {
        for (int i = 0; i < blocks.size(); i++) {
            JsonNode block = blocks.get(i); String here = at + "/" + i;
            String kind = java.util.stream.Stream.of("call", "mutate", "repeat", "vary", "orders").filter(block::hasNonNull).findFirst().orElse("");
            boolean together = kind.equals("repeat") && block.path("together").asBoolean();
            OPTIONS.forEach((option, kinds) -> {
                if (set(block.path(option)) && !kinds.contains(kind) && !(together && kinds.contains("together")))
                    wrong.put(here + "/" + option, "“" + option + "” does nothing on " + (kind.equals("orders") ? "an " : "a ") + kind + ". It belongs to "
                            + kinds.stream().map(each -> each.equals("together") ? "a repeat with together: true" : each.equals("orders") ? "an orders" : "a " + each).collect(java.util.stream.Collectors.joining(" or ")) + "; move it there or delete it");
            });
            misplaced(block.path("do"), here + "/do", wrong);
        }
    }
    /** Whether the file says something there: false, blank and empty are what is meant without it too. */
    private static boolean set(JsonNode value) { return value.isContainerNode() ? !value.isEmpty() : value.isBoolean() ? value.booleanValue() : !value.isMissingNode() && !value.isNull() && !value.asText().isBlank(); }

    private static byte[] readLimited(InputStream in) throws IOException {
        byte[] bytes = in.readNBytes((int) MAX_BYTES + 1); if (bytes.length > MAX_BYTES) throw new IOException("Scenario files may not exceed 256 KB"); return bytes;
    }
    private static IOException parseError(String yaml, JsonProcessingException failed) {
        JsonLocation at = failed.getLocation(); int line = at == null || at.getLineNr() < 1 ? 1 : at.getLineNr();
        Class<?> meant = failed instanceof com.fasterxml.jackson.databind.exc.MismatchedInputException wrong ? wrong.getTargetType()
                : failed instanceof com.fasterxml.jackson.databind.exc.ValueInstantiationException refused && refused.getType() != null ? refused.getType().getRawClass() : null;
        String why = failed instanceof com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException unknown
                ? "Unknown field “" + unknown.getPropertyName() + "”; it can be " + unknown.getKnownPropertyIds().stream().map(String::valueOf).sorted().collect(java.util.stream.Collectors.joining(", "))
                : meant == Scenario.Person.class ? "write each person as “- name: maker”"
                : meant == Scenario.Who.class ? "write a person here: me, other, or a name from people"
                : oneLine(failed);
        if (failed instanceof com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException unknown) line = lineOf(yaml, unknown.getPropertyName(), line);
        return new IOException("Line " + line + ": " + why, failed);
    }

    /** The parser reports where it stopped, which is after the field: the nearest line at or above that has it. */
    private static int lineOf(String yaml, String field, int stopped) {
        java.util.regex.Pattern has = java.util.regex.Pattern.compile("(^|[\\s{,\\-\"'])" + java.util.regex.Pattern.quote(field) + "[\"']?\\s*:");
        List<String> lines = yaml.lines().toList();
        for (int line = Math.min(stopped, lines.size()); line > 0; line--) if (has.matcher(lines.get(line - 1)).find()) return line;
        return stopped;
    }
    private static String oneLine(Throwable failed) {
        String message = Objects.requireNonNullElse(failed.getMessage(), failed.getClass().getSimpleName());
        int newline = message.indexOf('\n'); if (newline >= 0) message = message.substring(0, newline);
        return message.replace(" at [Source: UNKNOWN; byte offset: #UNKNOWN]", "").strip();
    }
    private static long hash(byte[] bytes) { long hash = 0xcbf29ce484222325L; for (byte b : bytes) { hash ^= b & 0xff; hash *= 0x100000001b3L; } return hash; }
    private record Cached(long modified, long size, Entry entry) { }
}
