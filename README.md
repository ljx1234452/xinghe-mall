# 星河商城与智能客服

星河商城是一个多店铺电商项目。平台管理店铺，商家维护商品并处理订单与售后，顾客在店铺下单后可在「消息」页查单、咨询政策、发起取消或售后申请，以及联系店铺人工客服。

| 目录 | 职责 |
| --- | --- |
| [mall/](mall/) | Java Spring Boot 后端、Vue 3 前端、订单与售后、人工客服和 MySQL 数据迁移 |
| [agent/](agent/) | Python FastAPI、LangGraph、Qwen、RAG 和 FastMCP。处理政策问答、订单工具调用和流式回复 |
| [compose.yaml](compose.yaml) | 一起构建和启动商城、智能客服、FastMCP、MySQL、Redis |

商城后端验证顾客的登录状态和数据权限，智能客服通过 FastMCP 查询授权范围内的订单。涉及取消或售后的操作由顾客通过商城确认卡片提交。平台和店铺政策可作为答复依据，答复中可展示引用来源。

## 当前版本与验收

当前发行版将智能客服集成到商城「消息」页。上线验收使用 `qwen3.8-max-0902`，覆盖查单权限、取消确认、售后、政策引用和人工转接，**24/24 个业务场景通过**。同一版客服的政策问答评测覆盖 32 道可答题，平均忠实度 **0.880**。 [v3 评测说明](agent/data/evaluation/v3/README.md) · [上线版 HTML 报告](agent/data/evaluation/v3/report_v3_live_faithfulness_20261129.html)

## 选择下载方式

| 方式 | 入口 | 适用场景 |
| --- | --- | --- |
| Docker 一体版 | [`main` 主分支](https://github.com/ljx1234452/xinghe-mall/tree/main) | 一次构建和启动商城、客服及依赖服务 |
| 拆分版 · Java 商城 | [`standalone-mall` 分支](https://github.com/ljx1234452/xinghe-mall/tree/standalone-mall) | 单独下载 Java 后端和 Vue 前端 |
| 拆分版 · Agent 客服 | [`standalone-agent` 分支](https://github.com/ljx1234452/xinghe-mall/tree/standalone-agent) | 单独下载智能客服和 FastMCP 工具服务 |

两个拆分分支来自同一版源码，可以分别克隆到两个本地 Git 仓库。也可以打开分支后，通过 GitHub 的 **Code → Download ZIP** 分别下载。

```sh
git clone --single-branch --branch standalone-mall https://github.com/ljx1234452/xinghe-mall.git xinghe-mall-local
git clone --single-branch --branch standalone-agent https://github.com/ljx1234452/xinghe-mall.git xinghe-agent-local
```

按拆分分支首页说明分别启动。商城默认访问本机 Agent 的 `8090` 端口，Agent 默认通过 MCP 查询本机商城的 `8818` 端口。使用其他端口时，分别调整 `XINGHE_ASSISTANT_BASE_URL` 和 `MALL_JAVA_BASE_URL`。两个分支首页都标注了对应的主分支提交，方便核对版本。

## Docker Compose 三步启动

使用 Docker Desktop，或安装 Docker Engine 和 Compose v2 插件。在克隆后的仓库根目录执行以下操作。

1. 执行 `cp .env.example .env`，填入 `DASHSCOPE_API_KEY`、两组 MySQL 密码、两组服务共享密钥和平台管理员密码。用 `openssl rand -hex 24` 分别生成独立的密钥。平台管理员密码至少 12 个字符且不超过 72 个 UTF-8 字节。根据百炼业务空间设置 `DASHSCOPE_BASE_URL` 和 `DASHSCOPE_MODEL`。如需复现当前验收，配置同一模型。实际 `.env` 和密钥保存在部署机器上。
2. 执行 `docker compose config --quiet` 校验配置，再执行 `docker compose up -d --build --wait`。首次启动会构建镜像并初始化数据库。运行 `docker compose ps` 查看五个服务的状态。
3. 打开 [商城](http://127.0.0.1:8818)。在[平台管理](http://127.0.0.1:8818/platform.html)用 `XINGHE_PLATFORM_ADMIN_USERNAME` 和 `XINGHE_PLATFORM_ADMIN_PASSWORD` 登录，开通店铺并获取首个商家账号。商家上架商品后，顾客可以在店铺注册、下单，并在[顾客消息页](http://127.0.0.1:8818/orders.html#support)测试智能客服。

本机演示可在首次启动前将 `SPRING_PROFILES_ACTIVE` 改为 `redis-session,demo`。该配置创建青屿文具和山岚杂货两家店铺，商家账号分别为 `merchant-a` / `demo-a` 和 `merchant-b` / `demo-b`。登录[商家工作台](http://127.0.0.1:8818/live.html)即可添加商品。顾客账号在页面自行注册。

| 服务 | 宿主机入口 | Compose 网络 |
| --- | --- | --- |
| `mall_app` | `127.0.0.1:8818` | `mall-app:8818` |
| `agent_service` | `127.0.0.1:8090`，可访问 `/ready` | `agent-service:8080` |
| `mall_mcp` | | `mall_mcp:8091/mcp` |
| `mysql` | | `mysql:3306` |
| `redis` | | `redis:6379` |

表中是仓库默认端口。要复现现有部署端口，在 `.env` 中把 `MALL_HOST_PORT` 设为 `18818`，把 `AGENT_HOST_PORT` 设为 `18090`。两者默认只监听部署机器的回环地址。

## 数据与验证

- 首次创建 MySQL 卷时会初始化 `xinghe_mall`，商城由 Flyway 自动执行迁移。客服通过 FastMCP 从 Java 后端实时查询商城订单。
- MySQL、Redis、客服模型缓存、Chroma 向量库和店铺政策索引分别写入命名卷。向量模型在首次使用时下载，可以用 `HF_ENDPOINT` 调整下载地址。使用 `docker compose restart` 重启服务，或用 `docker compose down` 停止并移除容器，都会保留卷。仅在明确需要清空所有部署数据时使用 `docker compose down -v`。
- 使用 `docker compose config --quiet` 校验配置。验证客服链路时，从顾客消息页查询刚下的订单并提交取消或售后确认卡片，再使用 `docker compose logs mall_app agent_service mall_mcp | rg 'trace='` 查看跨服务日志。没有安装 ripgrep 时可以使用 `grep 'trace='`。
- 现有 MySQL 卷只在首次初始化时读取数据库账号密码。修改已有部署的数据库密码时，先在 MySQL 更新对应账号，再更新 `.env` 和重建容器。

源码开发与独立启动参见 [商城说明](mall/README.md)和 [客服 Agent 说明](agent/README.md)。客服 Agent 保留其 [MIT 许可证与原版权声明](agent/LICENSE)。
