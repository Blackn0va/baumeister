package com.blackn0va.baumeister.dashboard;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zeilengenauer Editor für einfache Werte in config.yml des Plugins.
 *
 * Warum kein YAML-Parser: Das JDK hat keinen, und eine Bibliothek wäre die erste Laufzeitabhängigkeit des Dashboards.
 * Wichtiger noch: Ein Parser, der die Datei neu schreibt, verlöre alle Kommentare – und die sind in config.yml die
 * Anleitung (jede Einstellung steht mit Begründung darüber). Deshalb ersetzt dieser Editor nur den Wert in GENAU
 * einer Zeile und lässt alles andere byteweise stehen.
 *
 * Erkannt werden „schlüssel: wert“-Zeilen mit Wahrheitswert, ganzer Zahl, Kommazahl, Text oder einer Liste in einer
 * Zeile („[a, b]“). Blöcke („- eintrag“), mehrzeilige Texte und Objekte in einer Zeile bleiben unangetastet und
 * erscheinen nicht. Der Typ eines Werts bleibt beim Ändern gleich (fail-closed: „true“ wird nie zu Text).
 *
 * Threads: zustandslos. Fehler: IllegalArgumentException mit deutschem Text.
 */
final class YamlScalars {

    /** Ein einfacher Wert: Pfad mit Punkten, Zeile (0-basiert), Typ, Anzeigewert, Kommentar darüber. */
    record Entry(String path, int line, String type, String value, String help) {
    }

    static final int MAX_TEXT = 500;
    private static final Pattern KEY = Pattern.compile("^( *)([^\\s#:'\"\\-][^:#]*?|'[^']+'|\"[^\"]+\"):(?:[ \\t]+(.*))?$");
    private static final Pattern INT = Pattern.compile("-?\\d{1,18}");
    private static final Pattern FLOAT = Pattern.compile("-?\\d{1,12}\\.\\d{1,12}");
    private static final Pattern LIST = Pattern.compile("\\[[^\\[\\]{}\\n#&*!|>%@`]*\\]");

    private YamlScalars() {
    }

    private record Level(int indent, String key) {
    }

