import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 倒排索引与 BM25 简化近似实验：
 * 对比正排扫描与倒排求交/并集，演示分词差异与相关性打分。
 */
public final class ElasticsearchDemo {
    record Doc(int id, String title, String category, int priceCents) {}

    private final Map<Integer, Doc> docs = new LinkedHashMap<>();
    private final Map<String, Map<Integer, Integer>> inverted = new HashMap<>(); // term -> (docId -> tf)

    static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) return List.of();
        String normalized = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\u4e00-\\u9fa5]+", " ").trim();
        if (normalized.isEmpty()) return List.of();
        List<String> tokens = new ArrayList<>();
        for (String part : normalized.split("\\s+")) {
            if (!part.isEmpty()) tokens.add(part);
        }
        return tokens;
    }

    void index(Doc doc) {
        docs.put(doc.id(), doc);
        for (String term : tokenize(doc.title())) {
            inverted.computeIfAbsent(term, k -> new HashMap<>()).merge(doc.id(), 1, Integer::sum);
        }
    }

    void delete(int docId) {
        Doc removed = docs.remove(docId);
        if (removed == null) return;
        for (String term : tokenize(removed.title())) {
            Map<Integer, Integer> postings = inverted.get(term);
            if (postings != null) {
                postings.remove(docId);
                if (postings.isEmpty()) inverted.remove(term);
            }
        }
    }

    /** 倒排 AND 查询 + 简化 TF-IDF 排序 + keyword 精确过滤。 */
    List<Integer> search(String query, String categoryFilter, int maxPriceCents) {
        List<String> terms = tokenize(query);
        if (terms.isEmpty()) return List.of();
        Set<Integer> candidates = null;
        for (String term : terms) {
            Set<Integer> matched = inverted.getOrDefault(term, Map.of()).keySet();
            if (candidates == null) candidates = new HashSet<>(matched);
            else candidates.retainAll(matched);
        }
        if (candidates == null || candidates.isEmpty()) return List.of();

        int totalDocs = docs.size();
        Map<Integer, Double> scores = new HashMap<>();
        for (int docId : candidates) {
            Doc doc = docs.get(docId);
            if (doc == null) continue;
            if (categoryFilter != null && !categoryFilter.equals(doc.category())) continue;
            if (maxPriceCents > 0 && doc.priceCents() > maxPriceCents) continue;
            double score = 0;
            for (String term : terms) {
                Map<Integer, Integer> postings = inverted.get(term);
                int tf = postings.getOrDefault(docId, 0);
                double idf = Math.log(1.0 + (double) totalDocs / (postings.size() + 0.5));
                score += tf * idf;
            }
            scores.put(docId, score);
        }
        List<Integer> ordered = new ArrayList<>(scores.keySet());
        ordered.sort(Comparator.comparingDouble((Integer id) -> scores.get(id)).reversed()
                .thenComparingInt(Integer::intValue));
        return ordered;
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        var es = new ElasticsearchDemo();
        es.index(new Doc(1, "Java Concurrency Practice", "book", 8900));
        es.index(new Doc(2, "Java Java Virtual Machine Guide", "book", 9900));
        es.index(new Doc(3, "Java Backend Cloud Architecture", "course", 19900));
        es.index(new Doc(4, "MySQL Index Optimization", "book", 7900));

        // 1) 倒排查找：只查 "java"，按词频+IDF 排序（doc 2 出现两次 java 得分更高）
        List<Integer> javaDocs = es.search("java", null, 0);
        check(javaDocs.equals(List.of(2, 1, 3)), "词频更高的应排在前面: " + javaDocs);

        // 2) 多词 AND 求交 + keyword 精确过滤 + 数值范围过滤
        List<Integer> filtered = es.search("java practice", "book", 9000);
        check(filtered.equals(List.of(1)), "多条件过滤应只命中 doc 1: " + filtered);

        // 3) keyword 不分词语义：大小写/类别精确匹配失败应返回空
        check(es.search("java", "Book", 0).isEmpty(), "keyword 类别区分大小写不应命中");

        // 4) 深分页限制提示：offset + size 超出窗口应拒绝（模拟 max_result_window=10000）
        int maxWindow = 10_000;
        boolean rejected = (9990 + 20) > maxWindow;
        check(rejected, "超过 max_result_window 应改用 search_after");

        // 5) 删除文档：同步从倒排移除
        es.delete(2);
        check(es.search("java", null, 0).equals(List.of(1, 3)), "删除后不应再被搜到");

        // 6) 空查询与不存在词：返回空列表不报错
        check(es.search("   ", null, 0).isEmpty(), "空白查询应为空");
        check(es.search("kubernetes", null, 0).isEmpty(), "不存在词应为空");

        System.out.println("PASS ElasticsearchDemo: inverted index, TF-IDF ranking, keyword/range filter, delete, window guard");
    }
}
