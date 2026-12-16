# 知页 · Spring AI 电商客服 Agent

[![Verify](https://github.com/mengxiangsama/spring-ai-customer-service-agent/actions/workflows/verify.yml/badge.svg)](https://github.com/mengxiangsama/spring-ai-customer-service-agent/actions/workflows/verify.yml)

顾客说「鞋子不合脚，怎么退？」。客服需要找到尺码不合适的退货条件，告诉顾客从哪里申请，给出可以核对的依据。这是一个可在本机运行的中文客服示例，内置网页、REST API 和六份虚构店铺规则。

**边界**　当前提供单轮政策问答。它没有接入订单系统，无法查单、退款、改址或创建人工工单。涉及真实订单请使用商家正式服务渠道。

## 先试一次

准备 JDK 21 和 Maven 3.9。首次构建需要联网下载依赖，无需数据库、模型账户或前端构建工具。

```bash
git clone https://github.com/mengxiangsama/spring-ai-customer-service-agent.git
cd spring-ai-customer-service-agent
mvn verify
java -jar target/spring-ai-customer-service-agent-0.1.0-SNAPSHOT.jar
```

打开 [本地客服页面](http://127.0.0.1:8080/)，点一个示例问题。在回答下方展开「查看检索详情」，可以核对检索词、相似度、文件名和原文。

| 试着问 | 离线演示的预期结果 | 依据 |
| --- | --- | --- |
| 鞋子不合脚，怎么退？ | 说明签收后 7 天内的申请路径和商品要求 | [退货](src/main/resources/knowledge/returns.md) |
| 钱退到哪了，多久能到？ | 区分余额和银行卡到账时间 | [退款](src/main/resources/knowledge/refund.md) |
| 还没发货，能换个收件地址吗？ | 给出修改入口和发货后的处理方式 | [改址](src/main/resources/knowledge/address.md) |
| 物流没更新怎么办？ | 提供物流查询入口和人工核查条件 | [物流](src/main/resources/knowledge/shipping.md) |
| 收到的杯子碎了 | 说明需要保留的材料 | [破损](src/main/resources/knowledge/damage.md) |
| 发票在哪下载？ | 说明开具和下载入口 | [发票](src/main/resources/knowledge/invoice.md) |
| 能帮我订酒店吗？ | 找不到店铺规则，建议联系人工客服 | 无命中，跳过生成 |

## 模型模式与离线演示

两种模式共用 Spring AI 2.1.0、Spring Boot 4.2.0、同一条 Advisor 链和内存向量库。页面顶部标明当前模式。

| 环节 | 默认 `demo` | `openai` |
| --- | --- | --- |
| 改写 | 根据本地词表补充主题词 | `RewriteQueryTransformer` 调用聊天模型改写 |
| 向量 | 标题和问题映射到本地主题向量 | `OpenAiEmbeddingModel` 编码文档和检索词 |
| 回答 | 摘录命中规则的正文 | 聊天模型根据原问题和证据生成回答 |
| 无结果 | 提示联系人工 | 同样直接返回，不再调用回答模型 |

要验证真实 AI 改写，请通过终端或运行环境安全注入 `OPENAI_API_KEY`，再启动模型模式。下面的 Bash 示例采用隐藏输入，避免密钥进入命令历史。

```bash
read -rs -p "OpenAI API key: " OPENAI_API_KEY
echo
export OPENAI_API_KEY
SUPPORT_MODE=openai java -jar target/spring-ai-customer-service-agent-0.1.0-SNAPSHOT.jar
unset OPENAI_API_KEY
```

模型模式在启动时向配置的服务发送知识文档以生成向量，提问时发送问题、改写结果和命中资料，可能产生费用。只使用可信服务和可外发的数据。不要提交密钥、客户信息、订单记录或私有文档。默认仅监听本机，未包含生产环境需要的鉴权和限流。

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| `SUPPORT_MODE` | `demo` | 选用 `openai` 时需要密钥 |
| `OPENAI_BASE_URL` | `https://api.openai.com/v1` | 需同时支持聊天补全与嵌入接口，包含版本路径 |
| `CHAT_MODEL` | `gpt-4o-mini` | 自动改写和生成回答 |
| `EMBEDDING_MODEL` | `text-embedding-3-small` | 索引和查询使用同一个模型 |
| `RAG_TOP_K` | `3` | 最多返回 1 到 20 个片段 |
| `RAG_THRESHOLD` | `0.45` | 最低相似度，取值大于 0 且不超过 1 |
| `PORT` | `8080` | 本机服务端口 |

## 一次问题如何处理

```mermaid
flowchart LR
    A[顾客原话] --> B[改写检索问题]
    B --> C[向量检索]
    C --> D{有相关资料吗}
    D -->|无| E[建议联系人工]
    D -->|有| F[根据证据回答]
    A --> F
    F --> G[回答与来源]
```

1. [模型配置](src/main/java/io/github/mengxiangsama/support/ModelConfiguration.java) 为改写单独创建一个无检索 Advisor 的 ChatClient，避免递归检索。要求保留否定词、时间和发货状态。
2. [SupportAgent](src/main/java/io/github/mengxiangsama/support/SupportAgent.java) 用 `RetrievalAugmentationAdvisor` 串起改写、`VectorStoreDocumentRetriever` 和 `ContextualQueryAugmenter`。改写只用于检索，生成时依旧看到顾客原话。
3. [EvidenceAdvisor](src/main/java/io/github/mengxiangsama/support/EvidenceAdvisor.java) 在检索之后检查文档。无命中时直接返回固定提示。来源取自本次检索上下文，文件名和分数由程序提供。
4. [KnowledgeBase](src/main/java/io/github/mengxiangsama/support/KnowledgeBase.java) 启动时从 Markdown 重建 `SimpleVectorStore`。每份短文为一个片段，首行写一级标题，其余为正文。新增主题时同步扩展 [离线词表](src/main/java/io/github/mengxiangsama/support/DemoModels.java) 和测试。

相似度表示向量间的接近程度，不能当作回答正确率。演示词表只覆盖有限表达。更换模型或文档后应针对命中、误命中和无依据问题重新测试阈值。

## 调用 API

```bash
curl http://127.0.0.1:8080/api/info

curl http://127.0.0.1:8080/api/ask \
  -H 'Content-Type: application/json' \
  -d '{"question":"钱退到哪了，多久能到？"}'
```

`GET /api/info` 返回运行模式和文档数。单轮 `POST /api/ask` 接收 1 至 500 个字符，返回 `mode`、`question`、`rewrittenQuery`、`answer` 和 `sources`。每条来源包含 `title`、`source`、`score`、`excerpt`。无命中时返回空数组。无效问题返回 HTTP 400，模型或检索服务异常返回 HTTP 503。

## 验证与参考

运行 `mvn clean verify`。测试包含六类政策、退款与退货区分、多主题、并发隔离、空检索和输入校验。[本地模拟接口测试](src/test/java/io/github/mengxiangsama/support/OpenAiIntegrationTest.java) 验证模型请求顺序、改写文本进入向量检索、原问题与命中条款进入生成请求，以及无命中跳过生成。测试不向外部模型发送请求，真实模型的质量需要另行评估。

可对照 Spring AI 官方文档阅读 [ChatClient](https://docs.spring.io/spring-ai/reference/api/chatclient.html)、[Advisor 执行顺序](https://docs.spring.io/spring-ai/reference/api/advisors.html) 和 [模块化 RAG](https://docs.spring.io/spring-ai/reference/api/retrieval-augmented-generation.html)。
