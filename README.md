# 知页 · Spring AI 电商客服 Agent

[![Verify](https://github.com/mengxiangsama/spring-ai-customer-service-agent/actions/workflows/verify.yml/badge.svg)](https://github.com/mengxiangsama/spring-ai-customer-service-agent/actions/workflows/verify.yml)

先问「鞋子不合脚，怎么退？」，再问「那第八天呢？」。客服会把第二句补全为签收第八天能否申请退货，核对已知时限并提醒核实例外。若问「退货运费谁承担？」，它会指出资料缺口，避免把一般退货流程当成运费规则。

这个项目用 Java 21、Spring Boot 4.2.0 和 Spring AI 2.1.0 实现顾客聊天页、模拟坐席工作台和 REST API。所有商品、订单、库存和政策均为虚构示例。没有接入商家平台，也不会执行退款、改址、取消订单或向真实客户发送消息。

## 本地运行

准备 JDK 21 和 Maven 3.9。首次构建需要联网下载依赖。默认模式无需密钥、数据库或前端构建工具。

```bash
git clone https://github.com/mengxiangsama/spring-ai-customer-service-agent.git
cd spring-ai-customer-service-agent
mvn clean verify
java -jar target/spring-ai-customer-service-agent-0.1.0-SNAPSHOT.jar
```

在同一浏览器分别打开 [顾客端](http://127.0.0.1:8080/) 和 [坐席工作台](http://127.0.0.1:8080/desk.html)。两个页面通过本地会话同步。不同浏览器会话各自独立。

| 在顾客端试一下 | 应当看到什么 |
| --- | --- |
| 鞋子不合脚，怎么退？ → 那第八天呢？ | 先说明 7 天申请要求，再说明超出列明时间，需核实例外 |
| 怎么退款？ → 已经收到了 | 先询问订单状态，再给出收货后申请退货退款的步骤 |
| 怎么退款？ → 已发货但未签收 | 保留未签收条件。现有规则缺少签收前退款步骤，提示人工核实，避免引导顾客寄回未收到的商品 |
| 我还没收到退款 | 解释到账时效和查询进度的入口，不断言该笔退款已完成 |
| 银行卡退货退款多久到账？ → 已经四天了 → 是工作日 | 先确认四天按自然日还是工作日计算。补充单位后保留银行卡和四天，引用退款进度入口及超过 3 个工作日仍未到账时的核查办法 |
| 怎么退货，退款多久到账？ → 那第八天呢？ | 上一轮同时问了两件事，先确认第八天指退货期限还是退款等待时间 |
| 退货运费谁承担？ → 鞋子不合脚 | 检索时保留退货原因和运费问题。示例规则未说明谁承担费用，提示联系人工确认，不再重复询问原因 |
| 鞋子不合脚怎么退？ → 那运费呢？ | 先说明退货步骤，再单独核对不合脚退货的运费依据 |
| 退货运费谁承担？ → 那第八天呢？ | 先请顾客说明想问的事项，避免直接套用七天退货期限 |
| 推荐一双适合慢跑的鞋 | 展示匹配的商品卡片。点击「选中并追问」后再问「42 码有现货吗？」 |
| 云步轻跑鞋有 42 码吗？定制款能退吗？ | 分别核对规格和当前生效的定制退货规则。是否有现货由库存工具单独判断 |
| 我的快递一直没动 → 刚好 48 小时 → 现在 49 小时了 | 先给出查看物流的入口。刚好 48 小时还没超过示例规则的时限，49 小时则建议联系人工客服核查 |
| 为什么物流没更新？ → 第三天了 | 显示规则中的核查条件，不把「第三天」算成已过去 72 小时 |
| 查一下 DEMO-1001 的物流 | 展示运输状态。后续可以接着问「那退款呢？」 |
| 查一下 DEMO-1001 的物流 → 已经 49 小时了 → 是物流一直没更新 → 那退款呢？ | 先确认 49 小时指什么。确认后显示运输中，引用物流规则建议联系人工核查。再查同一笔演示订单，显示未申请退款 |
| 查物流 DEMO-1001 24小时没更新 | 识别出 24 小时，提示尚未超过 48 小时。单号末尾的数字不参与计时 |
| DEMO-1001 和 DEMO-1002 的物流 | 请顾客只提供一个演示单号。此后不能用「那退款呢？」查回之前的订单 |
| DEMO-1002 退款进度 | 显示审核中。另可用 DEMO-1003 验证归属不符、DEMO-1004 验证查询超时 |
| 不转人工，帮我查一下 DEMO-1001 的物流 | 机器人查询模拟订单，显示运输中，不创建工单 |
| 我要转人工 | 生成本地模拟工单，等待坐席接入，停止自动答复 |

### 用两个标签页试一次人工接管

1. 顾客点击「转人工」，等待期间再发「请转人工，还有一个包裹破损了」。在另一页的坐席工作台确认能看到这条留言，再点击「接入顾客」。
2. 顾客补充「我已联系人工，请核实外包装破损」。两条留言应按发送顺序出现在同一张工单里，机器人保持静默。坐席可搜索店铺规则，展开条款，点击「插入回复」，编辑后发送。
3. 坐席结束服务，顾客重置会话后可继续使用机器人。工作台显示已回答数、依据不足数、接入工单比例和平均处理耗时。
4. 试用「问答维护」。录入「有礼盒包装吗？」和一条虚构规则，保存为草稿。审核发布后，以完全相同的问题在未选择商品的顾客端提问。移除后不再命中。每个浏览器会话最多 20 条。

文字转接使用有限的中文规则。「退货需要人工审核吗？」不会开单。同一条消息里改口时，以最后识别出的明确请求或取消为准，例如「转人工，算了，不用转人工了」。也可以直接点击「转人工」。

演示坐席与顾客共用浏览器会话。审核操作用于演示流程，没有独立的客服和审核员身份。重置对话会清空聊天与工单，保留本会话问答和统计。服务重启或会话过期会丢失这些临时数据。

## 检索与工具调用

```mermaid
flowchart TD
    A[顾客消息] --> B[常见敏感信息遮盖与消息去重]
    B --> C{需要人工或已接管}
    C -->|是| D[模拟人工工单]
    C -->|否| E[会话内顺序处理]
    E --> F[已审核问答精确匹配]
    E --> G[商品与订单查询]
    E --> H[政策问答]
    G --> I[商品向量检索或只读工具]
    H --> J[补全追问与改写检索词]
    J --> K[向量召回和条款筛选]
    K --> L{条款足以回答吗}
    L -->|是| M[结合原问题和条款回答]
    L -->|否| N[追问或建议人工确认]
```

- [政策问答](src/main/java/io/github/mengxiangsama/support/SupportAgent.java) 使用 `RetrievalAugmentationAdvisor`、`VectorStoreDocumentRetriever` 和 `ContextualQueryAugmenter`。改写用于检索，原问题保留给回答模型。如果改写丢失已识别的未收货条件、运费问题或退货原因，检索会改用补全后的问题。只有通过[事实检查](src/main/java/io/github/mengxiangsama/support/PolicyEvidence.java)的条款才能作为回答依据。签收后的退货条款不能证明签收前的退款流程。
- [退货运费](src/main/java/io/github/mengxiangsama/support/ReturnPostage.java) 支持用简短原因接着问运费。补充「商品破损」会沿用运费问题，改问「商品破损怎么办」则切换到破损售后。仅识别有限的中文表达，要求条款明确说明谁承担费用，且已识别的适用条件相符。仅说明先行垫付或发货运费的条款不足以判断退货费用归属。
- [物流未更新](src/main/java/io/github/mengxiangsama/support/TrackingDelay.java) 只在上一轮明确提到轨迹停滞时补全简短的时长追问。改写改变未更新状态、时长或比较词时，改用补全后的问题检索。核查时限来自[物流规则](src/main/resources/knowledge/shipping.md)中的轨迹条款，付款后的发货时限不能用来判断轨迹异常。时长由顾客提供，系统不会据此断言包裹位置或是否丢件。
- [退款到账追问](src/main/java/io/github/mengxiangsama/support/RefundTiming.java) 识别部分中文时长表达。检索改写改变了已识别的支付方式、时长、单位或未到账条件时，改用补全后的问题。顾客明确说的是自然日时，客服会追问退款成功后经过了几个工作日。核查建议取自[示例退款规则](src/main/resources/knowledge/refund.md)，不会根据等待天数推断某笔退款已成功或已逾期。
- [商品资料和版本化规则](src/main/resources/catalog/) 与[通用售后文档](src/main/resources/knowledge/) 分开索引。商品推荐按店铺、商品和规格筛选。定制条款按店铺、品类和生效时间选择。内存向量库在启动时重建。
- [订单与库存](src/main/java/io/github/mengxiangsama/support/CommerceTools.java) 使用 Spring AI `@Tool`、`ToolCallback` 和 `ToolContext`。由服务端按意图选择并调用工具。演示身份固定为虚构的 demo 店铺顾客，工具检查订单归属，只返回查询字段。
- 物流追问只沿用当前会话中已核验的单号，每次查询都会重新核验归属。单号有歧义、归属不符或查询超时后会清除订单上下文。运输中的包裹遇到轨迹停滞时，服务端只用停滞描述和顾客提供的时长构造检索问题，例如「物流轨迹49小时未更新，怎么办？」。单号、订单状态和备注留在本地，知识库引用只用于说明核查规则。
- [会话与排队](src/main/java/io/github/mengxiangsama/support/Conversation.java) 保存最近 40 条消息，每个会话最多排队 8 条，保留最近 64 个消息回执。处理时再次检查接管状态，丢弃迟到的机器人回答。队列和去重记录只在当前进程有效。追问支持部分退货期限、订单状态、指定商品和演示订单的上下文。
- [图片咨询](src/main/java/io/github/mengxiangsama/support/PhotoSupport.java) 接受 JPEG 或 PNG，最大 2 MiB、1200 万像素。模型模式会重新编码图片，尝试判断商品是否明显破损，只有固定分类结果进入后续检索。识图不可用时引导补充文字。会话历史不保存图片内容。

## 选择模式

| 环节 | 默认 `demo` | `openai` |
| --- | --- | --- |
| 改写 | 本地词表补充主题 | `RewriteQueryTransformer` 调用聊天模型 |
| 向量 | 主题向量和商品特征 | `OpenAiEmbeddingModel` |
| 政策回答 | 摘录证据或给出固定提示 | 依据充分时由聊天模型生成回答 |
| 图片 | 提示补充文字 | 需要支持图片的聊天模型 |
| 订单与坐席 | 本地模拟 | 仍为本地模拟 |

要验证真实 AI 改写，请通过终端或运行环境安全注入 `OPENAI_API_KEY`，再启动模型模式。下面的 Bash 示例采用隐藏输入，避免密钥进入命令历史。

```bash
read -rs -p "OpenAI API key: " OPENAI_API_KEY
echo
export OPENAI_API_KEY
SUPPORT_MODE=openai java -jar target/spring-ai-customer-service-agent-0.1.0-SNAPSHOT.jar
unset OPENAI_API_KEY
```

模型模式在启动时向配置的服务发送知识文档以生成向量，提问时发送问题、改写结果、命中资料和主动上传的图片，可能产生费用。只使用可信服务和可外发的数据。不要提交密钥、客户信息、订单记录或私有文档。默认仅监听本机，未包含生产环境需要的鉴权和限流。

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| `SUPPORT_MODE` | `demo` | 选用 `openai` 时需要密钥 |
| `OPENAI_BASE_URL` | `https://api.openai.com/v1` | 需同时支持聊天补全与嵌入接口，包含版本路径 |
| `CHAT_MODEL` | `gpt-4o-mini` | 自动改写和生成回答 |
| `EMBEDDING_MODEL` | `text-embedding-3-small` | 索引和查询使用同一个模型 |
| `RAG_TOP_K` | `3` | 最多返回 1 到 20 个片段 |
| `RAG_THRESHOLD` | `0.45` | 最低相似度，取值大于 0 且不超过 1 |
| `PORT` | `8080` | 本机服务端口 |

文本脱敏仅覆盖部分常见手机号、订单号、邮箱、地址等格式。**图片像素不会自动打码**。请提前遮挡个人资料，不要使用真实订单或客户截图。接入真实商家前还需实现可信身份、角色权限、持久存储、数据保留策略及业务接口。

## API 与验证

```bash
curl http://127.0.0.1:8080/api/info

curl http://127.0.0.1:8080/api/ask \
  -H 'Content-Type: application/json' \
  -d '{"question":"退货运费谁承担？","messageId":"example-1"}'
```

多轮 API 调用需复用同一浏览器会话或 HTTP 客户端的 cookie。每条新消息分配新的 `messageId`。网络失败重试时保持原 ID 和请求内容。当前会话最多保留 64 条消息回执。在此范围内，重复使用同一 ID 提交不同内容会返回 HTTP 409。

转接后重试已记录的消息，接口返回当前的等待接入（`HANDOFF_REQUESTED`）、人工服务（`HUMAN`）或已结束（`CLOSED`）状态，不重复追加留言，也不再返回之前的机器人答案。

| 接口 | 说明 |
| --- | --- |
| `GET /api/info` | 运行模式和通用政策文档数 |
| `POST /api/ask` | 提交 `question`（最多 500 字），可附 `messageId`、`productId` 和 `image`（图片数据 URL） |
| `GET /api/session` | 当前状态、工单、聊天记录、版本号 |
| `POST /api/session/reset` | 提交空 JSON 对象，开始新对话 |
| `GET /api/desk` | 当前会话、店铺规则、临时问答、服务统计 |
| `POST /api/desk/action` | 使用 `ticketId` 和 `action` 接入、回复或结束，分别为 `ACCEPT`、`REPLY`、`CLOSE`，回复附带 `text` |
| `POST /api/desk/faq` | `DRAFT` 提交 `question` 和 `answer`，`PUBLISH` 或 `REMOVE` 指定条目 `id` |

回答包含 `status`、`answer`、`rewrittenQuery`、`sources`、`products` 等字段。回答状态区分已回答、需澄清、依据不足、等待接管、人工服务和已结束。相似度表示向量接近程度，不能理解为回答正确率。

执行 `mvn clean verify` 运行全部测试。单独执行 `mvn -Dtest=RagEvaluationTest test` 可检查[固定问题集](src/test/resources/rag-evaluation.json)的回答、证据、拒答和追问。各项统计只描述样例表现。模型请求、向量化和图片分类由本地模拟接口验证，真实模型质量需单独评估。
