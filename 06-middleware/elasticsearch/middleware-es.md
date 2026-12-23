---
title: 检索与倒排索引拓展
id: middleware-es
category: middleware
level: extension
content_status: reviewed
verification: verified
priority: low
prerequisites: ["mysql-index"]
tags: ["Elasticsearch", "Inverted Index", "Search"]
estimated_hours: 4
---

# 检索与倒排索引拓展

## 1. 学习目标

对比 B+Tree 前缀匹配与倒排索引（Term → Posting List）的适用差异；区分 `text`（分词、相关性打分）与 `keyword`（不分词、精确过滤/聚合）；理解深分页 `from + size` 为何受限及 `search_after` 游标替代方案。

## 2. 前置知识

`mysql-index`：[B+Tree 与执行计划](../../04-database/mysql/index/mysql-index.md)。

## 3. 核心概念

- **倒排索引（Inverted Index）**：从词项（Term）映射到包含它的文档 ID 列表（Posting List）及词频（TF）与位置，避免全量正排扫描。
- **分词（Tokenization）与 `text` / `keyword`**：`text` 字段在写入和查询时经分词器拆词；`keyword` 保留完整原串并区分大小写，用于状态码、分类过滤与聚合。
- **相关性打分（BM25 / TF-IDF）**：词频越高、文档越短且词在全集越稀有（IDF 越大），文档相关性得分越高。
- **写时刷新（Refresh vs Flush）**：Elasticsearch 文档先写内存缓冲与 Translog，默认每秒 `refresh` 生成不可变段（Segment）后才可被检索，因此属于**近实时（NRT）**而非写入瞬间强可见。

## 4. 底层原理

关系型数据库 B+Tree 索引按整列前缀排序，遇到 `LIKE '%并发%'` 无法定位起点只能全表/全索引扫描；搜索引擎底层（Apache Lucene）把文本切分归一后构建 FST 词典与压缩倒排链表（RoaringBitmap/Frame Of Reference），多条件 AND 查询直接对多个 Posting List 求交集并在 Filter 上下文缓存位图结果（跳过打分）。同时分段不可变（Immutable Segment）设计让删除变成打 `.del` 标记并在后台段合并（Merge）时物理清理；分布式下分片各自独立打分再按全局协调汇总，导致 `from + size` 深分页在每个分片都要取回 `from + size` 条并汇总丢弃，默认被 `index.max_result_window=10000` 拦截。

## 5. 执行流程

1. 写入建索引：文档进入后经分词器提取词项，在倒排表记录 `(docId, tf)`；更新本质是先标记旧文档删除再写入新版本。
2. 检索链路：查询词分词 → Filter 精确过滤（如 `category`、`price <= max`）→ 倒排表求交集 → 计算词频与逆文档频率（TF-IDF/BM25）排序返回。
3. 深分页拦截：`from + size` 超过窗口限制直接拒绝，改用排序字段 + `search_after` 游标向后翻页。
4. 删除与边界：删除文档同步清理倒排项；空白查询或未知词项直接返回空结果。

## 6. 代码示例

[ElasticsearchDemo.java](../examples/ElasticsearchDemo.java)：演示分词后倒排索引建立、多词 AND 求交、词频加 IDF 相关性排序、`keyword` 区分大小写过滤、数值范围过滤、文档删除清理以及 `max_result_window` 超限提示。

```powershell
java 06-middleware/examples/ElasticsearchDemo.java
```

期望输出 `PASS ElasticsearchDemo: inverted index, TF-IDF ranking, keyword/range filter, delete, window guard`。示例为单机简化模型，未连接真实 Elasticsearch 节点。

## 7. 实战练习

1. 在 `ElasticsearchDemo` 中增加同义词或中文双字切分分词器，观察召回率与精确度变化；
2. 扩展实现 `search_after`：按 `(score, docId)` 游标定位下一页，验证无需从 0 跳过前 N 条；
3. 思考：若商品价格与库存频繁变动，为什么不直接用 ES 当交易事实库，而把 DB 作真源再异步同步到 ES？

## 8. 常见问题

- **对订单号、状态码使用 `text` 类型**：被分词拆开导致精确匹配错乱或无法聚合，应设为 `keyword`。
- **把 ES 当唯一主库使用**：默认近实时刷新窗口且无本地强事务 ACID，异步同步延迟或写入部分分片失败需要以 DB 事实表为准重建索引。
- **使用大 `from + size` 做全量导出**：拖垮协调节点内存触发熔断，导出应使用 `search_after + PIT（Point in Time）`。

## 9. 性能与风险

倒排索引用额外磁盘与建索引 CPU 换取多维复杂检索速度；高频更新同一文档会引发大量段合并（IO 毛刺）和删除墓碑堆积。数据同步通常结合 Outbox 或 Binlog（如 Canal）消费幂等写入 ES，并按业务版本号丢弃乱序旧事件以防索引覆盖回退。

## 10. 面试问题

1. 为什么 MySQL 模糊查询 `%keyword%` 慢，而 Elasticsearch 快？
   - 答题要点：B+Tree 按值前缀有序，中缀匹配失去二分定位能力；ES 预先分词建倒排表，查询直接定位 Term 求交集并用位图缓存过滤。
2. `text` 和 `keyword` 字段的核心区别及使用场景？
   - 答题要点：是否分词、是否参与相关性打分；全文搜索用 `text`，精确筛选/排序/聚合用 `keyword`（或 `fields` 多字段映射）。
3. Elasticsearch 为什么不建议深分页？怎么解决？
   - 答题要点：分布式分片各自取 `from + size` 到协调节点汇总排序，内存与网络按分片数放大；用 `search_after`（配合 PIT）顺序翻页。

## 11. 验收标准

- 示例 `ElasticsearchDemo.java` 编译运行通过；
- 能说清倒排索引、`text/keyword`、近实时刷新与 DB→ES 同步边界；
- 不宣称本地实验代表集群真实检索延迟。

## 12. 参考资料

- [Elasticsearch Reference: Inverted Index & Mapping](https://www.elastic.co/guide/en/elasticsearch/reference/current/mapping-types.html)
- [Elasticsearch Reference: Paginate Search Results](https://www.elastic.co/guide/en/elasticsearch/reference/current/paginate-search-results.html)
