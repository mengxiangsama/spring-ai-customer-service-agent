package io.github.mengxiangsama.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.SessionScope;
import org.springframework.web.server.ResponseStatusException;

import static io.github.mengxiangsama.support.AnswerRouter.Reply;

/** A bounded serial mailbox for one browser. Model calls run outside the state lock. */
@Component
@SessionScope
class Conversation {
    enum State { BOT, WAITING, HUMAN, CLOSED }
    record Message(String role, String text, boolean hasImage, Reply detail) {}
    record Snapshot(State state, String ticketId, List<Message> messages, long version) {}
    record Statistics(int questions, int answered, int insufficient, int handoffs, int accepted, long avgMillis) {}
    record Ask(String question, String messageId, String productId, String image) {}
    record Action(String action, String text, String ticketId) {}
    private record Receipt(String fingerprint, CompletableFuture<Reply> future) {}
    private record Pending(String id, String question, String product, String photo, Receipt receipt) {}

    private static final int MAX_PENDING = 8;
    private static final Pattern CLAUSE = Pattern.compile("[，,。！？!?；;\\r\\n]+");
    private static final Pattern CANCEL_HANDOFF = Pattern.compile(
            "(?:不要|不用|不想|不需要|别|无需|取消|不转).{0,6}(?:人工|真人)|^(?:算了|不用了|先?别转了|取消转接)$");
    private static final Pattern NEED_QUESTION = Pattern.compile("(?:请问)?我?需要.*吗");
    private static final Pattern REQUEST_HUMAN = Pattern.compile(
            "(?:你好|您好|那就|还是|现在|马上|请问)?"
            + "(?:能不能|可不可以|能否|可以|能|我想要?|我要|我需要|我希望|需要|想要?)?"
            + "(?:麻烦[你您]?|请[你您]?)?(?:给我|帮我|为我)?"
            + "(?:转接?(?:到|给)?|接通|联系|换|找|叫|接入)?(?:一个|一位|个|位|一下|下)?"
            + "(?:人工|真人)(?:客服|服务|坐席|专员)?"
            + "(?:(?:帮我|来)?(?:处理|帮忙|解决|协助|接入|咨询|投诉)(?:一下|下)?(?:退款|退货|售后)?)?"
            + "(?:可以吗|行吗|好吗|吧|吗|呢|谢谢)?");

    private final AnswerRouter router;
    private final FaqLibrary library = new FaqLibrary();
    private final ArrayDeque<Pending> queue = new ArrayDeque<>();
    private final LinkedHashMap<String, Receipt> receipts = new LinkedHashMap<>();
    private final List<Message> messages = new ArrayList<>();

    private State state = State.BOT;
    private Pending active;
    private String ticketId;
    private AnswerRouter.Context previous = AnswerRouter.Context.EMPTY;
    private String lastProduct = "";
    private long version;
    private int misses;
    private int questions, answered, insufficient, handoffs, accepted;
    private long elapsedMillis;

    Conversation(AnswerRouter router) {
        this.router = router;
    }

    synchronized List<FaqLibrary.Entry> faqs() {
        return library.all();
    }

    synchronized List<FaqLibrary.Entry> edit(FaqLibrary.Change change) {
        return library.change(change);
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(state, ticketId, List.copyOf(messages), version);
    }

    synchronized Statistics stats() {
        return new Statistics(questions, answered, insufficient, handoffs, accepted, questions == 0 ? 0 : elapsedMillis / questions);
    }

    synchronized CompletableFuture<Reply> submit(Ask ask) {
        String text = ask.question() == null ? "" : ask.question();
        String image = ask.image() == null || ask.image().isBlank() ? null : ask.image();
        String product = ask.productId() == null ? "" : ask.productId();
        String id = ask.messageId() == null ? UUID.randomUUID().toString() : ask.messageId();
        if ((text.isBlank() && image == null) || text.length() > 500
                || !id.matches("[a-zA-Z0-9_-]{1,80}") || !product.matches("[a-zA-Z0-9_-]{0,60}")
                || (image != null && image.length() > 2_796_240)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请检查输入内容");
        }
        String question = Privacy.mask(text);
        String fingerprint = fingerprint(question, product, image);
        var saved = receipts.get(id);
        if (saved != null) {
            if (!saved.fingerprint().equals(fingerprint)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "同一消息编号不能用于不同内容");
            }
            return state == State.BOT ? saved.future() : CompletableFuture.completedFuture(stateNotice(question));
        }

