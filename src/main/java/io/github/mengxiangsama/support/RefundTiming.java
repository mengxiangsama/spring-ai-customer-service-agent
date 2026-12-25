package io.github.mengxiangsama.support;

import java.util.List;
import java.util.regex.Pattern;

import static io.github.mengxiangsama.support.PolicyQuestion.compact;
import static io.github.mengxiangsama.support.PolicyQuestion.has;

/** Refund waiting time and days since parcel receipt have different starting points. */
final class RefundTiming {
    // Match wallet balances before the store balance. Only these labels can cross turns.
    private static final Pattern CHANNEL = Pattern.compile(
            "支付宝余额|微信余额|微信零钱|微信支付|微信|支付宝|花呗|信用卡|借记卡|储蓄卡|银行卡|余额|云闪付|现金");
    private static final Pattern CHANNEL_REPLY = Pattern.compile(
            "(?:那|如果|我|是|用的?|通过){0,4}(?:" + CHANNEL.pattern() + ")"
            + "(?:支付|付款|付的|付钱)?的?(?:呢|的话呢?|多久能?到账)?[?？。!！]*");
    private static final Pattern ARRIVAL_REPLY = Pattern.compile(
            "(?:那|然后)?(?:多久|几天|什么时候)(?:能|才|才能)?到账[?？。!！]*");
    private static final Pattern REFUND_WAIT = Pattern.compile(
            "(?:退货)?退款(?:一般|通常)?(?:需要|要)?(?:多久|几天)(?:能?退回来)?[?？。!！]*");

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

    static List<String> channels(String text) {
        return CHANNEL.matcher(compact(text)).results().map(m -> m.group().equals("微信") ? "微信支付" : m.group())
                .distinct().toList();
    }

    static boolean missingPayment(String text) {
        return NOT_RECEIVED.matcher(compact(text)).find()
                && (has(text, "退款", "退钱", "钱退") || !channels(text).isEmpty());
    }

    static boolean aboutArrival(String text) {
        boolean refund = has(text, "退款", "退钱", "钱退");
        if (missingPayment(text) || refund && (text.contains("到账") || REFUND_WAIT.matcher(compact(text)).matches())) {
            return true;
        }
        return !channels(text).isEmpty() && (text.contains("到账")
                || refund && has(text, "多久", "几天", "何时", "时间", "时限", "什么时候"));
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
        var review = RefundReview.complete(question, previous);
        if (!review.equals(question) || RefundReview.read(previous) != RefundReview.NONE) {
            return review;
        }
        String reply = compact(question);
        if (ARRIVAL_REPLY.matcher(reply).matches() && (PolicyQuestion.asksRefundSteps(previous)
                || aboutArrival(previous) || PolicyQuestion.asksReturn(previous))) {
            return String.join("和", channels(previous)) + "退款多久到账？";
        }
        // A bare duration cannot resolve a question about both returns and payment.
        if (!aboutArrival(previous) || PolicyQuestion.asksReturn(previous) || has(previous, "物流", "快递")) {
            return question;
        }
        var prior = channels(previous);
        String topic = missingPayment(previous) ? "退款还未到账" : "退款到账时间";
        if (CHANNEL_REPLY.matcher(reply).matches()) {
            var selected = channels(reply);
            if (!prior.isEmpty() && !prior.equals(selected)) {
                return selected.getFirst() + "退款到账时间";
            }
            String elapsed = duration(previous);
            return selected.getFirst() + topic + (elapsed.isEmpty() ? "" : "，" + elapsed);
        }
        if (!shortReply(question)) {
            return question;
        }
        String resolved = resolveUnit(reply, previous);
        if (UNIT_ONLY.matcher(resolved).matches()) {
            return question;
        }
        return String.join("和", prior) + topic + "，" + resolved;
    }

    static String resolveUnit(String reply, String previous) {
        var unit = UNIT_ONLY.matcher(reply);
        var elapsed = DURATION.matcher(compact(previous));
        return unit.matches() && elapsed.find() ? elapsed.group(1) + "个" + unit.group(1) : reply;
    }

    static String duration(String text) {
        var match = DURATION.matcher(compact(text));
        return match.find() ? match.group() : "";
    }

    static boolean preservesQuestion(String original, String rewrite) {
        if (!RefundReview.preserves(original, rewrite)) {
            return false;
        }
        if (!aboutArrival(original)) {
            return true;
        }
        return aboutArrival(rewrite) && duration(original).equals(duration(rewrite))
                && missingPayment(original) == missingPayment(rewrite)
                && channels(original).equals(channels(rewrite));
    }

    private RefundTiming() {}
}
