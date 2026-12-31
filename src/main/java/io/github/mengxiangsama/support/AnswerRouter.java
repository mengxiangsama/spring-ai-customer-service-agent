package io.github.mengxiangsama.support;

import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
class AnswerRouter {
    private static final Logger LOG = LoggerFactory.getLogger(AnswerRouter.class);
    private static final Pattern ORDER_FOLLOW_UP = Pattern.compile(
            "(?:那|现在|这单|它的|再查一下)*(?:退款|物流|快递|订单状态|退款进度|到哪里?了)(?:呢|怎么样了|到哪里?了)?[?？。]*");
    private final SupportAgent agent;
    private final CommerceService commerce;
    private final PhotoSupport photos;

    AnswerRouter(SupportAgent agent, CommerceService commerce, PhotoSupport photos) {
        this.agent = agent;
        this.commerce = commerce;
        this.photos = photos;
    }

    record Reply(String mode, String question, String status, String rewrittenQuery, String answer,
                 List<SupportAgent.Source> sources, List<CommerceService.Card> products) {}
    record Context(String policy, CommerceService.VerifiedOrder order, String pendingInterval,
                   ProductQuery product) {
        static final Context EMPTY = new Context("", null);

        Context policyOnly() {
            return order == null && product == null ? this : EMPTY;
        }

        Context(String policy, CommerceService.VerifiedOrder order) {
            this(policy, order, "", null);
        }
    }
    record Result(Reply reply, Context context) {}

    Reply notice(String question, String status, String text) {
        return new Reply(agent.info().mode(), question, status, "", text, List.of(), List.of());
    }

    Result approvedAnswer(FaqLibrary.Entry entry) {
        var source = new SupportAgent.Source(entry.question(), "坐席审核问答", null, entry.answer());
        return new Result(new Reply(agent.info().mode(), entry.question(), "ANSWERED", "",
                entry.answer(), List.of(source), List.of()), Context.EMPTY);
    }

    Result route(String question, Context previous, String productId, String image, HandoffIntent intent) {
        if (intent == HandoffIntent.CONFIRM_TRANSFER) {
            return new Result(notice(question, "NEEDS_CLARIFICATION",
                    "目前未转接，也不会自动监测后续进度。需要现在转接吗？如需转接，请回复「转人工」。"), previous.policyOnly());
        }
        if (intent == HandoffIntent.WITHDRAWN) {
            return new Result(notice(question, "ANSWERED", "本次未转接人工，您可以继续提问。"), Context.EMPTY);
        }
        if (intent == HandoffIntent.SERVICE_INFO) {
            return new Result(notice(question, PolicyEvidence.INSUFFICIENT,
                    "当前无法确认人工客服的排队时间或收费标准。如需人工核实，请点击「转人工」。"), Context.EMPTY);
        }
        return answer(question, previous, productId, image);
    }

    Result answer(String question, Context previous, String productId, String image) {
        String text = Privacy.requestText(question);
        if (text.isBlank() && !question.isBlank()) {
            return new Result(notice(question, "NEEDS_CLARIFICATION",
                    "无需发送联系方式、完整地址或验证码等私密信息。请直接说明业务问题。"), previous.policyOnly());
        }
        if (image != null) {
            String hint = photos.classify(image);
            if (hint.isBlank() && (question.isBlank() || question.matches(".*(看图|照片|如图|图片|看看|这个|这样).*"))) {
                String help = agent.info().mode().equals("demo") ? "离线演示无法识别图片。" : "图片无法确认商品情况。";
                return new Result(notice(question, "NEEDS_CLARIFICATION",
                        help + "请用文字补充商品和遇到的问题，例如“杯子破损，如何申请售后？”"),
                        previous.policyOnly());
            }
            text = hint + text;
        }
        // Reuse only the ID verified by the local tool, then re-check ownership on every lookup.
        // A masked number may refer to a different order. Never attach the last ID to it.
        if (previous.order() != null && question.contains("[号码]")) {
            if (ORDER_FOLLOW_UP.matcher(text).matches()) {
                return new Result(notice(question, "NEEDS_CLARIFICATION",
                        "请确认要查询哪笔订单，仅提供演示单号即可，无需发送真实号码。"), Context.EMPTY);
            }
            previous = Context.EMPTY;
        }
        var order = previous.order();
        if (order != null && image == null) {
            String report = TrackingDelay.orderFollowUp(text, previous.pendingInterval());
            if (ORDER_FOLLOW_UP.matcher(text).matches()) {
                text = order.id() + " " + text;
            } else if (order.shipping() != null && !report.isEmpty()) {
                text = order.id() + " " + report;
            } else if (order.shipping() != null && TrackingDelay.shortReply(text)) {
                if (!TrackingDelay.stalled(previous.policy())) {
                    return new Result(notice(question, "NEEDS_CLARIFICATION",
                            "请确认这段时间是指物流轨迹一直没有更新，还是从下单或发货起算？"),
                            new Context("", order, TrackingDelay.pendingInterval(text), null));
                }
                text = order.id() + " " + TrackingDelay.complete(text);
            }
        }
        var result = commerce.answer(text, productId, "demo", "guest", image == null ? previous.product() : null);
        if (result.isPresent()) {
            var data = result.get();
            if (data.order() != null && data.order().shipping() != null && TrackingDelay.stalled(text)) {
                return delayedShipment(question, text, data);
            }
            return new Result(new Reply(agent.info().mode(), question, data.status(), "",
                    data.answer(), data.sources(), data.products()), new Context("", data.order(), "", data.product()));
        }
        // Only the lookup topic may cross into policy retrieval, never the order ID or tool response.
        String prior = order == null ? previous.policy() : order.refundQuery() ? "退款进度" : "";
        var policy = agent.ask(text, prior);
        return new Result(new Reply(policy.mode(), question, policy.status(), Privacy.mask(policy.rewrittenQuery()),
                Privacy.mask(policy.answer()), policy.sources(), List.of()),
                new Context(Privacy.mask(policy.standaloneQuestion()), null));
    }

    private Result delayedShipment(String question, String text, CommerceService.Result data) {
        if (data.order().shipping() != CommerceTools.Shipping.IN_TRANSIT) {
            return new Result(notice(question, data.status(), data.answer() + "若与实际收货情况不符，请联系人工客服核实。"),
                    new Context("", data.order()));
        }
        String query = TrackingDelay.policyQuery(CommerceService.withoutOrderIds(text));
        SupportAgent.Reply policy;
        try {
            policy = agent.ask(query);
        } catch (RuntimeException failure) {
            // The tool already verified the new order. Do not lose it if retrieval is unavailable.
            LOG.warn("Tracking policy unavailable ({})", failure.getClass().getSimpleName());
            return new Result(notice(question, PolicyEvidence.INSUFFICIENT,
                    data.answer() + "暂时无法查询物流核查规则，请联系人工客服核实。"), new Context(query, data.order()));
        }
        return new Result(new Reply(policy.mode(), question, policy.status(), Privacy.mask(policy.rewrittenQuery()),
                data.answer() + "\n" + Privacy.mask(policy.answer()), policy.sources(), List.of()),
                new Context(query, data.order()));
    }
}