        boolean handoff = state == State.BOT && requestsHandoff(question);
        if (!handoff && state == State.BOT && queue.size() >= MAX_PENDING) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        }
        var receipt = new Receipt(fingerprint, new CompletableFuture<>());
        receipts.put(id, receipt);
        if (receipts.size() > 64) {
            receipts.remove(receipts.keySet().stream().filter(key -> receipts.get(key).future().isDone())
                    .findFirst().orElseThrow());
        }
        if (handoff) {
            ticketId = "CS-" + UUID.randomUUID().toString().substring(0, 8);
            handoffs++;
            state = State.WAITING;
            // Deliver earlier queued messages before recording the transfer request.
            interruptBot();
        }
        if (state != State.BOT) {
            if (state != State.CLOSED) {
                add("customer", question, image != null, null);
            }
            if (handoff) {
                add("system", "已加入本地模拟队列，等待人工接入。", false, null);
            }
            receipt.future().complete(stateNotice(question));
        } else {
            queue.addLast(new Pending(id, question, product, image, receipt));
            startNext();
        }
        return receipt.future();
    }

    private static boolean requestsHandoff(String question) {
        // A customer may change their mind. Honor the last explicit request or cancellation.
        String[] clauses = CLAUSE.split(question.replaceAll("\\h+", ""));
        for (int i = clauses.length - 1; i >= 0; i--) {
            String clause = clauses[i];
            if (CANCEL_HANDOFF.matcher(clause).find()) {
                return false;
            }
            if (REQUEST_HUMAN.matcher(clause).matches() && !NEED_QUESTION.matcher(clause).matches()) {
                return true;
            }
        }
        return false;
    }

    private void startNext() {
        if (active != null || queue.isEmpty() || state != State.BOT) {
            return;
        }
        Pending work = queue.removeFirst();
        active = work;
        var context = lastProduct.equals(work.product()) ? previous : AnswerRouter.Context.EMPTY;
        add("customer", work.question(), work.photo() != null, null);
        var approved = work.photo() == null && work.product().isEmpty()
                ? library.find(work.question()) : java.util.Optional.<FaqLibrary.Entry>empty();
        Thread.startVirtualThread(() -> {
            long start = System.nanoTime();
            try {
                var result = approved.map(router::approvedAnswer)
                        .orElseGet(() -> router.answer(work.question(), context, work.product(), work.photo()));
                finish(work, result, (System.nanoTime() - start) / 1_000_000);
            } catch (RuntimeException e) {
                fail(work, e);
            }
        });
    }

    private synchronized void finish(Pending work, AnswerRouter.Result result, long millis) {
        if (active != work || state != State.BOT) {
            return;
        }
        var reply = result.reply();
        previous = result.context();
        lastProduct = work.product();
        questions++;
        elapsedMillis += millis;
        if (reply.status().equals("ANSWERED")) {
            answered++;
        }
        if (reply.status().equals("INSUFFICIENT_EVIDENCE")) {
            insufficient++;
            misses++;
        } else {
            misses = 0;
        }
        add("assistant", reply.answer(), false, reply);
        if (misses == 2) {
            add("system", "连续两次没有足够的规则可供解答，您可以选择转人工。", false, null);
        }
        active = null;
        work.receipt().future().complete(reply);
        startNext();
    }

    private synchronized void fail(Pending work, RuntimeException error) {
        if (active != work) {
            return;
        }
        // Nothing was delivered. A retry with the same id may be processed again.
        messages.removeLast();
        version++;
        receipts.remove(work.id());
        if (previous.order() != null) {
            // A failed lookup may have attempted to switch orders.
            previous = AnswerRouter.Context.EMPTY;
        }
        active = null;
        work.receipt().future().completeExceptionally(error);
        startNext();
    }

    synchronized Snapshot action(Action action) {
        if (ticketId == null || !ticketId.equals(action.ticketId()) || state == State.CLOSED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "当前工单不可用");
        }
        switch (action.action() == null ? "" : action.action()) {
            case "ACCEPT" -> {
                if (state == State.WAITING) {
                    state = State.HUMAN;
                    accepted++;
                    add("system", "模拟人工客服已接入，自动回复已暂停。", false, null);
                }
            }
            case "REPLY" -> {
                if (state != State.HUMAN) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "请先接入会话");
                }
                if (action.text() == null || action.text().isBlank() || action.text().length() > 500) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                }
                add("human", Privacy.mask(action.text()), false, null);
            }
            case "CLOSE" -> {
                state = State.CLOSED;
                add("system", "本次服务已结束，请新建会话继续咨询。", false, null);
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return snapshot();
    }

    synchronized Snapshot reset() {
        state = State.CLOSED;
        interruptBot();
        state = State.BOT;
        ticketId = null;
        messages.clear();
        receipts.clear();
        misses = 0;
        version++;
        return snapshot();
    }

    private void interruptBot() {
        if (active != null) {
            active.receipt().future().complete(stateNotice(active.question()));
            active = null;
        }
        for (var pending : queue) {
            if (state == State.WAITING) {
                add("customer", pending.question(), pending.photo() != null, null);
            }
            pending.receipt().future().complete(stateNotice(pending.question()));
        }
        queue.clear();
        previous = AnswerRouter.Context.EMPTY;
        lastProduct = "";
    }

    private Reply stateNotice(String question) {
        return switch (state) {
            case WAITING -> router.notice(question, "HANDOFF_REQUESTED", "本地模拟工单正在等待人工接入。");
            case HUMAN -> router.notice(question, "HUMAN", "已交给模拟人工客服。");
            case CLOSED -> router.notice(question, "CLOSED", "会话已结束。");
            case BOT -> throw new IllegalStateException("No active ticket");
        };
    }

    private void add(String role, String text, boolean image, Reply detail) {
        if (messages.size() >= 40) {
            messages.removeFirst();
        }
        messages.add(new Message(role, text, image, detail));
        version++;
    }

    private static String fingerprint(String text, String product, String image) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update((text + "\0" + product + "\0").getBytes(StandardCharsets.UTF_8));
            if (image != null) {
                digest.update(image.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
