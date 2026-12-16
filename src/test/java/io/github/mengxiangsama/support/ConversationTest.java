package io.github.mengxiangsama.support;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConversationTest {
    private final BlockingRouter router = new BlockingRouter();
    private final Conversation chat = new Conversation(router);

    @Test
    void serializesFollowupsAndCoalescesDuplicates() throws Exception {
        var first = send("one", "退货");
        assertThat(router.started.await(3, TimeUnit.SECONDS)).isTrue();
        var second = send("two", "第八天");
        assertThat(send("one", "退货")).isSameAs(first);
        assertThatThrownBy(() -> send("one", "不同问题")).isInstanceOf(ResponseStatusException.class);
        assertThat(second.isDone()).isFalse();
        router.release.countDown();
        assertThat(second.get(3, TimeUnit.SECONDS).answer()).isEqualTo("退货→第八天");
        assertThat(send("two", "第八天")).isSameAs(second);
        assertThat(router.calls).containsExactly("退货", "第八天");
        assertThat(chat.snapshot().messages()).hasSize(4);
    }

    @Test
    void agentTakesOverDuringGenerationAndTheLateAnswerIsDiscarded() throws Exception {
        var pending = send("one", "问题一");
        assertThat(router.started.await(3, TimeUnit.SECONDS)).isTrue();
        var queued = send("two", "问题二");
        send("three", "转人工").get(2, TimeUnit.SECONDS);
        var ticket = chat.snapshot().ticketId();
        send("four", "我要转人工").join();
        assertThat(chat.snapshot().ticketId()).isEqualTo(ticket);
        assertThat(chat.stats().handoffs()).isOne();
        assertThat(pending.join().status()).isEqualTo("HANDOFF_REQUESTED");
        assertThat(queued.join().status()).isEqualTo("HANDOFF_REQUESTED");
        chat.action(new Conversation.Action("ACCEPT", null, ticket));
        chat.action(new Conversation.Action("REPLY", "我来核实", ticket));
        assertThat(send("five", "谢谢").join().status()).isEqualTo("HUMAN");
        router.release.countDown();
        router.worker.join(3000);
        assertThat(router.worker.isAlive()).isFalse();
        assertThat(router.calls).containsExactly("问题一");
        assertThat(chat.snapshot().messages()).extracting(Conversation.Message::role)
                .contains("human").doesNotContain("assistant");
        assertThat(chat.snapshot().messages()).extracting(Conversation.Message::text).contains("问题二");
        chat.action(new Conversation.Action("CLOSE", null, ticket));
        assertThat(send("six", "还在吗").join().status()).isEqualTo("CLOSED");
    }

    @Test
    void resetDetachesInFlightWorkAndClearsMemory() throws Exception {
        var pending = send("one", "上一轮");
        assertThat(router.started.await(3, TimeUnit.SECONDS)).isTrue();
        chat.reset();
        assertThat(pending.join().status()).isEqualTo("CLOSED");
        router.release.countDown();
        router.worker.join(3000);
        assertThat(chat.snapshot().messages()).isEmpty();
        assertThat(send("one", "新问题").join().answer()).isEqualTo("→新问题");
    }

    @Test
    void failedTurnCanBeRetriedWithSameId() {
        router.release.countDown();
        router.unavailable = true;
        assertThatThrownBy(() -> send("one", "提问").join()).hasRootCauseInstanceOf(IllegalStateException.class);
        assertThat(chat.snapshot().messages()).isEmpty();
        router.unavailable = false;
        assertThat(send("one", "提问").join().status()).isEqualTo("ANSWERED");
        assertThat(chat.snapshot().messages()).hasSize(2);
    }

    @Test
    void doesNotTransferOverAnExplicitRefusal() {
        router.release.countDown();
        assertThat(send("one", "不需要转人工").join().status()).isEqualTo("ANSWERED");
        assertThat(chat.snapshot().state()).isEqualTo(Conversation.State.BOT);
    }

    private CompletableFuture<AnswerRouter.Reply> send(String id, String text) {
        return chat.submit(new Conversation.Ask(text, id, null, null));
    }

    static class BlockingRouter extends AnswerRouter {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final List<String> calls = new CopyOnWriteArrayList<>();
        volatile boolean unavailable;
        volatile Thread worker;

        BlockingRouter() {
            super(null, null, null);
        }

        @Override
        Result answer(String question, String previous, String product, String image) {
            worker = Thread.currentThread();
            calls.add(question);
            started.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS) || unavailable) {
                    throw new IllegalStateException();
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(error);
            }
            return new Result(notice(question, "ANSWERED", previous + "→" + question), question);
        }

        @Override
        Reply notice(String question, String status, String text) {
            return new Reply("demo", question, status, "", text, List.of(), List.of());
        }
    }
}
