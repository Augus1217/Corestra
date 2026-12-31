package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The values of a file, written as a list with one value per line. Each line is one value; a JSON array of plain values gives its items.
 *
 * @param text what goes into the list
 * @param says "5,000 values from coupons.txt · 2 lines were the same and count once": also what was left out
 */
public record ValueFile(String text, String says) {
    private static final long MAX_BYTES = 10L * 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();

    /** @param together how many values one line holds: 1, or more for a list whose values belong together */
    public static ValueFile read(Path file, int together) throws IOException {
        long size = Files.size(file);
        if (size > MAX_BYTES) throw new IOException("The file has " + size / (1024 * 1024) + " MB. A list of values may have 10 MB");
        return of(decoded(Files.readAllBytes(file)), file.getFileName().toString(), together);
    }

    private static String decoded(byte[] bytes) {
        try { String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(); return text.startsWith("\uFEFF") ? text.substring(1) : text; }
        catch (CharacterCodingException older) { return new String(bytes, Charset.forName("windows-1252")); }
    }

    static ValueFile of(String content, String name, int together) throws IOException {
        List<String> items = json(content);
        boolean lines = items == null;
        if (lines) items = content.lines().filter(line -> !line.isBlank()).map(line -> together > 1 ? row(line, together) : ScenarioPlanner.asItem(line)).toList();
        Set<String> once = new LinkedHashSet<>(items);
        if (once.isEmpty()) throw new IOException("There is no value in " + name);
        int most = ScenarioPlanner.MAX_VALUES / together;
        List<String> kept = new ArrayList<>(once).subList(0, Math.min(most, once.size()));
        String what = together > 1 ? "rows" : "values";
        List<String> says = new ArrayList<>(List.of(count(kept.size()) + " " + (kept.size() == 1 ? what.substring(0, what.length() - 1) : what) + " from " + name));
        int same = items.size() - once.size();
        if (same > 0) says.add(count(same) + (lines ? same == 1 ? " line was" : " lines were" : same == 1 ? " item was" : " items were") + " there before and " + (same == 1 ? "counts" : "count") + " once");
        if (kept.size() < once.size()) says.add("the last " + count(once.size() - kept.size()) + " were left out: a list may have " + count(most));
        return new ValueFile(String.join("\n", kept), String.join(" · ", says));
    }

    private static String row(String line, int together) {
        return ScenarioPlanner.splitValues(line).size() == together ? line.strip() : ScenarioPlanner.asItem(line); // the list then names the line that has too few
    }

    /** The items of a JSON array of plain values, or null when the file is something else. */
    private static List<String> json(String content) {
        if (!content.stripLeading().startsWith("[")) return null;
        try {
            JsonNode array = JSON.readerFor(JsonNode.class).with(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(content);
            List<String> items = new ArrayList<>();
            for (JsonNode item : array) {
                if (item.isContainerNode()) return null;
                items.add(!item.isTextual() ? item.asText() : typed(item.textValue()));
            }
            return items;
        } catch (IOException noJson) { return null; }
    }
    /** A text of a JSON array stays a text, also "5" or "null". */
    private static String typed(String text) {
        String item = ScenarioPlanner.asItem(text);
        return item.equals(text) && text.strip().matches("(?i)-?\\d.*|null|true|false") ? "\"" + text + "\"" : item;
    }
    private static String count(int number) { return String.format(java.util.Locale.ROOT, "%,d", number); }
}
