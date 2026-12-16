package io.github.mengxiangsama.support;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class SupportController {
    private static final Logger LOG = LoggerFactory.getLogger(SupportController.class);
    private final SupportAgent agent;

    SupportController(SupportAgent agent) {
        this.agent = agent;
    }

    @GetMapping("/info")
    SupportAgent.Info info() {
        return agent.info();
    }

    @PostMapping("/ask")
    ResponseEntity<?> ask(@RequestBody Question request) {
        var text = request.question();
        if (text == null || text.isBlank() || text.length() > 500) {
            return ResponseEntity.badRequest().body(Map.of("message", "请输入 1 至 500 个字符的问题。"));
        }
        try {
            return ResponseEntity.ok(agent.ask(text.strip()));
        } catch (RuntimeException failure) {
            // Do not forward provider payloads or customer text to the browser or logs.
            LOG.warn("Could not answer customer question ({})", failure.getClass().getSimpleName());
            return ResponseEntity.status(503).body(Map.of("message", "客服暂时无法回答，请稍后重试或联系人工客服。"));
        }
    }

    record Question(String question) {}
}
