package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Fast JVM contract tests protecting EN/PL localization parity, printf format-specifier safety,
 * single-pass edge-to-edge insets, and InterfaceSize / responsive media rail invariants.
 */
public final class LocalizationAndResourcesContractTest {
    private static final Pattern FORMAT_SPECIFIER =
            Pattern.compile("%(?:\\d+\\$)?[-#+ 0,(]*(?:\\d+)?(?:\\.\\d+)?[a-zA-Z]");

    @Test
    public void englishAndPolishStringResourcesStayInExactKeyAndFormatParity() throws Exception {
        Path root = repoRoot();
        Map<String, String> en = loadTranslatableStrings(
                root.resolve("app/src/main/res/values/strings.xml"));
        Map<String, String> pl = loadTranslatableStrings(
                root.resolve("app/src/main/res/values-pl/strings.xml"));

        assertTrue("Expected substantial EN string table", en.size() >= 300);

        Set<String> missingInPl = new TreeSet<>(en.keySet());
        missingInPl.removeAll(pl.keySet());
        assertEquals("Strings present in EN but missing in PL", Collections.emptySet(), missingInPl);

        Set<String> extraInPl = new TreeSet<>(pl.keySet());
        extraInPl.removeAll(en.keySet());
        assertEquals("Orphaned strings present in PL but missing in EN", Collections.emptySet(), extraInPl);

        List<String> formatMismatches = new ArrayList<>();
        for (Map.Entry<String, String> entry : en.entrySet()) {
            String key = entry.getKey();
            String enVal = entry.getValue();
            String plVal = pl.get(key);
            assertNotNull(plVal);
            assertFalse("Blank EN string: " + key, enVal.trim().isEmpty());
            assertFalse("Blank PL string: " + key, plVal.trim().isEmpty());

            List<String> enSpecs = extractFormatSpecifiers(enVal);
            List<String> plSpecs = extractFormatSpecifiers(plVal);
            if (!enSpecs.equals(plSpecs)) {
                formatMismatches.add(key + ": EN=" + enSpecs + " vs PL=" + plSpecs);
            }
        }
        assertEquals("Printf format specifier mismatches between EN and PL",
                Collections.emptyList(), formatMismatches);
    }

    @Test
    public void stillwaterUiEnforcesSinglePassEdgeToEdgeInsets() throws Exception {
        Path root = repoRoot();
        String ui = new String(Files.readAllBytes(
                root.resolve("app/src/main/java/com/notcherry/lfm3pocket/StillwaterUi.java")),
                StandardCharsets.UTF_8);
        assertTrue("StillwaterUi must enable edge-to-edge to prevent double status-bar/IME padding on API 26-34",
                ui.contains("WindowCompat.setDecorFitsSystemWindows(window, false)"));
        assertTrue("StillwaterUi inset listener must consume applied insets",
                ui.contains("WindowInsetsCompat.CONSUMED"));
    }

    @Test
    public void chatMediaRailUsesScrollableRowAndInterfaceSizePresetsAreOrdered() throws Exception {
        assertTrue(InterfaceSize.MIN < InterfaceSize.COMPACT);
        assertTrue(InterfaceSize.COMPACT < InterfaceSize.DEFAULT);
        assertTrue(InterfaceSize.DEFAULT < InterfaceSize.LARGE);
        assertTrue(InterfaceSize.LARGE < InterfaceSize.MAX);
        assertEquals(InterfaceSize.MIN, InterfaceSize.clamp(0.1f), 0.0001f);
        assertEquals(InterfaceSize.MAX, InterfaceSize.clamp(9.9f), 0.0001f);

        Path root = repoRoot();
        String chatShell = new String(Files.readAllBytes(
                root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ChatShellSection.java")),
                StandardCharsets.UTF_8);
        assertTrue("Chat media buttons must use addScrollableButtonRail to prevent clipping at fontScale=2.0",
                chatShell.contains("addScrollableButtonRail"));
    }

    private static Map<String, String> loadTranslatableStrings(Path xmlPath) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document doc = factory.newDocumentBuilder().parse(xmlPath.toFile());
        NodeList nodes = doc.getElementsByTagName("string");
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            if ("false".equals(el.getAttribute("translatable"))) continue;
            String name = el.getAttribute("name");
            assertFalse("Empty <string> name in " + xmlPath, name.isEmpty());
            assertFalse("Duplicate <string name=\"" + name + "\"> in " + xmlPath, out.containsKey(name));
            out.put(name, el.getTextContent());
        }
        return out;
    }

    private static List<String> extractFormatSpecifiers(String text) {
        // Ignore escaped literal %% pairs before scanning format verbs.
        String stripped = text.replace("%%", "");
        Matcher m = FORMAT_SPECIFIER.matcher(stripped);
        List<String> specs = new ArrayList<>();
        while (m.find()) specs.add(m.group());
        Collections.sort(specs);
        return specs;
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.getParent();
        assertNotNull("settings.gradle", dir);
        return dir;
    }
}
