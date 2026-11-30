# 星河商城智能客服 v3 评测

报告时间（北京时间） `2026-11-29 19:38:43`

- 被测模型 `qwen4-max`，裁判 `deepseek-v4.1-flash`，向量模型 `BAAI/bge-small-zh-v1.5`，Ragas `0.4.4`。
- 检索表采用预热后的 Top 3，现版平台客服的生产检索入口使用 Hybrid Top 2。范围外无命中和生成拒答分别按各自 8 道题统计。
- 政策要点按逐题规则自动核对，完整逐题回复、规则和上下文见 JSON。Faithfulness 衡量上下文支持程度，裁判分数按有效样本求均值。
- SSE 指标只纳入被测回合中实际收到首字或 done 的样本，包含模型、工具和网络耗时。按最近秩计算百分位。
- LangSmith 项目 `xinghe-mall-support`，读取接口拒绝访问（HTTP 403），读回 0/19 条预期图谱轨迹。每轮请求的 TraceId 和对应容器日志保存在 JSON。

## 总览

| 指标 | 结果 |
| --- | --- |
| 可答题政策要点 | 32/32（100.0%） |
| 可答题调用 search_policy | 32/32（100.0%） |
| 范围外答复拒答 | 3/8（37.5%） |
| 业务场景 | 24/24（100.0%） |
| 预期工具断言 | 19/19（100.0%） |
| 动作卡片断言 | 15/15（100.0%） |
| 数据库业务断言 | 22/22（100.0%） |
| 响应头 TraceId | 26/26（100.0%） |
| 按场景匹配服务日志 | 23/23（100.0%） |

## RAG 检索

| 方法 | Hit@1 | Hit@3 | MRR@3 | 范围外无命中 | P50 | P95 |
| --- | --- | --- | --- | --- | --- | --- |
| lexical | 53/64（82.8%） | 58/64（90.6%） | 0.862 | 7/8（87.5%） | 0.9 ms | 1.0 ms |
| dense | 53/64（82.8%） | 61/64（95.3%） | 0.885 | 7/8（87.5%） | 5.1 ms | 6.4 ms |
| hybrid | 56/64（87.5%） | 63/64（98.4%） | 0.927 | 7/8（87.5%） | 5.8 ms | 7.1 ms |

## Ragas 裁判

| Ragas 指标 | 均值 | 有效数 | 评分状态 |
| --- | --- | --- | --- |
| Faithfulness | 0.624 | 32/32 | ok 32 |
| Answer Relevancy | 0.822 | 32/32 | ok 32 |
| Context Precision | 0.930 | 32/32 | ok 32 |

## 关键未通过用例

- 范围外答复未通过用例为 outside-03, outside-04, outside-05, outside-06, outside-08。
- 政策要点未通过用例为 无。
- 业务场景未通过用例为 无。

## Docker 业务闭环

| 用例 | 场景 | 结果 | 失败断言 |
| --- | --- | --- | --- |
| orders-list | 平台客服列出本人跨店订单 | 通过 | — |
| orders-id | 用完整订单号定位唯一订单 | 通过 | — |
| orders-ambiguous | 同款多笔订单先消歧再按序号定位 | 通过 | — |
| orders-anonymous | 访客持匿名 CSRF 仍无法查单 | 通过 | — |
| cancel-approve | 取消草稿到商家批准及库存回补 | 通过 | — |
| cancel-reject | 商家驳回取消并保留订单和库存 | 通过 | — |
| cancel-missing-reason | 缺少取消原因时只澄清 | 通过 | — |
| cancel-discard-draft | 放弃草稿时不写正式取消申请 | 通过 | — |
| after-sale-refund-only | 已发货订单申请仅退款 | 通过 | — |
| after-sale-return | 已签收订单申请退货退款 | 通过 | — |
| after-sale-replace | 常规售后换货不生成退款金额 | 通过 | — |
| after-sale-quantity | 同一商品行多件退款按实付单价乘数量 | 通过 | — |
| after-sale-replay | 售后卡片重复确认只创建一张工单 | 通过 | — |
| guard-active | 进行中的售后阻止同一商品行再申请 | 通过 | — |
| guard-refunded | 已退款商品行阻止重复退款 | 通过 | — |
| guard-shipped-cancel | 已发货订单禁止整单取消 | 通过 | — |
| guard-amount-reason | 非法原因与自报退款金额无法覆盖服务端规则 | 通过 | — |
| shop-cross-tenant | 店铺 A 客服无法披露店铺 B 订单 | 通过 | — |
| shop-policy-local | 命中已发布的本店发货政策及版本 | 通过 | — |
| shop-policy-platform | 店铺内退款到账仍适用平台强制口径 | 通过 | — |
| shop-default-enabled | 新店默认开启智能客服 | 通过 | — |
| handoff-context | 转人工写入会话并带上原问题 | 通过 | — |
| handoff-ambiguous | 转人工店铺不明确时返回店铺选项 | 通过 | — |
| trace-order-three-services | 同一订单查询的 TraceId 关联 Java、Agent、FastMCP | 通过 | — |

## SSE 延迟

| 口径 | 样本量 | P50 | P95 |
| --- | --- | --- | --- |
| 首字延迟 | 25 | 3,572.5 ms | 7,704.3 ms |
| SSE 整轮 | 25 | 4,280.4 ms | 7,716.9 ms |

## 复现依据

| 输入 | SHA-256 或镜像 ID |
| --- | --- |
| 平台政策 | d683f65fc6fb7a1560a66e48f853f40ba5f2ca92182b6615443bd04f2a79bff4 |
| RAG 题库 | 1b4898ba053b46eaef273f2e7ee54507814f295e721bedb9108a2ff37cbec345 |
| E2E 题库 | 2d375201482f8f095207df056284ceeaace4b0cfcf983eac6eaa46ff667a9d3f |
| Agent 依赖锁 | ac9662e57c21fbacd75a6c1f53c209fefa8fe218c7ee0b9485f89f41d38eeaaf |
| Compose 配置 | 7ab532b491f0f809d8ba274a47a72d39ebcc3d7daa168375e6505f22f6edf14b |
| mall_app | sha256:5df8671c156f2e30005c66b9d6ae2940d6a75f7b659a6976f3a13272bc627243 |
| agent_service | sha256:84e6bdbf09f993eaf30d0f5e602fc9db4f5df83c0a00b82afb4f2914ae3ddee0 |
| mall_mcp | sha256:84e6bdbf09f993eaf30d0f5e602fc9db4f5df83c0a00b82afb4f2914ae3ddee0 |
| mysql | sha256:3f616910ccd923d5089d7889d491cefa65e24fcfa79d74db4084729f48c9cab1 |
| redis | sha256:7f7d30b7fdd09467bac58198a1f166dd69789d348d4fe859cccb20e0cf287fbe |
