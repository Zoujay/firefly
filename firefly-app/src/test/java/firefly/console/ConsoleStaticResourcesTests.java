package firefly.console;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks that the web console under {@code static/} is packaged completely: every asset the page
 * references and every JavaScript module import resolves to a classpath resource.
 */
class ConsoleStaticResourcesTests {

    private static final String ROOT = "static/";
    private static final Pattern HTML_REFERENCE = Pattern.compile("(?:src|href)=\"([^\"#:]+)\"");
    private static final Pattern MODULE_IMPORT =
        Pattern.compile("(?:import|export)\\s[^'\"]*?from\\s+'(\\.{1,2}/[^']+)'");

    @Test
    void indexReferencesOnlyExistingAssets() {
        String html = read(ROOT + "index.html");
        List<String> references = matches(HTML_REFERENCE, html);

        assertFalse(references.isEmpty(), "index.html should reference its assets");
        for (String reference : references) {
            assertNotNull(
                url(ROOT + reference), "Missing asset referenced by index.html: " + reference);
        }
    }

    @Test
    void everyModuleImportResolves() {
        Set<String> visited = new HashSet<>();
        Deque<String> pending = new ArrayDeque<>(List.of(ROOT + "assets/js/app.js"));
        while (!pending.isEmpty()) {
            String module = pending.pop();
            if (!visited.add(module)) {
                continue;
            }
            for (String specifier : matches(MODULE_IMPORT, read(module))) {
                String target = resolve(module, specifier);
                assertNotNull(url(target), module + " imports a missing module: " + specifier);
                pending.push(target);
            }
        }

        assertTrue(visited.size() > 5, "The console should load its page modules from app.js");
    }

    private static String resolve(String module, String specifier) {
        Path resolved = Path.of(module).getParent().resolve(specifier).normalize();
        return resolved.toString().replace('\\', '/');
    }

    private static List<String> matches(Pattern pattern, String text) {
        List<String> values = new ArrayList<>();
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            values.add(matcher.group(1));
        }
        return values;
    }

    private static URL url(String path) {
        return ConsoleStaticResourcesTests.class.getClassLoader().getResource(path);
    }

    private static String read(String path) {
        try (InputStream stream =
            ConsoleStaticResourcesTests.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(stream, "Missing console resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Cannot read console resource: " + path, exception);
        }
    }
}
