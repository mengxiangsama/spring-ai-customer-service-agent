package io.github.mengxiangsama.support;

import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;

/** Runs after retrieval, before the answer model. Empty retrieval never triggers generation. */
final class EvidenceAdvisor implements CallAdvisor {
    @Override
    public int getOrder() {
        return 200;
    }

    @Override
    public String getName() {
        return "EvidenceAdvisor";
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        if (!documents(request.context()).isEmpty()) {
            return chain.nextCall(request);
        }
        var answer = new Generation(new AssistantMessage(SupportAgent.HANDOFF));
        return ChatClientResponse.builder().context(request.context())
                .chatResponse(new ChatResponse(List.of(answer))).build();
    }

    static List<Document> documents(Map<String, Object> context) {
        Object value = context.get(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT);
        return value instanceof List<?> docs ? docs.stream().map(Document.class::cast).toList() : List.of();
    }
}
