package io.bugrepro.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import io.bugrepro.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** One bug in the GitHub recent set: issue + buggy/fixed commits, validated by running the fix's own test. */
public class DatasetEntry {
    public String id;
    public String repo;
    public String issueUrl;
    public String issueTitle;
    public String issueBody;
    public String buggyCommit;
    public String fixCommit;
    public List<String> testFiles = new ArrayList<>();
    public List<String> modifiedClasses = new ArrayList<>();
    public boolean validated;
    public String validationNote;
    public long addedAt;

    public static List<DatasetEntry> load(Path file) {
        try {
            if (!Files.exists(file)) return new ArrayList<>();
            return Json.MAPPER.readValue(Files.readString(file), new TypeReference<List<DatasetEntry>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("could not read " + file + ": " + e.getMessage());
        }
    }

    public static void save(Path file, List<DatasetEntry> entries) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, Json.write(entries));
        } catch (Exception e) {
            throw new IllegalStateException("could not write " + file + ": " + e.getMessage());
        }
    }
}
