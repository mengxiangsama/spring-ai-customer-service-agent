package io.github.mengxiangsama.support;

import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

@Service
class AnswerRouter {
    private static final Pattern DEMO_ORDER = Pattern.compile("(?i)DEMO-\\d+");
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
    record Result(Reply reply, String context) {}

    Reply notice(String question, String status, String text) {
        return new Reply(agent.info().mode(), question, status, "", text, List.of(), List.of());
    }

    Result approvedAnswer(FaqLibrary.Entry entry) {
        var source = new SupportAgent.Source(entry.question(), "坐席审核问答", null, entry.answer());
        return new Result(new Reply(agent.info().mode(), entry.question(), "ANSWERED", "",
                entry.answer(), List.of(source), List.of()), "");
    }

    Result answer(String question, String previous, String productId, String image) {
        String text = question;
        if (image != null) {
            String hint = photos.classify(image);
            if (hint.isBlank() && (question.isBlank() || question.matches(".*(看图|照片|如图|图片|看看|这个|这样).*"))) {
                String help = agent.info().mode().equals("demo") ? "离线演示无法识别图片。" : "图片无法确认商品情况。";
                return new Result(notice(question, "NEEDS_CLARIFICATION",
                        help + "请用文字补充商品和遇到的问题，例如“杯子破损，如何申请售后？”"), previous);
            }
            text = hint + question;
        }
        // Keep the last verified demo order local and re-check ownership on every follow-up.
        if (DEMO_ORDER.matcher(previous).matches()) {
            if (text.matches("(?:那|这单|它的|再查一下)*(?:退款|物流|快递|订单状态|退款进度|到哪了)(?:呢|怎么样了|到哪了)?[?？。]*")) {
                text = previous + " " + text;
            }
            previous = "";
        }
        var result = commerce.answer(text, productId, "demo", "guest");
        if (result.isPresent()) {
            var data = result.get();
            var order = DEMO_ORDER.matcher(text);
            String context = "ANSWERED".equals(data.status()) && order.find() ? order.group() : "";
            return new Result(new Reply(agent.info().mode(), question, data.status(), "",
                    data.answer(), data.sources(), data.products()), context);
        }
        // Example order references belong to local tools, never to a model.
        if (DEMO_ORDER.matcher(text).find()) {
            return new Result(notice(question, "NEEDS_CLARIFICATION", "请说明需要查询订单状态、物流还是退款进度。"), "");
        }
        var policy = agent.ask(text, previous);
        return new Result(new Reply(policy.mode(), question, policy.status(), Privacy.mask(policy.rewrittenQuery()),
                Privacy.mask(policy.answer()), policy.sources(), List.of()), Privacy.mask(policy.standaloneQuestion()));
    }
}
