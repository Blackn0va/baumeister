package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Fehlerbild 2026-12-09: Papers Update-Hinweis gilt als bekannt und gewollt (auf 26.2 bleiben), sonst nichts. */
class FehlerbildBekanntTest {

    @TempDir
    Path dir;

    @Test
    void paperUpdateBannerIsKnownButNothingElse() throws Exception {
        Path logs = Files.createDirectories(dir.resolve("mc/logs"));
        Files.writeString(logs.resolve("latest.log"), String.join("\n",
                "[00:02:42] [Paper Async Task Handler Thread - 1/WARN]: *************************************************************************************",
                "[00:02:42] [Paper Async Task Handler Thread - 1/WARN]: You are running the latest build for your Minecraft version (26.2)",
                "[00:02:42] [Paper Async Task Handler Thread - 1/WARN]: However, you are 2 releases behind the latest stable release (26.3)!",
                "[00:02:42] [Paper Async Task Handler Thread - 1/WARN]: It is recommended that you update as soon as possible",
                "[00:02:42] [Paper Async Task Handler Thread - 1/WARN]: https://papermc.io/downloads/paper",
                "[00:02:42] [Paper Async Task Handler Thread - 1/WARN]: *************************************************************************************",
                "[23:39:28] [Server thread/WARN]: ****************************",
                "[23:39:28] [Server thread/WARN]: YOU ARE RUNNING THIS SERVER AS AN ADMINISTRATIVE OR ROOT USER. THIS IS NOT ADVISED.",
                "[23:39:57] [Craft Scheduler Thread - 3 - Essentials/WARN]: [Essentials] Du bist 1 EssentialsX Dev-Build(s) veraltet!",
                "[00:02:50] [Paper Async Task Handler Thread - 1/ERROR]: https://papermc.io/downloads/paper",
                ""));
        Map<String, Object> r = new Fehlerbild(dir.resolve("mc"), dir.resolve("q.txt")).patterns(0, LocalDate.now());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> muster = (List<Map<String, Object>>) r.get("muster");
        long known = muster.stream().filter(m -> m.get("bekannt") != null).count();
        assertEquals(5, known, muster.toString());  // Sternchen (2× gleiches Muster), Build, behind, recommended, Link
        for (Map<String, Object> m : muster) {
            String b = String.valueOf(m.get("beispiel"));
            boolean paperWarn = "WARN".equals(m.get("stufe")) && String.valueOf(m.get("quelle")).startsWith("Paper Async");
            assertEquals(paperWarn, Boolean.TRUE.equals(m.get("quittiert")), b);
        }
        assertEquals(5, r.get("quittiert"));
        assertTrue(muster.stream().anyMatch(m -> String.valueOf(m.get("beispiel")).contains("ROOT USER")
                && !Boolean.TRUE.equals(m.get("quittiert"))), "Root-Warnung bleibt sichtbar");
    }

    @Test
    void errorsAndOtherSourcesAreNeverKnown() {
        assertNull(Fehlerbild.bekannt("ERROR", "Paper Async Task Handler Thread - #", "https://papermc.io/downloads/paper"));
        assertNull(Fehlerbild.bekannt("WARN", "Server thread", "****************************"));
        assertNull(Fehlerbild.bekannt("WARN", "Paper Async Task Handler Thread - #", "*****"));
        assertTrue(Fehlerbild.bekannt("WARN", "Paper Async Task Handler Thread - #",
                "However, you are # releases behind the latest stable release (#)!").contains("26.2"));
    }
}
