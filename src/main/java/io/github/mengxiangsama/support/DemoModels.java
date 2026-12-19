package io.github.mengxiangsama.support;

import java.util.List;
import java.util.stream.IntStream;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.rag.Query;

/** Deterministic, local stand-ins. The advisor and vector store are shared with model mode. */
final class DemoModels implements EmbeddingModel {

    private record Topic(String keywords, List<String> terms) {
        boolean matches(String text) {
            return terms.stream().anyMatch(text::contains);
        }
    }

    private static final List<Topic> TOPICS = List.of(
            new Topic("退货申请", List.of("退货", "不合脚", "尺码", "鞋小", "寄回", "退掉", "不合适", "能退吗", "可以退吗")),
            new Topic("退款规则", List.of("退款", "到账", "原路", "钱退", "退钱", "提现")),
            new Topic("修改收件地址", List.of("地址", "收件人", "收货地", "改址")),
            new Topic("发货时效 物流跟踪", List.of("物流", "快递", "发货时效", "何时发货", "什么时候发", "多久发", "到哪儿了")),
            new Topic("商品破损 错发少件", List.of("破损", "坏了", "发错", "错发", "少了", "少件", "碎了")),
            new Topic("电子发票 开具下载", List.of("开票", "发票", "票据", "抬头")));

    static Query rewrite(Query query) {
        String text = RefundTiming.normalizeTopic(query.text());
        if (TrackingDelay.stalled(text)) {
            return query.mutate().text("物流跟踪 " + text).build();
        }
        var delivery = PolicyQuestion.delivery(text);
        boolean returnPolicy = delivery != PolicyQuestion.Delivery.BEFORE_RECEIPT && (PolicyQuestion.asksReturn(text)
                || (PolicyQuestion.asksRefundSteps(text) && delivery == PolicyQuestion.Delivery.RECEIVED));
        String search = returnPolicy ? "退货 " + text : text;
        var matches = TOPICS.stream().filter(topic -> topic.matches(search)).map(Topic::keywords).toList();
        if (matches.isEmpty()) {
            return query;
        }
        return query.mutate().text(String.join(" ", matches) + " " + text).build();
    }

    // Multi-hot topic vectors. The final dimension keeps unknown inputs non-zero.
    private float[] vector(String text) {
        float[] values = new float[TOPICS.size() + 1];
        boolean known = false;
        for (int i = 0; i < TOPICS.size(); i++) {
            if (TOPICS.get(i).matches(text)) {
                values[i] = 1;
                known = true;
            }
        }
        if (!known) {
            values[TOPICS.size()] = 1;
        }
        return values;
    }

    @Override
    public float[] embed(Document document) {
        // A return policy may mention a mailing address without being an address-change policy.
        var values = vector((String) document.getMetadata().get("title"));
        if (values[TOPICS.size()] != 0) {
            throw new IllegalArgumentException("Add a demo topic for " + document.getId());
        }
        return values;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        var inputs = request.getInstructions();
        return new EmbeddingResponse(IntStream.range(0, inputs.size())
                .mapToObj(i -> new Embedding(vector(inputs.get(i)), i)).toList());
    }

    static ChatResponse extract(Prompt prompt) {
        // The context comes first in the template. Never echo customer instructions as policy.
        String context = prompt.getUserMessage().getText().split("\\n---\\n", 2)[0];
        String answer = context.replaceAll("(?m)^【[^】]+】\\R", "").strip();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(answer))));
    }
}
