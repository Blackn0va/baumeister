package com.blackn0va.baumeister.dashboard;

/**
 * Die Werkzeuge der Werkstatt zusammen (Notizen und Aufgaben, Ablage, Erreichbarkeit) – ein Wert statt dreier
 * Parameter für WebServer und McpEndpoint. Threads/Fehler: siehe die einzelnen Klassen.
 */
record Workshop(Werkstatt werkstatt, Ablage ablage, Erreichbarkeit erreichbarkeit) {
}
