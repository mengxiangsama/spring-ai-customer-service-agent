package io.github.mengxiangsama.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class SupportController {
    private static final Logger LOG = LoggerFactory.getLogger(SupportController.class);

    private final SupportAgent.Info info;
    private final Conversation conversation;
    private final List<Rule> rules;

    SupportController(SupportAgent agent, Conversation conversation,
                      @Value("classpath*:knowledge/*.md") Resource[] documents) throws IOException {
        this.info = agent.info();
        this.conversation = conversation;
        var entries = new ArrayList<Rule>();
        for (var document : documents) {
            var content = document.getContentAsString(StandardCharsets.UTF_8).strip().split("\\R", 2);
            entries.add(new Rule(content[0].substring(2).strip(), document.getFilename(), content[1].strip()));
        }
        rules = entries.stream().sorted(Comparator.comparing(Rule::source)).toList();
    }

    @GetMapping("/info")
    SupportAgent.Info info() {
        return info;
    }

    @GetMapping("/session")
    Conversation.Snapshot session() {
        return conversation.snapshot();
    }

    @PostMapping(value = "/session/reset", consumes = "application/json")
    Conversation.Snapshot reset() {
        return conversation.reset();
    }

    @GetMapping("/desk")
    Desk desk() {
        return new Desk(session(), rules, conversation.stats(), conversation.faqs());
    }

    @PostMapping("/desk/faq")
    List<FaqLibrary.Entry> edit(@RequestBody FaqLibrary.Change change) {
        return conversation.edit(change);
    }

    @PostMapping("/desk/action")
    Conversation.Snapshot act(@RequestBody Conversation.Action action) {
        return conversation.action(action);
    }

    @PostMapping("/ask")
    ResponseEntity<?> ask(@RequestBody Conversation.Ask request) {
        try {
            return ResponseEntity.ok(conversation.submit(request).join());
        } catch (CompletionException failure) {
            Throwable reason = failure.getCause();
            if (reason instanceof ResponseStatusException status) {
                throw status;
            }
            // Model responses and request content must stay out of the logs.
            LOG.warn("Failed to answer customer question ({})", reason.getClass().getSimpleName());
            return ResponseEntity.status(503).body(Map.of("message", "客服暂时无法回答，请稍后重试或联系人工客服。"));
        }
    }

    record Rule(String title, String source, String excerpt) {}
    record Desk(Conversation.Snapshot session, List<Rule> documents, Conversation.Statistics stats,
                List<FaqLibrary.Entry> faqs) {}
}
