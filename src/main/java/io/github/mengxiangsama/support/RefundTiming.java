package io.github.mengxiangsama.support;

import java.util.regex.Pattern;

import static io.github.mengxiangsama.support.PolicyQuestion.compact;
import static io.github.mengxiangsama.support.PolicyQuestion.has;

/** Refund waiting time and days since parcel receipt have different starting points. */
final class RefundTiming {
    private static final Pattern DURATION = Pattern.compile(
            "((?:第|超过|不到|不足)?(?:[0-9]{1,3}|[一二两三四五六七八九十]{1,3}))(?:个?工作日|个?自然日|天|日)");
    private static final String PREFIX = "(?:那|如果|现在|是|已经|都|等了|过了|过去|整整){0,3}";
    private static final String MISSING = "(?:还|仍然|仍)?(?:没(?:有)?|未)(?:到账|收到(?!货|商品|快递|包裹|东西))";
    private static final Pattern SHORT_REPLY = Pattern.compile(
            PREFIX + DURATION.pattern() + "了?(?:" + MISSING + ")?(?:呢|怎么办)?[?？。!！]*");
    private static final Pattern UNIT_ONLY = Pattern.compile("(?:是|指的是|算的)?(工作日|自然日)[。!！]*");
    private static final Pattern NOT_RECEIVED = Pattern.compile(
            "(?:没(?:有)?|未)(?:到账|收到退款)|退款(?:到账时间)?(?:我|一直|到现在|至今|还|仍然|仍|也|都)*"
            + "(?:" + PREFIX + DURATION.pattern() + "了?)?" + MISSING);

    static boolean missingPayment(String text) {
        return has(text, "退款", "退钱", "钱退") && NOT_RECEIVED.matcher(compact(text)).find();
    }

    static boolean aboutArrival(String text) {
        return missingPayment(text) || (has(text, "退款", "退钱", "钱退") && text.contains("到账"));
    }

    static String normalizeTopic(String text) {
        // “退货退款” names the transaction. A separate “怎么退货” still needs both policies.
        return aboutArrival(text) ? text.replace("退货退款", "退款") : text;
    }

    static boolean shortReply(String text) {
        String reply = compact(text);
        return SHORT_REPLY.matcher(reply).matches() || UNIT_ONLY.matcher(reply).matches();
    }

    static String complete(String question, String previous) {
        // A bare duration cannot resolve a question about both returns and payment.
        if (PolicyQuestion.asksReturn(previous) || has(previous, "物流", "快递")) {
            return question;
        }
        String reply = compact(question);
        var unit = UNIT_ONLY.matcher(reply);
        if (unit.matches()) {
            var elapsed = DURATION.matcher(compact(previous));
            if (!elapsed.find()) {
                return question;
            }
            reply = elapsed.group(1) + "个" + unit.group(1);
        }
        String channel = previous.contains("银行卡") ? "银行卡" : "";
        if (previous.contains("余额")) {
            channel = channel.isEmpty() ? "余额" : "银行卡和余额";
        }
        String topic = missingPayment(previous) ? "退款还未到账" : "退款到账时间";
        return channel + topic + "，" + reply;
    }

    static String duration(String text) {
        var match = DURATION.matcher(compact(text));
        return match.find() ? match.group() : "";
    }

    static boolean preservesQuestion(String original, String rewrite) {
        if (!aboutArrival(original)) {
            return true;
        }
        return aboutArrival(rewrite) && duration(original).equals(duration(rewrite))
                && missingPayment(original) == missingPayment(rewrite)
                && original.contains("银行卡") == rewrite.contains("银行卡")
                && original.contains("余额") == rewrite.contains("余额");
    }

    private RefundTiming() {}
}
