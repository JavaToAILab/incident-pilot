package io.github.javatoailab.incidentpilot.runbooks;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Loads the runbooks shipped with IncidentPilot from the classpath ({@code runbooks/index.txt} lists the
 * files). In a real deployment they would come from a wiki or a Git repository; the indexing is the same.
 */
public final class RunbookLibrary {

    private RunbookLibrary() {
    }

    public static List<Runbook> load() {
        List<Runbook> runbooks = new ArrayList<>();
        for (String file : read("runbooks/index.txt").lines().map(String::strip).filter(l -> !l.isEmpty()).toList()) {
            String id = file.endsWith(".md") ? file.substring(0, file.length() - 3) : file;
            runbooks.add(parse(id, read("runbooks/" + file)));
        }
        return List.copyOf(runbooks);
    }

    /** Parses one Markdown runbook. Anything before the first {@code ##} heading except the title and services line is ignored. */
    public static Runbook parse(String id, String markdown) {
        String title = null;
        String services = "";
        List<Runbook.Section> sections = new ArrayList<>();
        String heading = null;
        StringBuilder body = new StringBuilder();
        for (String line : markdown.lines().toList()) {
            if (line.startsWith("# ") && title == null) {
                title = line.substring(2).strip();
            } else if (line.startsWith("services:") && heading == null) {
                services = line.substring("services:".length()).strip();
            } else if (line.startsWith("## ")) {
                if (heading != null) {
                    sections.add(new Runbook.Section(heading, body.toString().strip()));
                }
                heading = line.substring(3).strip();
                body.setLength(0);
            } else if (heading != null) {
                body.append(line).append('\n');
            }
        }
        if (heading != null) {
            sections.add(new Runbook.Section(heading, body.toString().strip()));
        }
        if (title == null) {
            throw new IllegalArgumentException("runbook " + id + " has no '# Title' line");
        }
        return new Runbook(id, title, services, sections);
    }

    private static String read(String resource) {
        try (InputStream in = RunbookLibrary.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing classpath resource " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
