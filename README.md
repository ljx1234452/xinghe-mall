# 星河商城服务平台

星河商城服务平台让商家经营自己的线上店铺，并为消费者提供购物和售后服务。

## 三端面向谁

| 入口 | 使用者 | 产品范围 |
| --- | --- | --- |
| A 端 · 平台管理 | 平台运营人员 | 开通、查看和管理店铺，管理商家的后台账号及状态 |
| B 端 · 商家后台 | 商家及其员工 | 管理本店的商品、库存、订单和售后工单 |
| C 端 · 消费者店铺 | 访客和消费者 | 浏览在售商品、下单、查询自己的订单、咨询客服和提交售后申请 |

前端负责展示页面、接收输入和反馈操作结果。后端验证身份和权限，按业务规则查询或写入数据库。比如商家点击「上架」时，前端发出请求并展示结果，Java 后端确认商品属于当前商家后更新状态。C 端查询店铺时，后端只返回该店已上架的商品。后续接入 Python 客服 Agent 后，Agent 会通过商城 API 查订单和提交工单。

当前版本支持 A 端开通店铺、B 端管理商品、订单和售后，以及 C 端浏览、提交测试订单、查单、确认收货和申请售后。测试订单无需付款。已有青屿文具和山岚杂货保留原店铺编号和商品归属。

