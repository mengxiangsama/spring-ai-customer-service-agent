package io.github.mengxiangsama.support;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Session-local demo knowledge. Only a published, exact question can return an answer. */
final class FaqLibrary {
    record Entry(String id, String question, String answer, boolean published) {}
    record Change(String action, String id, String question, String answer) {}

    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

    List<Entry> all() {
        return List.copyOf(entries.values());
    }

    Optional<Entry> find(String question) {
        return entries.values().stream()
                .filter(e -> e.published() && e.question().equals(question)).findFirst();
    }

    List<Entry> change(Change request) {
        switch (request.action() == null ? "" : request.action()) {
            case "DRAFT" -> {
                String question = checked(request.question(), 100);
                String answer = checked(request.answer(), 500);
                if (question.matches("(?is).*(DEMO-|订单号|订单状态|库存|有货|现货|物流进度|退款进度).*")) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "动态数据请使用只读查询");
                }
                if (entries.size() >= 20 || entries.values().stream().anyMatch(e -> e.question().equals(question))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "问题已存在或已达到 20 条上限");
                }
                var id = UUID.randomUUID().toString();
                entries.put(id, new Entry(id, question, answer, false));
            }
            case "PUBLISH" -> {
                var entry = require(request.id());
                entries.put(entry.id(), new Entry(entry.id(), entry.question(), entry.answer(), true));
            }
            case "REMOVE" -> entries.remove(require(request.id()).id());
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return all();
    }

    private Entry require(String id) {
        var entry = entries.get(id);
        if (entry == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "问答不存在，请刷新后重试");
        }
        return entry;
    }

    private static String checked(String text, int limit) {
        if (text == null || text.isBlank() || text.length() > limit || !Privacy.mask(text).equals(text.strip())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请检查问答长度并删除敏感信息");
        }
        return text.strip();
    }
}
