package com.networknt.review;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Entry point for the offline command. */
public final class ReviewCli {
    private ReviewCli() {}

    public static void main(String[] args) {
        System.exit(run(args, System.out));
    }

    static int run(String[] args, PrintStream out) {
        boolean json = false;
        for (int i = 0; i + 1 < args.length; i++) {
            if ("--format".equals(args[i]) && "json".equals(args[i + 1])) json = true;
        }
        try {
            var options = new Options(args);
            var report = ConfigReviewer.review(options.request());
            out.print(json ? Documents.JSON.writeValueAsString(report) + "\n" : report.text());
            return report.exitCode(options.failOnWarning, options.requireComplete);
        } catch (IOException | RuntimeException e) {
            // Parser exceptions and filenames can contain credentials.
            out.println(json ? "{\"reportVersion\":1,\"error\":\"Review failed. Check arguments and inputs.\"}"
                    : "Review failed. Check directories, environment, policy and target version. "
                    + "Usage: --modules server,client.request [--config-dir DIR] [--format text|json]");
            return 2;
        }
    }

    private static final class Options {
        private final List<Path> dirs = new ArrayList<>();
        private final List<Path> resources = new ArrayList<>();
        private Set<String> modules = Set.of();
        private Path env;
        private Path policy;
        private int order = 2;
        private String target;
        private boolean failOnWarning;
        private boolean requireComplete;

        Options(String[] args) {
            var seen = new java.util.HashSet<String>();
            for (int i = 0; i < args.length; i++) {
                String flag = args[i];
                if (!seen.add(flag) && !flag.equals("--config-dir") && !flag.equals("--resources")) {
                    throw new IllegalArgumentException();
                }
                if (flag.equals("--require-complete")) {
                    requireComplete = true;
                    continue;
                }
                if (++i >= args.length || args[i].startsWith("--") || args[i].isBlank()) {
                    throw new IllegalArgumentException();
                }
                String value = args[i];
                switch (flag) {
                    case "--config-dir" -> dirs.add(Path.of(value));
                    case "--resources" -> resources.add(Path.of(value));
                    case "--modules" -> modules = Set.copyOf(Arrays.asList(value.split(",", -1)));
                    case "--target-version" -> target = value;
                    case "--env-file" -> env = Path.of(value);
                    case "--policy" -> policy = Path.of(value);
                    case "--injection-order" -> order = Integer.parseInt(value);
                    case "--fail-on" -> {
                        if (!"warning".equals(value)) throw new IllegalArgumentException();
                        failOnWarning = true;
                    }
                    case "--format" -> {
                        if (!Set.of("text", "json").contains(value)) throw new IllegalArgumentException();
                    }
                    default -> throw new IllegalArgumentException();
                }
            }
        }

        ReviewRequest request() {
            return new ReviewRequest(dirs, resources, modules, order, env, policy, target);
        }
    }
}