顾客从商品详情选款，点击「立即购买」并登录，填写收货信息后提交。顾客可在[我的订单](http://127.0.0.1:8819/orders.html#orders)查看物流、确认收货或为待发货订单填写原因并申请取消。商家在[订单管理](http://127.0.0.1:8819/live.html#orders)可以查看待审批订单并批准或驳回。审批期间暂停发货，批准后订单取消并回补库存，驳回原因会显示在顾客的订单详情里。

顾客可在[地址簿](http://127.0.0.1:8819/orders.html#addresses)新增、编辑或删除常用地址。结算时可选常用地址，也可临时填写。订单详情保留提交时的收货信息。商家可用「查看待发货」进入待发货列表，或粘贴完整订单号后直接打开订单详情。

[购物车](http://127.0.0.1:8819/orders.html#cart)按顾客账号保存，支持跨店加购和按店结算。同店勾选的商品合成一张订单，只有下单成功的条目会移出购物车。结算后 B、C 两端都能查看整单明细，取消待发货订单会回补每条明细的库存。新订单明细写入 `mall_order_line`，旧表 `mall_order_item` 的历史明细仍可读取。

已发货或已完成的订单可按商品明细申请售后。同一条明细同时只能有一张进行中的工单。商家在[售后管理](http://127.0.0.1:8819/live.html#after-sales)受理或驳回申请，受理后可记录处理结果。顾客在原订单查看进度和结果。

顾客可以从店铺、商品、订单或售后工单发起人工咨询，在[消息](http://127.0.0.1:8819/orders.html#support)查看历史。顾客导航中的「消息」会提示商家回复的未读数量。商家在[客服工作台](http://127.0.0.1:8819/live.html#support)按咨询状态查看本店消息、回复和结束会话。关联内容随消息保存，打开时使用商城原有的访问权限。

## A 端平台管理交互原型

用浏览器打开 [A 端平台管理交互原型](docs/星河商城-A端平台管理交互原型.html)，点击「填入演示账号」后登录。可从两家示例店铺开始，体验开通第三家店、修改店名、停用及恢复店铺、管理商家账号。顶部「场景模拟」可查看查询失败后的重试和保存失败后的输入保留。

原型数据保存在当前浏览器。运行 `npm.cmd --prefix frontend run design:platform` 可重新生成单文件原型。

## 星河蓝前端 Demo

在项目根目录运行以下命令，再打开 [商品 Demo](http://127.0.0.1:8820/demo.html)。

```powershell
npm.cmd --prefix frontend ci
npm.cmd --prefix frontend run demo
```

从 B 端点「新增商品」，再点「填入鼠标垫示例」。保存草稿后，通过同一行的「预览」检查 C 端。接着上架、编辑库存为 0、下架，每次打开这条商品的预览查看变化。

Demo 使用浏览器本地模拟数据。商品接口集中在 `frontend/src/demo/demo-products.ts`，包含读取、新增、编辑和上下架。C 端购买入口提供订单模块的进度提示。

## 前后端联调版

Windows 启动脚本使用 8819，手动启动的默认端口为 8818。

访问根网址会进入新版商家后台。原先带 `?shop=` 的链接会转到对应的消费者店铺。

### A 端平台管理

首次启动时，从部署环境为后端提供 `XINGHE_PLATFORM_ADMIN_USERNAME` 和 `XINGHE_PLATFORM_ADMIN_PASSWORD`，再打开[平台管理](http://127.0.0.1:8819/platform.html)登录。管理员密码至少 12 个字符且最多 72 个 UTF-8 字节。初始化会保留已有管理员密码、店名和状态。

本地首次创建平台管理员时，可在 PowerShell 中输入凭证并启动新版商城。

```powershell
$platformCredential = Get-Credential -UserName 'platform-admin' -Message '设置星河商城平台管理员'
$env:XINGHE_PLATFORM_ADMIN_USERNAME = $platformCredential.UserName
$env:XINGHE_PLATFORM_ADMIN_PASSWORD = $platformCredential.GetNetworkCredential().Password
try {
    .\start-mall.cmd
} finally {
    Remove-Item Env:XINGHE_PLATFORM_ADMIN_PASSWORD
}
```

开通店铺后，页面展示首个商家账号、一次性临时密码以及 B、C 端入口。商家使用临时密码登录并设置新密码，再重新登录。同一个浏览器可以在不同标签页同时登录 A、B 两端，退出其中一端不会退出另一端。

### B 端商品管理

按下面的 Windows 说明启动 Java 后端，打开 [商家商品管理](http://127.0.0.1:8819/live.html)。使用 `merchant-a` / `demo-a` 登录青屿文具，或使用 `merchant-b` / `demo-b` 登录山岚杂货。两个账号看到各自店铺的后台商品。

商家登录后可点击右上角「修改密码」，输入当前密码并设置新密码。保存后，商家需要用新密码重新登录。

联调版使用星河蓝界面。商品搜索、筛选、计数、排序和分页由后端处理。新增、编辑、商家预览、单件及批量上下架和缺货下架均已连接 Java 和 MySQL。商家预览可打开本店草稿，已上架商品可进一步打开公开详情。库存为 0 的商品保持公开，直至商家确认下架。

新增或编辑商品时可在「定价与库存」切换为「多款式」并添加最多 20 款。每款分别保存售价、库存和照片。列表显示最低至最高售价、款式数和库存总和。桌面点击商品、售价或库存表头切换升降序，窄屏可使用「排序」。价格区间匹配任意一款的实际售价；仅部分款式缺货的商品仍按有货处理。

### C 端店铺

顾客可匿名打开 [青屿文具](http://127.0.0.1:8819/live.html#shop/a) 或 [山岚杂货](http://127.0.0.1:8819/live.html#shop/b)。店铺页支持搜索和「仅看有货」，从详情返回时恢复浏览位置。多款商品在目录显示价格区间，详情可切换款式并查看对应图片、售价和库存状态，也可复制商品链接。

联调请求位于 `frontend/src/design-p0/live-api.ts`。商家写操作携带 CSRF 令牌，修改现有商品时按版本校验。后端从登录会话确定店铺。勾选批量操作作用于当前页，缺货下架作用于本店全店已上架且库存为 0 的商品。批量接口每次接受最多 50 件，前端按确认时的商品和版本拆分提交。

## 在 Windows 上运行

双击项目根目录的 [start-mall.cmd](start-mall.cmd)。脚本会复用或启动本地 MySQL 和后端，按需构建最新启动包，然后打开 [商品管理联调版](http://127.0.0.1:8819/live.html)。商城配置和数据使用现有 `XingheCommerce` 目录。配置在其他位置时可设置 `XINGHE_CONFIG_DIR`。后端启动日志位于 `target/xinghe-live.log` 和 `target/xinghe-live-error.log`。

### Redis 共享登录会话

Windows 启动脚本启用 `redis-session` 配置，需要一个已经运行的 Redis 服务。默认连接 `127.0.0.1:6379`，本机也可以使用在该端口运行的 Memurai。其他地址或认证信息可以通过 `SPRING_DATA_REDIS_HOST`、`SPRING_DATA_REDIS_PORT`、`SPRING_DATA_REDIS_USERNAME` 和 `SPRING_DATA_REDIS_PASSWORD` 配置。启动脚本会通过顾客会话接口验证会话能否写入。

多个后端实例使用同一个 Redis、数据库编号和 `spring.session.data.redis.namespace`，以及同一份商城 MySQL 数据。浏览器通过同一站点访问这些实例时，各实例都能用 `SESSION` Cookie 读取登录状态。会话默认闲置 30 分钟过期，A、B、C 三端各自保存认证状态。首次从 Tomcat 本地会话切换时，需要重新登录一次。

手动启动时，可以在 JAR 命令后加 `--spring.profiles.active=redis-session`。要在本机演示多实例，可在两个窗口使用相同配置启动同一个包，为其中一个指定 `--server.port=8821`，通过同一主机名访问两个端口。未启用此配置的手动运行和普通测试使用 Tomcat 本地会话。

### C 端商品查询缓存

`redis-session` 配置也启用公开商品列表和详情缓存。商品数据缓存 30 秒，单条 JSON 超过 1 MiB 时直接使用 MySQL 查询结果。每次仍检查店铺是否营业，展示的店名也来自 MySQL。商品新增、编辑、上下架、下单扣库存、取消回补库存和店铺启停会在数据库写入成功后让本店的缓存失效。访问其他店铺的缓存不受影响。

Redis 缓存不可读写时，商品查询可回 MySQL。旧缓存最多保留到有效期结束。不同 MySQL 环境共用同一 Redis 库时，应设置不同的 `XINGHE_CATALOG_REDIS_NAMESPACE`。结算仍使用 MySQL 的当前价格和库存校验。

### 手动启动

需要 JDK 21、Node.js 22.12 或更高版本和 MySQL 8.4。在项目根目录打开 PowerShell。

这台电脑上的商城数据库是 `127.0.0.1:3307/xinghe_mall`。如果 3307 未监听，先启动商城的 MySQL 实例。

```powershell
$mysqlSettings = Join-Path $env:LOCALAPPDATA 'XingheCommerce/mysql.ini'
Start-Process -FilePath 'C:/Program Files/MySQL/MySQL Server 8.4/bin/mysqld.exe' `
    -ArgumentList ('--defaults-file="{0}"' -f $mysqlSettings) -WindowStyle Hidden
```

后端自动读取 `%LOCALAPPDATA%/XingheCommerce/mysql.properties` 里的本机连接配置。换一台电脑时，先在 MySQL 创建数据库 `xinghe_mall` 及拥有该库建表和商品读写权限的应用账号，再设置 `XINGHE_DB_HOST`、`XINGHE_DB_PORT`、`XINGHE_DB_NAME`、`XINGHE_DB_USER` 和 `XINGHE_DB_PASSWORD`。后端启动时执行 `schema.sql` 建表。

```powershell
npm.cmd --prefix frontend ci
npm.cmd --prefix frontend run build
.\mvnw.cmd spring-boot:run
```

打开[平台管理](http://127.0.0.1:8818/platform.html)或[商家商品管理](http://127.0.0.1:8818/live.html)。Vue 构建产物由 Spring Boot 同源提供，店铺、账号、审计和商品数据持久化在 MySQL。原 H2 数据文件保留在 `data/commerceai.mv.db`，供迁移后核对。

已有打包产物时，在项目根目录运行 `java -jar target/commerceai-0.1.0-SNAPSHOT.jar` 可直接启动。

## Java 测试

在项目根目录运行 `.\mvnw.cmd test` 可检查商品服务、表单校验和商家接口的权限。这组测试无需启动 MySQL。

数据库集成测试使用独立的 `xinghe_mall_test` 库，覆盖三端开通链路、首登改密、停用和恢复、旧会话失效、事务回滚，以及现有商品分页和批量操作。测试方法结束后会回滚业务数据。这台电脑已建好测试库，启动商城的 MySQL 实例后，在 PowerShell 里运行：

```powershell
$testSettings = Join-Path $env:LOCALAPPDATA 'XingheCommerce/mysql-test.properties'
$env:XINGHE_TEST_DB_PASSWORD = (Get-Content -LiteralPath $testSettings -Raw).Trim().Split('=', 2)[1]
try {
    .\mvnw.cmd test
} finally {
    $env:XINGHE_TEST_DB_PASSWORD = $null
}
```

换一台电脑时，创建 `xinghe_mall_test` 和只在该库有建表、读写权限的 `xinghe_test` 账号，然后设置 `XINGHE_TEST_DB_PASSWORD`。测试默认连接本机 3307 端口，可以用 `XINGHE_TEST_DB_PORT` 指定其他端口。

## 芋道的新增商品

1. 管理后台的 `submitForm` 校验各个子表单，复制表单数据，把 SKU 的价格从元转换成分，然后调用 `createSpu` 发起 POST 请求。[表单](https://github.com/yudaocode/yudao-ui-admin-vue3/blob/master/src/views/mall/product/spu/form/index.vue#L145) · [前端 API](https://github.com/yudaocode/yudao-ui-admin-vue3/blob/master/src/api/mall/product/spu.ts#L68)
2. `ProductSpuController` 把 JSON 绑定到 `ProductSpuSaveReqVO` 并做参数校验。接口受 `product:spu:create` 权限保护，调用 Service 后返回商品编号。[Controller](https://github.com/YunaiV/ruoyi-vue-pro/blob/master-jdk17/yudao-module-mall/yudao-module-product/src/main/java/cn/iocoder/yudao/module/product/controller/admin/spu/ProductSpuController.java#L42)
3. `ProductSpuServiceImpl` 检查分类、品牌和 SKU，以规格最低价和总库存生成商品摘要。状态为空时默认上架。它在同一个事务中先写 `product_spu`，再用生成的商品编号批量写 `product_sku`。后续上下架走单独的状态接口。[商品 Service](https://github.com/YunaiV/ruoyi-vue-pro/blob/master-jdk17/yudao-module-mall/yudao-module-product/src/main/java/cn/iocoder/yudao/module/product/service/spu/ProductSpuServiceImpl.java#L51) · [规格 Service](https://github.com/YunaiV/ruoyi-vue-pro/blob/master-jdk17/yudao-module-mall/yudao-module-product/src/main/java/cn/iocoder/yudao/module/product/service/sku/ProductSkuServiceImpl.java#L134)

SPU 是商品本身，例如「无线鼠标」。SKU 是可以单独销售和计库存的一种规格，例如「黑色无线鼠标」。本练习每件商品只有一个规格，一行即可存下所需字段。

## 对照练习版的代码

| 打开这个文件 | 观察这个动作 |
| --- | --- |
| [ProductEditor.vue](frontend/src/design-p0/ProductEditor.vue) | 从表单取值，按「保存草稿」或「保存并上架」设置 `published` |
| [live-api.ts](frontend/src/design-p0/live-api.ts) | `saveProduct` 发出 `POST /api/merchant/products`，JSON 里包含名称、以元表示的售价、库存和上架状态 |
| [ProductController.java](src/main/java/com/commerceai/product/ProductController.java) | `@Valid` 校验请求，以登录用户决定商家归属 |
| [ProductService.java](src/main/java/com/commerceai/product/ProductService.java) | `create` 设定商品编号，用 `BigDecimal` 把元准确转换成分，再调用 Mapper |
| [ProductMapper.java](src/main/java/com/commerceai/product/ProductMapper.java) | `INSERT` 写入商品。店铺查询加上 `published = TRUE`，状态更新同时匹配商品编号和商家编号 |
| [schema.sql](src/main/resources/schema.sql) | 表定义包含商家归属、价格、库存、上架状态和字段约束 |

可以用「鼠标垫 / 39.90 元 / 20 件」试一次。先保存草稿，打开浏览器开发者工具的 **Network**，查看 POST 请求体和 `201 Created` 响应。请求里的 `price` 是 `"39.90"`，返回的 `priceCents` 是 `3990`。随后从商品列表点击「上架」，观察状态更新请求，再打开青屿文具和山岚杂货两个店铺，比较各自的展示结果。
