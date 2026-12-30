package com.networknt.review;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Local inputs only. A null environment file models an empty environment. */
public record ReviewRequest(List<Path> configDirs, List<Path> resources, Set<String> modules,
                            int injectionOrder, Path envFile, Path policy, String targetVersion) {
    public ReviewRequest {
        configDirs = List.copyOf(configDirs);
        resources = List.copyOf(resources);
        modules = Set.copyOf(modules);
        if (modules.isEmpty() || !Set.of("server", "client.request").containsAll(modules)
                || injectionOrder < 0 || injectionOrder > 2) {
            throw new IllegalArgumentException("Invalid module selection or injection order");
        }
    }
}
