# Peraon 制造管理平台

Vue 3 普通用户端和管理员端共用 Java 21 Spring Boot API。PostgreSQL 保存业务记录、文件元数据和知识索引，私有卷保存附件。第一版覆盖品质异常、生产数据导入、受控资料、指标看板和知识问答。

## 本地启动

安装并启动 Docker Desktop，或使用带 Compose V2 的 Docker Engine。将 `.env.example` 复制为 `.env`，修改数据库和管理员密码。首次启动需要能访问镜像仓库、Maven Central 和 npm registry。

```powershell
Copy-Item .env.example .env
# 编辑 .env 后执行
docker compose up -d --build
docker compose ps
```

- 普通用户端默认是 [http://localhost:8088/app](http://localhost:8088/app)。
- 管理员端默认是 [http://localhost:8088/admin](http://localhost:8088/admin)。使用 `.env` 中的管理员账号登录，并创建或授权业务用户。
- 同一浏览器的两个入口共享登录状态。初始系统管理员用于管理账号和授权。体验品质业务时，请在提示页点击「切换账号」，使用已分配品质业务角色的账号登录。
- 管理员初始密码仅在创建账号时使用。用管理员端修改已有用户密码。数据及附件分别保存在 Compose 命名卷。
- Compose 默认监听本机回环地址。公司内网发布时，由同机 HTTPS 反代提供入口，传递外部 Host 和协议，配置 `PLATFORM_SECURE_COOKIE=true`。数据库和 API 使用 Compose 内网。

## 使用流程

1. **配置角色**。管理员维护部门、用户、角色和字典。普通员工按本人与参与范围读单，主管可被授予本部门数据，跨部门品质处理需授予相应范围。角色和数据范围也约束附件、导出、看板和 AI。
2. **导入生产引用**。管理员端有可下载的 UTF-8 CSV 模板。选择来源系统和类型，先导入产品，再导入订单、生产工单和批次。相同来源、类型和外部标识再次导入会更新同一记录。可选关系列使用该来源的外部标识。导入结果列出错误行和原因。
3. **处理异常**。销售或现场人员填写基本资料、产品与数量和问题记录。每单最多 15 条问题，每条可多选分类。提交人可在接单前修改，或按品质要求补充原表单。指定品质人员接单生成编号，依次完成异常确认、责任划分、改善和归档复核。责任人提交证据后由品质验证效果。经授权发布的已结案案例可用于知识问答。
4. **发布资料**。资料管理员创建 SOP、检验标准或图纸条目，上传版本并发布。新版本发布后用户目录显示新版，已关联工单仍可追溯原版。资料默认按所属部门和全厂共享设置可见，跨部门查看资料可在角色中单独授权。下载和检索按当前权限执行。
5. **使用 AI**。桌面从左到右显示模块导航、会话、对话和来源与数据。窄屏通过导航、会话和来源按钮打开相应面板。会话记录在当前页面会话内保留，每条问题独立查询。看板与问答共用已鉴权的统计服务。文档问答检索当前生效资料与已发布案例。索引支持带文字层的 PDF、DOCX、UTF-8 TXT/MD/CSV。扫描件需要先生成文字层，图纸等其他格式可用于下载和工单引用。

## 模型配置

`AI_BASE_URL` 填可从 API 容器访问的 OpenAI 兼容地址（通常以 `/v1` 结尾），再填写对应的 `AI_CHAT_MODEL`、`AI_EMBEDDING_MODEL` 和需要的 `AI_API_KEY`。对话模型接收当前用户有权查询的指标和检索片段。配置向量模型后，新发布资料生成向量，可在管理员端重试旧索引。默认配置提供确定性指标说明和本地文字检索，并在页面标明来源模式。

## 验收

使用独立的验收环境，在 `.env` 设置 `PLATFORM_DEMO_ENABLED=true` 和临时 `PLATFORM_DEMO_PASSWORD`。首次启动后，`sales`、`production`、`quality`、`quality2`、`supervisor`、`document-admin` 可使用该演示密码。验收脚本会创建带唯一标识的测试工单与资料。

```powershell
node --env-file=.env scripts/verify-platform.mjs
```

默认脚本地址为 `http://localhost:8088`，可通过 `PLATFORM_URL` 覆盖。已配置对话模型时，可设置 `PLATFORM_EXPECT_AI_GENERATED=true` 检查生成路径。`scripts/mock-model.mjs` 是本地协议验收服务，使用 `fixture-chat` 和 `fixture-embed` 模型名。正式部署保持演示账号关闭。

V1 的批次能力为按编号关联查询。双向追溯需要实际投料、产出和发货数据。统计不良率需要同口径的检验数量，当前看板会提示缺少分母。
