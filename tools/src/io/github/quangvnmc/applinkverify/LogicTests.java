package io.github.quangvnmc.applinkverify;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Plain-JVM logic tests for pure helpers in AppLinkConfig and Approver.
 * Run with tools/run-logic-tests.sh.
 */
public final class LogicTests {
    private static int passed;
    private static int failed;

    private LogicTests() {
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }

    public static void main(String[] args) {
        // AppLinkConfig.normalizeHost
        check("normalize bare", "example.com".equals(AppLinkConfig.normalizeHost("Example.COM")));
        check("normalize https URL",
                "example.com".equals(AppLinkConfig.normalizeHost("https://Example.com/path?x=1#f")));
        check("normalize wildcard",
                "*.example.com".equals(AppLinkConfig.normalizeHost("*.Example.com")));
        check("normalize trailing dot",
                "example.com".equals(AppLinkConfig.normalizeHost("example.com.")));
        check("normalize port",
                "example.com".equals(AppLinkConfig.normalizeHost("example.com:443")));
        check("reject bad wildcard", AppLinkConfig.normalizeHost("a*.example.com") == null);
        check("reject space", AppLinkConfig.normalizeHost("exa mple.com") == null);
        check("reject single label", AppLinkConfig.normalizeHost("localhost") == null);

        // AppLinkConfig.hostMatches
        check("exact match", AppLinkConfig.hostMatches("Example.com", "example.com"));
        check("wildcard subdomain",
                AppLinkConfig.hostMatches("a.example.com", "*.example.com"));
        check("wildcard bare domain",
                AppLinkConfig.hostMatches("example.com", "*.example.com"));
        check("wildcard no partial suffix",
                !AppLinkConfig.hostMatches("badexample.com", "*.example.com"));

        // Priority lookup
        Map<String, String> priority = new HashMap<>();
        priority.put("example.com", "pkg.exact");
        priority.put("*.example.com", "pkg.wild");
        check("priority exact wins",
                "pkg.exact".equals(AppLinkConfig.priorityPackageForHost(priority, "EXAMPLE.com")));
        check("priority wildcard subdomain",
                "pkg.wild".equals(AppLinkConfig.priorityPackageForHost(priority, "a.example.com")));
        priority.put("*.a.example.com", "pkg.deep");
        check("priority longer wildcard wins",
                "pkg.deep".equals(AppLinkConfig.priorityPackageForHost(priority, "x.a.example.com")));
        check("priority no match",
                AppLinkConfig.priorityPackageForHost(priority, "other.org") == null);
        check("priority null host",
                AppLinkConfig.priorityPackageForHost(priority, null) == null);

        // Approver declared host matching
        Set<String> exact = new HashSet<>();
        exact.add("example.com");
        List<String> patterns = new ArrayList<>(Arrays.asList("*.foo.com"));
        Approver.DeclaredHosts declared = new Approver.DeclaredHosts(exact, patterns);
        check("declared exact", declared.matches("Example.com"));
        check("declared wildcard sub", declared.matches("x.foo.com"));
        check("declared wildcard bare", declared.matches("foo.com"));
        check("declared wildcard non-match", !declared.matches("badfoo.com"));
        check("declared size", declared.size() == 2);

        check("approver hostMatches exact", Approver.hostMatches("Example.com", "example.com"));
        check("approver hostMatches wildcard",
                Approver.hostMatches("x.foo.com", "*.foo.com"));
        check("approver hostMatches bare wildcard",
                Approver.hostMatches("foo.com", "*.foo.com"));
        check("approver hostMatches invalid wildcard",
                !Approver.hostMatches("x.foo.com", "*foo.com"));

        // Multi-app approved-candidate merging/priority ordering
        List<String> original = Arrays.asList("b:1", "z:removed");
        List<String> candidates = Arrays.asList("a:1", "a:2", "b:1");
        java.util.function.Function<String, String> pkgOf =
                item -> item.substring(0, item.indexOf(':'));
        List<String> merged = Approver.mergeApprovedCandidates(
                original, candidates, pkgOf, String::equals, "a");
        check("merged includes all candidates and filters original",
                merged.equals(Arrays.asList("a:1", "a:2", "b:1")));
        List<String> mergedNoPriority = Approver.mergeApprovedCandidates(
                original, candidates, pkgOf, String::equals, null);
        check("merged preserves original order without priority",
                mergedNoPriority.equals(Arrays.asList("b:1", "a:1", "a:2")));
        List<String> mergedMissingPriority = Approver.mergeApprovedCandidates(
                null, candidates, pkgOf, String::equals, "missing");
        check("missing priority package leaves order unchanged",
                mergedMissingPriority.equals(Arrays.asList("a:1", "a:2", "b:1")));

        System.out.println("Passed: " + passed + ", Failed: " + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
