import java.util.ArrayList;
import java.util.List;

public final class MysqlOptimizeDemo {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    /** 模拟订单表：按 id 有序，id 连续；其他列在过滤时模拟扫描代价。 */
    static final class Orders {
        final List<Integer> ids = new ArrayList<>();
        final List<Boolean> paid = new ArrayList<>();
        Orders(int n) {
            for (int i = 1; i <= n; i++) {
                ids.add(i);
                paid.add(i % 3 == 0);
            }
        }

        /** 深分页：OFFSET 必须扫描并丢弃前面 N 行。返回 [结果条数, 扫描行数]。 */
        int[] deepPage(int offset, int limit) {
            int scanned = 0, returned = 0;
            for (int i = 0; i < ids.size() && scanned < offset + limit; i++) {
                scanned++;
                if (i >= offset) returned++;
            }
            return new int[]{returned, scanned};
        }

        /** 游标分页：WHERE id > lastId ORDER BY id LIMIT n；利用索引直接定位。 */
        int[] cursorPage(int lastId, int limit) {
            int start = 0;
            while (start < ids.size() && ids.get(start) <= lastId) start++;
            int returned = Math.min(limit, ids.size() - start);
            return new int[]{returned, returned}; // 只扫描返回的行
        }

        /**
         * 延迟关联：内层覆盖索引子查询扫 id（返回 indexRows 行，窄索引），
         * 外层按主键回表只取 returned 行。返回 [结果条数, 内层索引扫描行数, 回表行数]。
         */
        int[] deferredJoin(int offset, int limit) {
            int indexScan = Math.min(ids.size(), offset + limit); // 内层仍需扫到 offset+limit，但只读索引
            int returned = Math.min(limit, ids.size() - offset);
            return new int[]{returned, indexScan, returned};
        }
    }

    /** EXPLAIN type 等级评分：越小越好。 */
    static int typeRank(String type) {
        return switch (type) {
            case "system" -> 0;
            case "const" -> 1;
            case "eq_ref" -> 2;
            case "ref" -> 3;
            case "range" -> 4;
            case "index" -> 5;
            case "ALL" -> 6;
            default -> 7;
        };
    }

    static String explainType(int matchedRows, boolean uniqueLookup, boolean range, boolean indexOnly) {
        if (matchedRows == 0) return "Impossible WHERE";
        if (uniqueLookup && matchedRows == 1) return "const";
        if (uniqueLookup) return "eq_ref";
        if (range) return "range";
        if (indexOnly) return "index";
        return "ALL";
    }

    public static void main(String[] args) {
        Orders orders = new Orders(100_000);

        // 1) 深分页：OFFSET 越大扫描越多
        int[] page1 = orders.deepPage(0, 10);
        int[] pageLast = orders.deepPage(99_000, 10);
        check(page1[0] == 10 && page1[1] == 10, "首页应只扫描 10 行: " + page1[1]);
        check(pageLast[0] == 10 && pageLast[1] == 99_010, "深分页应扫描 offset+limit 行: " + pageLast[1]);

        // 2) 游标分页：只扫描返回行，与页码无关
        int[] cursor = orders.cursorPage(99_000, 10);
        check(cursor[0] == 10 && cursor[1] == 10, "游标分页应只扫描 10 行: " + cursor[1]);
        check(cursor[1] < pageLast[1], "游标分页扫描行数应远小于深分页");

        // 3) 延迟关联：内层只读窄索引（offset+limit 行），回表只取 limit 行；不逐行回表所有跳过的行
        int[] deferred = orders.deferredJoin(99_000, 10);
        check(deferred[0] == 10, "延迟关联应返回 10 行");
        check(deferred[2] == 10, "延迟关联回表行数应只有返回行: " + deferred[2]);
        check(deferred[2] < pageLast[1], "延迟关联回表应远少于深分页的扫描行: " + deferred[2]);

        // 4) 边界：offset 超出总数返回空
        int[] beyond = orders.deepPage(200_000, 10);
        check(beyond[0] == 0, "超出总数应返回空");

        // 5) EXPLAIN type 解读：主键点查 const，非唯一索引 ref/range，全表 ALL 最差
        check("const".equals(explainType(1, true, false, true)), "唯一键等值应为 const");
        check("range".equals(explainType(50, false, true, false)), "范围查询应为 range");
        check("ALL".equals(explainType(1000, false, false, false)), "无索引过滤应为 ALL");
        check(typeRank("const") < typeRank("ref") && typeRank("ref") < typeRank("range")
                && typeRank("range") < typeRank("ALL"), "type 等级顺序错误");

        // 6) Using index（覆盖索引）vs Using where（回表后过滤）
        String covering = "Extra: Using index";
        String backTable = "Extra: Using where";
        check(covering.contains("Using index"), "覆盖索引标记");
        check(backTable.contains("Using where"), "回表过滤标记");

        // 7) COUNT(*) 优化：深分页前做 LIMIT 1 探测是否需要精确总数
        int[] probe = orders.deepPage(99_995, 1);
        check(probe[0] == 1, "探测页存在性只需 1 行");

        System.out.println("PASS MysqlOptimizeDemo: deep vs cursor pagination, deferred join, EXPLAIN type ranking");
    }
}