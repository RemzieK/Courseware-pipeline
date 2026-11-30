package bg.tu.unicloud.testsupport;

import java.util.HashSet;
import java.util.Set;

/**
 * H2 ALIAS target that approximates PostgreSQL's pg_trgm {@code similarity()}
 * function (trigram Jaccard similarity) so {@link bg.tu.unicloud.search.SearchSpecification}
 * can run against the in-memory H2 database used by tests. Production uses the
 * real pg_trgm extension; this exists purely to let the search tests execute.
 */
public final class H2SimilarityFunction {

    private H2SimilarityFunction() {
    }

    public static double similarity(String a, String b) {
        if (a == null || b == null) {
            return 0d;
        }
        Set<String> trigramsA = trigrams(a.toLowerCase());
        Set<String> trigramsB = trigrams(b.toLowerCase());
        if (trigramsA.isEmpty() || trigramsB.isEmpty()) {
            return a.equalsIgnoreCase(b) ? 1d : 0d;
        }
        Set<String> intersection = new HashSet<>(trigramsA);
        intersection.retainAll(trigramsB);
        Set<String> union = new HashSet<>(trigramsA);
        union.addAll(trigramsB);
        return (double) intersection.size() / union.size();
    }

    private static Set<String> trigrams(String value) {
        String padded = "  " + value + " ";
        Set<String> result = new HashSet<>();
        for (int i = 0; i < padded.length() - 2; i++) {
            result.add(padded.substring(i, i + 3));
        }
        return result;
    }
}
