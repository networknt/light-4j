package com.networknt.review;

import com.networknt.config.Config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** A local, ordered view of the standard file loader's search locations. */
final class Sources {
    private record Candidate(String label, Path file, String stock) {
        byte[] read() throws IOException {
            if (file != null) return Documents.read(file);
            try (var in = Documents.stock(stock)) {
                return Documents.read(in);
            }
        }
    }

    private final ReviewRequest request;
    private final Map<String, String> selected;
    private final List<ReviewReport.Finding> findings;

    Sources(ReviewRequest request, Map<String, String> selected, List<ReviewReport.Finding> findings) {
        this.request = request;
        this.selected = selected;
        this.findings = findings;
        Stream.concat(request.configDirs().stream(), request.resources().stream()).forEach(dir -> {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(dir)) {
                throw new IllegalArgumentException("Expected a readable directory");
            }
        });
    }

    // An absent document and an explicit {} have different injection semantics.
    // Optional.empty() from load indicates a reported read or parse failure.
    record Document(Map<String, Object> fields, boolean present) {}

    Optional<Document> load(String name) {
        String source = name;
        try {
            var candidates = new ArrayList<Candidate>();
            for (String ext : Config.FILE_EXTENSIONS) {
                candidates.addAll(candidates(name + ext));
            }
            String skippedExtension = "";
            for (Candidate candidate : candidates) {
                source = candidate.label();
                String extension = source.substring(source.lastIndexOf('.'));
                if (extension.equals(skippedExtension)) continue;
                // An empty document skips this entire extension, including lower-priority locations.
                skippedExtension = extension;
                var data = Documents.yaml(candidate.read(), name.equals("values"));
                if (data.isPresent()) {
                    selected.put(name, source);
                    shadowed(name, candidates, candidate);
                    return Optional.of(new Document(data.get(), true));
                }
            }
            return Optional.of(new Document(Map.of(), false));
        } catch (IOException | RuntimeException e) {
            findings.add(new ReviewReport.Finding("CFG001", "error", name, source, Documents.location(e), "",
                    "Cannot read a configuration mapping.", "Check file syntax, size and local file type."));
            return Optional.empty();
        }
    }

    private void shadowed(String name, List<Candidate> candidates, Candidate selectedFile) {
        for (Candidate other : candidates) {
            if (other.file() != null && other != selectedFile) {
                findings.add(new ReviewReport.Finding("CFG101", "warning", name,
                        other.label(), "", selectedFile.label(), "File is shadowed by loader precedence.",
                        "Edit the selected file or its referenced overrides."));
            }
        }
    }

    private List<Candidate> candidates(String file) throws IOException {
        var result = new ArrayList<Candidate>();
        for (int i = request.configDirs().size() - 1; i >= 0; --i) {
            add(result, request.configDirs().get(i), "external[" + i + "]/", file);
        }
        for (String prefix : List.of("", "config/")) {
            for (int i = 0; i < request.resources().size(); i++) {
                Path root = request.resources().get(i);
                if (!prefix.isEmpty() && Files.isSymbolicLink(root.resolve("config"))) throw new IOException();
                add(result, root, "resources[" + i + "]/", prefix + file);
            }
        }
        try (var in = Documents.stock(file)) {
            if (in != null) result.add(new Candidate("bundled/config/" + file, null, file));
        }
        return result;
    }

    private static void add(List<Candidate> result, Path root, String label, String file) {
        Path path = root.resolve(file);
        if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            result.add(new Candidate(label + file, path, null));
        }
    }
}
