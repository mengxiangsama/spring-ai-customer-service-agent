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
    void aTransferWithAnOrderQuestionBypassesAFullQueueAndKeepsTheMessages() throws Exception {
        var first = send("first", "怎么退款？");
        assertThat(router.started.await(3, TimeUnit.SECONDS)).isTrue();
        try {
            for (int i = 0; i < 8; i++) {
                send("queued-" + i, "补充说明" + i);
            }
            assertThatThrownBy(() -> send("overflow", "还有一件事")).isInstanceOf(ResponseStatusException.class);
            String text = "请转人工帮我查一下订单号 DEMO-1002 的退款进度";
            assertThat(send("handoff", text).join().status()).isEqualTo("HANDOFF_REQUESTED");
            assertThat(first.join().status()).isEqualTo("HANDOFF_REQUESTED");
            assertThat(chat.snapshot().messages().stream().filter(m -> m.role().equals("customer"))
                    .map(Conversation.Message::text).toList()).hasSize(10).endsWith("补充说明7", text);
        } finally {
            router.release.countDown();
            router.worker.join(3000);
        }
        assertThat(router.calls).containsExactly("怎么退款？");
        assertThat(chat.snapshot().messages()).extracting(Conversation.Message::role).doesNotContain("assistant");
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
            "转人工，算了，不用转人工了", "转人工，先别转了，查下物流", "需要转人工吗？",
            "我要转人工，先不转了", "请转人工，暂时不用了", "转人工，取消转接吧",
            "请帮我转人工查退款进度，还是不转了", "不要转人工查退款进度",
            "需要转人工查一下退款进度吗？", "人工客服查询物流要多久？",
            "怎么转人工查退款进度？", "我已经找人工客服处理订单问题了",
            "转人工处理退款需要哪些资料？", "退款一直没到账不用帮我转人工",
            "请转人工，算了暂时不要了", "请帮我转人工查一下退款进度，暂时先不用了",
            "订单取消后需要找人工审核退款吗？", "请问转人工查一下退款进度吗？",
            "找人工审核退款吗？", "请帮我转人工查退款进度，我先不转了", "转人工取消", "转人工，取消",
            "退款被拒了，怎么转人工申诉？", "退款被拒，不要转人工，怎么申诉？", "请转人工帮我申诉退款，算了不用了",
            "需要转人工申诉退款吗？", "人工客服能帮我申诉吗？",
            "退款被拒了，找人工复核退款申请吗？", "怎么申诉退款？"})
    void ordinaryQuestionsAndRefusalsDoNotOpenATicket(String text) {
        router.release.countDown();
        assertThat(send("one", text).join().status()).isEqualTo("ANSWERED");
        assertThat(chat.snapshot().state()).isEqualTo(Conversation.State.BOT);
        assertThat(chat.stats().handoffs()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"如果退款没到账请帮我转人工", "如果退款没到账，请帮我转人工",
            "如果退款被拒请帮我转人工", "如果退款被拒，请转人工申诉退款",
            "假如物流一直没更新，转人工查物流", "万一还没收到货，请转人工",
            "要是退款未到账的话，就请转人工", "如果退款没到账，电话000 0000 0000，请转人工",
            "地址是虚构市样例路1号，如果物流没更新，请转人工", "如果明天还没发货，帮我转人工",
            "如果超过三天还没到账，请转人工", "如果退款3个工作日后还没到账请转人工",
            "如果无法解决这个问题，麻烦转人工"})
    void conditionalTransferNeedsAnExplicitDecision(String text) {
        router.release.countDown();
        var reply = send("one", text).join();
        assertThat(reply.status()).isEqualTo("NEEDS_CLARIFICATION");
        assertThat(reply.answer()).contains("未转接", "现在", "转人工");
        assertThat(reply.sources()).isEmpty();
        assertThat(chat.snapshot().state()).isEqualTo(Conversation.State.BOT);
        assertThat(chat.stats().handoffs()).isZero();
        assertThat(router.calls).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"转人工查退款进度要多久？", "转人工核实订单号 DEMO-1002 的退款进度要收费吗？",
            "请问转人工查退款进度，收费吗？", "转人工查退款进度，要等多久？",
            "转人工申诉退款要等多久？", "转人工查退款被拒原因，收费吗？"})
    void serviceQuestionsAvoidBothTheQueueAndUnrelatedPolicies(String text) {
        router.release.countDown();
        assertThat(send("one", text).join().status()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(chat.stats().handoffs()).isZero();
        assertThat(router.calls).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"转人工", "人工客服", "转一下人工", "找真人", "我需要人工客服", "请转到人工客服",
            "能帮我转接人工客服吗？", "找个真人帮忙", "麻烦转人工，商品破了",
            "商品破损了，请帮我转人工处理", "不用查了，还是转人工吧", "需要转人工", "请 转 人 工",
            "不用转人工了，还是帮我转人工吧", "请帮我转人工咨询一下", "我要找人工客服投诉",
            "转人工帮我处理一下", "我想转人工处理退款",
            "请帮我转人工查一下退款进度", "请帮我转接人工客服处理订单问题", "请转人工核实 DEMO-1002 的退款进度",
            "退款还没到账，麻烦帮我转人工查一下", "请帮我转人工处理下退货运费问题",
            "我想找人工客服帮忙看下退款", "退款一直没到账请帮我转人工", "我不要机器人请转人工",
            "鞋子不合脚怎么退 请帮我转人工", "不用转人工，还是转人工帮我查下退款",
            "转人工，先不转了，还是帮我转真人核查物流吧", "请转人工查一下退款进度，不要取消订单",
            "请转人工帮我查一下订单号 DEMO-1002 的退款进度", "请转人工查询订单 DEMO-1001 的物流",
            "请转人工帮我查下这笔订单的退款进度", "帮我转人工看看我的退款为什么没到账",
            "麻烦转人工客服帮我查一下为什么物流没更新", "请转人工核实退款未到账的原因",
            "请找人工客服处理退款申请", "帮我转人工取消订单", "请帮我转人工审核退款",
            "可以帮我转人工核实退款状态吗？", "请帮我转人工查退款进度，要等多久？", "转人工，退款还要多久？",
            "请转人工帮我申诉退款", "我的退款被拒了请帮我转人工", "退款申请被驳回了麻烦帮我转真人客服",
            "退款审核未通过，转人工查一下退款被拒的原因", "请帮我转人工复核退款申请", "转人工帮我申诉",
            "退款申请被拒，帮我转人工处理退款被拒的问题", "请转人工核实退款为什么被拒",
            "请帮我转人工查一下订单号 DEMO-1002 的退款申请被拒原因"})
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
