package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Querschnitt 2026-12-13: die Seite selbst – Beschriftungen für Bildschirmleser, Sprunglink, keine Inline-Stile oder
 * -Ereignisse (CSP), kein HTML aus Zeichenketten in den Skripten, und jede Kennung, die ein Skript sucht, gibt es.
 * Der letzte Punkt fand beim Umbau der Automatik-Seite ein entferntes Element, das app.js noch beschrieb – das hätte
 * die ganze Seite mit einem TypeError angehalten.
 */
class SeiteTest {

    static final List<String> SKRIPTE = List.of("app.js", "leitstand.js", "leistung.js", "schutz.js", "ausbau.js",
            "bilanz.js", "downloads.js", "logbuch.js", "wartung.js");
    /** Elemente, die ein Skript selbst anlegt (Befehlspalette, Hinweisstapel). */
    static final Set<String> DYNAMISCH = Set.of("palette", "palette-eingabe", "hinweise");

    static String datei(String name) throws IOException {
        try (InputStream in = SeiteTest.class.getResourceAsStream("/web/" + name)) {
            assertTrue(in != null, name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void everyFormFieldHasAName() throws Exception {
        String html = datei("index.html");
        Set<String> beschriftet = new HashSet<>();
        Matcher f = Pattern.compile("<label[^>]*for=\"([^\"]+)\"").matcher(html);
        while (f.find()) {
            beschriftet.add(f.group(1));
        }
        // In ein <label> eingeschlossene Felder sind beschriftet; sie werden hier aus dem Text entfernt.
        String ohneLabels = Pattern.compile("<label\\b[^>]*>.*?</label>", Pattern.DOTALL).matcher(html).replaceAll("");
        List<String> fehlt = new ArrayList<>();
        Matcher m = Pattern.compile("<(input|select|textarea)\\b([^>]*)>").matcher(ohneLabels);
        while (m.find()) {
            String a = m.group(2);
            Matcher id = Pattern.compile("id=\"([^\"]+)\"").matcher(a);
            boolean ok = a.contains("type=\"hidden\"") || a.contains("aria-label") || id.find()
                    && beschriftet.contains(id.group(1));
            if (!ok) {
                fehlt.add(m.group(0));
            }
        }
        assertEquals(List.of(), fehlt, "Felder ohne Beschriftung (label for, umschließendes label oder aria-label)");
    }

    @Test
    void symbolButtonsHaveANameAndThereIsASkipLink() throws Exception {
        String html = datei("index.html");
        assertTrue(html.contains("<a href=\"#inhalt\" class=\"sprung\">"), "Sprunglink");
        assertTrue(html.contains("<main id=\"inhalt\" tabindex=\"-1\">"), "Sprungziel");
        List<String> fehlt = new ArrayList<>();
        Matcher m = Pattern.compile("<button\\b([^>]*)>([^<]*)</button>").matcher(html);
        while (m.find()) {
            String text = m.group(2).strip();
            if (text.length() <= 2 && !text.matches(".*[A-Za-z0-9].*") && !m.group(1).contains("aria-label")
                    && !m.group(1).contains("title=")) {
                fehlt.add(m.group(0));
            }
        }
        assertEquals(List.of(), fehlt, "Symbol-Knöpfe ohne Namen");
        assertTrue(html.contains("id=\"hilfe\""), "Tastaturhilfe");
    }

    @Test
    void noInlineStylesOrHandlersBecauseTheCspForbidsThem() throws Exception {
        String html = datei("index.html");
        assertTrue(!Pattern.compile("\\sstyle=\"").matcher(html).find(), "style-Attribut verwirft die CSP");
        assertTrue(!Pattern.compile("\\son[a-z]+=\"").matcher(html).find(), "Inline-Ereignis verwirft die CSP");
    }

    @Test
    void scriptsNeverBuildHtmlFromStrings() throws Exception {
        Pattern böse = Pattern.compile("\\.(innerHTML|outerHTML)\\s*=|insertAdjacentHTML\\(|document\\.write\\("
                + "|\\beval\\(|new Function\\(");
        for (String s : SKRIPTE) {
            Matcher m = böse.matcher(datei(s));
            boolean gefunden = m.find();
            assertTrue(!gefunden, s + ": " + (gefunden ? m.group() : ""));
        }
    }

    @Test
    void everyElementAScriptLooksUpExists() throws Exception {
        String html = datei("index.html");
        Set<String> ids = new HashSet<>();
        Matcher i = Pattern.compile("id=\"([^\"]+)\"").matcher(html);
        while (i.find()) {
            ids.add(i.group(1));
        }
        List<String> fehlt = new ArrayList<>();
        for (String s : SKRIPTE) {
            Matcher m = Pattern.compile("\\$\\('([^']+)'\\)").matcher(datei(s));
            while (m.find()) {
                if (!ids.contains(m.group(1)) && !DYNAMISCH.contains(m.group(1))) {
                    fehlt.add(s + ": " + m.group(1));
                }
            }
        }
        assertEquals(List.of(), fehlt, "Skript sucht Elemente, die es nicht gibt");
    }
}
