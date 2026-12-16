package io.github.mengxiangsama.support;

import java.util.List;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

/** Only vetted evidence reaches the answer model. Clarifications and policy boundaries are deterministic. */
final class EvidenceAdvisor implements CallAdvisor {
    static final String EVIDENCE = "support.evidence";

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
        var evidence = (PolicyEvidence) request.context().get(EVIDENCE);
        if (evidence.reply() == null) {
            return chain.nextCall(request);
        }
        var answer = new Generation(new AssistantMessage(evidence.reply()));
        return ChatClientResponse.builder().context(request.context())
                .chatResponse(new ChatResponse(List.of(answer))).build();
    }
}
