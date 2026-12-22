---
title: 负载均衡与路由
id: dist-balancing
category: distributed-system
level: intermediate
content_status: reviewed
verification: verified
priority: high
prerequisites: ["dist-discovery"]
tags: ["Load Balancing", "Consistent Hash", "Routing"]
estimated_hours: 4
---

# 负载均衡与路由

## 1. 学习目标

说清轮询、加权轮询、最少连接、一致性哈希的适用场景与差异；理解一致性哈希为什么在节点增减时只影响少量 key；知道 L4 与 L7 的区别；会用健康检查与无可用上游时的明确报错保护入口。

## 2. 前置知识

`dist-discovery`：[注册发现与配置](../service-discovery/dist-discovery.md)。

## 3. 核心概念

- **轮询**：顺序分配，假设各实例能力相同。
- **加权轮询**：按实例权重分配（CPU/内存不同的机器）。
- **最少连接**：选当前活跃连接最少的实例，适合慢请求/长连接。
- **一致性哈希**：key 与节点都映射到哈希环，按顺时针找最近节点；虚拟节点让分布均匀。
- **L4 vs L7**：L4 看 IP/端口（快、不看内容）；L7 看 HTTP 路径/头（路由、改写、灰度）。
- **健康检查**：连续失败摘除，恢复后加回（需避免抖动）。
- **无可用实例**：返回明确错误（502），不能静默超时。
- **会话粘性**：同用户落到同一实例（一致性哈希或 cookie）。
- **取模哈希**：节点数变化导致大量 key 重排（一致性哈希要解决的痛点）。

## 4. 底层原理

轮询用计数器取模；加权轮询按权重展开槽位轮转；最少连接读取实时连接数做比较。一致性哈希建立环：把节点和 key 都哈希到 `[0, 2^64)`，key 顺时针第一个节点负责；虚拟节点让每个物理节点在环上出现多次，缓解分布不均。节点加入/退出只影响环上相邻区间的 key。哈希函数必须混合良好，否则虚拟节点会聚集在环的一侧导致负载倾斜。

## 5. 执行流程

请求到达入口（Nginx/网关）→ 按路由规则选上游组 → 负载均衡算法选实例（跳过不健康）→ 转发 → 失败按策略重试（仅幂等请求）→ 健康检查更新实例状态。

## 6. 代码示例

[LoadBalancingDemo.java](../examples/LoadBalancingDemo.java)：轮询顺序、加权轮询按权重分配、最少连接动态选择、一致性哈希同 key 稳定、节点减少后仍有 key 留在原实例（对比取模哈希重排）、空列表报错、粘性会话。

```powershell
java 07-distributed-system/examples/LoadBalancingDemo.java
```

期望 `PASS LoadBalancingDemo`。

## 7. 实战练习

1. 轮询：s1→s2→s3→s1；
2. 加权轮询（s1 权重 2）一轮 4 次中 s1 出现 2 次；
3. 最少连接选活跃连接最少的实例，负载变化后动态调整；
4. 一致性哈希：同 key 10 次都落同一实例；移除 s1 后仍有一部分 key 落在 s2/s3；
5. 对比取模哈希：节点从 3 变 2 时大量 key 被重排。

## 8. 常见问题

- 会话状态放本地内存 + 轮询 → 用户请求落到别的实例丢会话（应无状态或粘性/共享会话）。
- 一致性哈希不做虚拟节点 → 分布严重不均。
- 健康检查只看端口，实例业务已坏仍被打到。
- 重试不区分是否幂等，重复下单。
- 全部实例不可用时不摘除，请求全部超时。

## 9. 性能与风险

最少连接需要维护连接数（有并发更新成本）。一致性哈希在节点下线时会短暂有部分 key 漂移（应配合超时与重试）。L7 代理解析 HTTP 成本高于 L4。哈希环重建（大集群）需要缓存或增量更新。

## 10. 面试问题

1. 常见负载均衡算法？答：轮询、加权、最少连接、一致性哈希、随机。
2. 一致性哈希为什么节点变化影响小？答：只有相邻区间 key 重新映射。
3. 虚拟节点的作用？答：让环上分布均匀。
4. 会话如何保持一致性？答：无状态/粘性会话/集中式 session。
5. L4 与 L7 的区别？答：传输层转发 vs 应用层内容路由。

## 11. 验收标准

示例通过；独立练习覆盖四种算法与一致性哈希 vs 取模；能说明健康检查与无可用实例处理。

## 12. 参考资料

- [AWS 文档：Elastic Load Balancing 算法](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/load-balancer-target-groups.html)
- [Nginx 文档：upstream 负载均衡](https://nginx.org/en/docs/http/ngx_http_upstream_module.html)