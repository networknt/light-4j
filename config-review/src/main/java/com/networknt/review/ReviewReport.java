package com.networknt.review;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Versioned output. Contains logical locations and fixed diagnostics, never configured values. */
public record ReviewReport(int reportVersion, String frameworkVersion, List<String> modules,
                           int injectionOrder, String environment, int policyVersion,
                           Map<String, String> sources, String coverage, List<Finding> findings) {
    public record Finding(String id, String severity, String module, String source, String path,
                          String selected, String reason, String action) {}

    public ReviewReport {
        modules = modules.stream().sorted().toList();
        sources = Collections.unmodifiableMap(new TreeMap<>(sources));
        findings = findings.stream().distinct().sorted(Comparator.comparing(Finding::module)
                .thenComparing(Finding::source).thenComparing(Finding::path)
                .thenComparing(Finding::id)).toList();
    }

    public int exitCode(boolean failOnWarning, boolean requireComplete) {
        if (requireComplete && !"complete".equals(coverage)) return 1;
        return findings.stream().anyMatch(f -> "error".equals(f.severity())
                || (failOnWarning && "warning".equals(f.severity()))) ? 1 : 0;
    }

    public String text() {
        StringBuilder out = new StringBuilder("light-4j ").append(frameworkVersion)
                .append("  modules=").append(modules).append("  coverage=").append(coverage)
                .append("  environment=").append(environment).append("  injection_order=").append(injectionOrder)
                .append("  policy=").append(policyVersion).append('\n');
        sources.forEach((key, source) -> out.append(key).append(" <- ").append(source).append('\n'));
        for (Finding f : findings) {
            out.append(f.severity()).append(' ').append(f.id()).append(' ').append(f.source())
                    .append(' ').append(f.path()).append("  ").append(f.reason());
            if (!f.selected().isEmpty()) out.append(" Selected ").append(f.selected()).append('.');
            out.append(' ').append(f.action()).append('\n');
        }
        return out.toString();
    }
}
