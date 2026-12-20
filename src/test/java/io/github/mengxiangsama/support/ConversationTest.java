package io.github.mengxiangsama.support;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
        assertThat(chat.snapshot().messages()).extracting(Conversation.Message::text)
                .startsWith("问题一", "问题二", "转人工");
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

    @ParameterizedTest
    @ValueSource(strings = {"不需要转人工", "不转人工，查一下物流", "不要帮我转人工", "先别转人工",
            "退货需要人工审核吗？", "我已联系人工客服，售后单在哪查？", "这个问题必须找人工吗？",
            "怎么联系人工客服？", "我不想找人工，请告诉我退款步骤", "人工客服几点上班？",
            "转人工，算了，不用转人工了", "转人工，先别转了，查下物流", "需要转人工吗？"})
    void ordinaryQuestionsAndRefusalsDoNotOpenATicket(String text) {
        router.release.countDown();
        assertThat(send("one", text).join().status()).isEqualTo("ANSWERED");
        assertThat(chat.snapshot().state()).isEqualTo(Conversation.State.BOT);
        assertThat(chat.stats().handoffs()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"转人工", "人工客服", "转一下人工", "找真人", "我需要人工客服", "请转到人工客服",
            "能帮我转接人工客服吗？", "找个真人帮忙", "麻烦转人工，商品破了",
            "商品破损了，请帮我转人工处理", "不用查了，还是转人工吧", "需要转人工", "请 转 人 工",
            "不用转人工了，还是帮我转人工吧", "请帮我转人工咨询一下", "我要找人工客服投诉",
            "转人工帮我处理一下", "我想转人工处理退款"})
    void directRequestsBypassTheRobot(String text) {
        router.release.countDown();
        assertThat(send("one", text).join().status()).isEqualTo("HANDOFF_REQUESTED");
        assertThat(chat.snapshot().state()).isEqualTo(Conversation.State.WAITING);
        assertThat(router.calls).isEmpty();
        assertThat(chat.snapshot().messages().getFirst().text()).isEqualTo(text);
    }

    @Test
    void replayReflectsCurrentTicketStateWithoutReplayingAnOldAnswer() {
        router.release.countDown();
        assertThat(send("old", "物流").join().status()).isEqualTo("ANSWERED");
        send("transfer", "转人工").join();
        var ticket = chat.snapshot().ticketId();
        assertThat(send("old", "物流").join().status()).isEqualTo("HANDOFF_REQUESTED");
        chat.action(new Conversation.Action("ACCEPT", null, ticket));
        var before = chat.snapshot();
        assertThat(send("transfer", "转人工").join().status()).isEqualTo("HUMAN");
        assertThat(send("old", "物流").join().status()).isEqualTo("HUMAN");
        assertThatThrownBy(() -> send("old", "另一条消息")).isInstanceOf(ResponseStatusException.class);
        assertThat(chat.snapshot()).isEqualTo(before);
        chat.action(new Conversation.Action("CLOSE", null, ticket));
        assertThat(send("old", "物流").join().status()).isEqualTo("CLOSED");
        assertThat(router.calls).containsExactly("物流");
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
        Result answer(String question, Context previous, String product, String image) {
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
            return new Result(notice(question, "ANSWERED", previous.policy() + "→" + question),
                    new Context(question, null));
        }

        @Override
        Reply notice(String question, String status, String text) {
            return new Reply("demo", question, status, "", text, List.of(), List.of());
        }
    }
}