    static List<Entry> parse(List<String> lines) {
        List<Entry> out = new ArrayList<>();
        Deque<Level> stack = new ArrayDeque<>();
        List<String> comments = new ArrayList<>();
        // Erklärung eines Abschnitts („stadtleben:“ mit Kommentar darüber) geht an seinen ersten Wert, wenn der
        // selbst keinen Kommentar hat – in config.yml steht die Beschreibung des Schalters „an“ oft über dem Abschnitt.
        String sectionHelp = "";
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String t = line.strip();
            if (t.isEmpty()) {
                comments.clear();
                continue;
            }
            if (t.startsWith("#")) {
                comments.add(t.replaceFirst("^#+ ?", ""));
                continue;
            }
            Matcher m = KEY.matcher(line.stripTrailing());
            if (!m.matches() || line.startsWith("\t")) {
                comments.clear();
                continue;
            }
            int indent = m.group(1).length();
            String key = unquoteKey(m.group(2).strip());
            while (!stack.isEmpty() && stack.peek().indent >= indent) {
                stack.pop();
            }
            String rest = m.group(3) == null ? "" : m.group(3);
            String path = path(stack, key);
            String help = String.join(" ", comments);
            comments.clear();
            if (rest.isBlank() || rest.strip().startsWith("#")) {
                stack.push(new Level(indent, key));
                sectionHelp = help;
                continue;
            }
            String[] vc = splitValue(rest);
            if (vc == null) {
                continue;
            }
            String raw = vc[0];
            String type;
            String value;
            if (raw.startsWith("'") || raw.startsWith("\"")) {
                type = "text";
                value = unquote(raw);
                if (value == null) {
                    continue;
                }
            } else if (raw.equals("true") || raw.equals("false")) {
                type = "bool";
                value = raw;
            } else if (INT.matcher(raw).matches()) {
                type = "ganz";
                value = raw;
            } else if (FLOAT.matcher(raw).matches()) {
                type = "komma";
                value = raw;
            } else if (raw.startsWith("[")) {
                if (!LIST.matcher(raw).matches()) {
                    continue;
                }
                type = "liste";
                value = raw;
            } else if (raw.startsWith("{") || raw.startsWith("|") || raw.startsWith(">") || raw.startsWith("&")
                    || raw.startsWith("*") || raw.startsWith("!")) {
                continue;
            } else {
                type = "text";
                value = raw;
            }
            out.add(new Entry(path, i, type, value, help.isEmpty() ? sectionHelp : help));
            sectionHelp = "";
        }
        return out;
    }

    /** Neue Zeilen mit geändertem Wert; wirft bei falschem Typ oder ungültigem Wert. */
    static List<String> set(List<String> lines, Entry e, String newValue) {
        String v = newValue == null ? "" : newValue.strip();
        String rendered = switch (e.type()) {
            case "bool" -> {
                if (!v.equals("true") && !v.equals("false")) {
                    throw new IllegalArgumentException(e.path() + ": nur true oder false.");
                }
                yield v;
            }
            case "ganz" -> {
                if (!INT.matcher(v).matches()) {
                    throw new IllegalArgumentException(e.path() + ": ganze Zahl erwartet.");
                }
                yield v;
            }
            case "komma" -> {
                String c = v.replace(',', '.');
                if (!FLOAT.matcher(c).matches() && !INT.matcher(c).matches()) {
                    throw new IllegalArgumentException(e.path() + ": Zahl erwartet (z. B. 0.5).");
                }
                yield c.contains(".") ? c : c + ".0";
            }
            case "liste" -> {
                if (!LIST.matcher(v).matches()) {
                    throw new IllegalArgumentException(e.path() + ": Liste in eckigen Klammern erwartet, z. B. "
                            + "[SURVIVAL, ADVENTURE].");
                }
                yield v;
            }
            default -> {
                if (v.length() > MAX_TEXT || v.chars().anyMatch(ch -> ch < 0x20 || ch == 0x7f)) {
                    throw new IllegalArgumentException(e.path() + ": Text zu lang oder mit Steuerzeichen.");
                }
                yield "'" + v.replace("'", "''") + "'";
            }
        };
        String line = lines.get(e.line());
        Matcher m = KEY.matcher(line.stripTrailing());
        if (!m.matches()) {
            throw new IllegalArgumentException(e.path() + ": Zeile hat sich geändert – Seite neu laden.");
        }
        String[] vc = splitValue(m.group(3));
        String comment = vc == null || vc[1].isEmpty() ? "" : "  " + vc[1];
        List<String> out = new ArrayList<>(lines);
        out.set(e.line(), m.group(1) + m.group(2).strip() + ": " + rendered + comment);
        return out;
    }

    /** [wert, kommentar] – ein „ #“ außerhalb von Anführungszeichen beginnt den Kommentar. */
    private static String[] splitValue(String rest) {
        String r = rest.strip();
        if (r.startsWith("'") || r.startsWith("\"")) {
            char q = r.charAt(0);
            int i = 1;
            while (i < r.length()) {
                char c = r.charAt(i);
                if (c == q) {
                    if (q == '\'' && i + 1 < r.length() && r.charAt(i + 1) == '\'') {
                        i += 2;
                        continue;
                    }
                    break;
                }
                if (q == '"' && c == '\\') {
                    i++;
                }
                i++;
            }
            if (i >= r.length()) {
                return null;
            }
            String after = r.substring(i + 1).strip();
            if (!after.isEmpty() && !after.startsWith("#")) {
                return null;
            }
            return new String[] {r.substring(0, i + 1), after};
        }
        int hash = r.indexOf(" #");
        if (hash < 0) {
            return new String[] {r, ""};
        }
        return new String[] {r.substring(0, hash).strip(), r.substring(hash + 1).strip()};
    }

    private static String unquote(String raw) {
        if (raw.startsWith("'")) {
            return raw.substring(1, raw.length() - 1).replace("''", "'");
        }
        String inner = raw.substring(1, raw.length() - 1);
        if (inner.contains("\\")) {
            return null; // Escapes in "…" wären ein eigener Parser – solche Werte zeigt der Editor nicht.
        }
        return inner;
    }

    private static String unquoteKey(String k) {
        if ((k.startsWith("'") && k.endsWith("'")) || (k.startsWith("\"") && k.endsWith("\""))) {
            return k.substring(1, k.length() - 1);
        }
        return k;
    }

    private static String path(Deque<Level> stack, String key) {
        StringBuilder b = new StringBuilder();
        var it = stack.descendingIterator();
        while (it.hasNext()) {
            b.append(it.next().key).append('.');
        }
        return b.append(key).toString();
    }

    static java.util.Optional<String> value(List<Entry> entries, String path) {
        return entries.stream().filter(e -> e.path().equals(path)).map(Entry::value).findFirst();
    }
}
