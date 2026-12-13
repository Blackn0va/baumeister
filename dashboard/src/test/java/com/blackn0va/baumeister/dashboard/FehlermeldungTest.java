package com.blackn0va.baumeister.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import org.junit.jupiter.api.Test;

/** Querschnitt 2026-12-13: Störungen dahinter als verständlicher Satz statt nacktem Pfad oder „null“. */
class FehlermeldungTest {

    @Test
    void missingFileNamesTheFileAndWhatToCheck() {
        String t = WebServer.störungText(new NoSuchFileException("/srv/minecraft/plugins/Baumeister/config.yml"));
        assertTrue(t.startsWith("Datei fehlt: config.yml – "), t);
        assertFalse(t.contains("/srv/"), "kein Serverpfad in der Seite");
        assertTrue(WebServer.störungText(new AccessDeniedException("/var/lib/x/geheim.json"))
                .startsWith("Keine Leserechte für geheim.json"));
    }

    @Test
    void timeoutsRefusalsAndEmptyMessagesGetASentence() {
        assertTrue(WebServer.störungText(new java.net.http.HttpTimeoutException("request timed out"))
                .startsWith("Keine Antwort in der erwarteten Zeit"));
        assertTrue(WebServer.störungText(new java.net.ConnectException("Connection refused"))
                .startsWith("Dienst nicht erreichbar"));
        assertEquals("Störung (IOException) – Einzelheiten im Journal des Dashboards.",
                WebServer.störungText(new IOException((String) null)));
        assertEquals("Helfer antwortet nicht.", WebServer.störungText(new IOException("Helfer antwortet nicht.")),
                "eigene deutsche Texte bleiben");
    }
}
