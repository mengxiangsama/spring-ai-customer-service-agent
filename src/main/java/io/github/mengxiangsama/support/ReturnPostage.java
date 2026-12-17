package io.github.mengxiangsama.support;

import java.util.regex.Pattern;

import static io.github.mengxiangsama.support.PolicyQuestion.has;

/** Keep a return reason attached to a postage question without replaying the previous message. */
final class ReturnPostage {
    private static final String FEE = "(?:运费|邮费|快递费|寄回的?费用)";
    private static final Pattern FEE_TERM = Pattern.compile(FEE);
    private static final Pattern SHORT_QUESTION = Pattern.compile(
            "(?:那|那么)?(?:退货|寄回)?的?" + FEE + "(?:呢|谁出|谁付|谁承担)?[?？。]*");
    private static final String NEGATION = "(?:并非|不是|并没有|没有|没|未|无|非)?";
    private static final String REASON = NEGATION + "(?:鞋子?|尺码|商品|货物|包裹|衣服|杯子)?" + NEGATION
            + "(?:不合脚|不合适|偏小|偏大|太小|太大|小了|大了|破损|损坏|坏了|碎了|发错货?|错发|少件|质量有?问题|不喜欢|不想要)";
    private static final Pattern REASON_PHRASE = Pattern.compile(REASON);
    private static final Pattern REASON_REPLY = Pattern.compile(
            "(?:是因为|因为|退货原因是|原因是|就是|是)?(?:我?收到的|我的|这双)?"
            + REASON + "(?:了|的)?呢?[。!！?？]*");
    // Accept whole statements of liability. Paying in advance does not establish who bears the cost.
    private static final Pattern LIABILITY = Pattern.compile(
            "(?:因?(?<condition>" + REASON + ")(?:时|的|导致的)?[，,]?)?"
            + "(?:退货|退换货?|寄回|退件|发货)?的?(?:运费|邮费|快递费|费用)"
            + "(?:需?由)?(?:买家|顾客|用户|消费者|商家|卖家|店铺|本店|平台)(?:自行)?(?:承担|自付)[。.]?");

    private static String reason(String text) {
        var match = REASON_PHRASE.matcher(text);
        return match.find() ? match.group() : "";
    }

    static boolean mentionsFee(String text) {
        return FEE_TERM.matcher(text).find();
    }

    private static boolean isReturnFee(String text) {
        return mentionsFee(text) && has(text, "退货", "退换", "寄回", "退件");
    }

    static String complete(String question, String previous) {
        String reply = PolicyQuestion.compact(question);
        if (isReturnFee(previous) && has(previous, "谁", "承担", "我出", "我付", "自付")
                && REASON_REPLY.matcher(reply).matches()) {
            return reason(reply) + "，退货运费谁承担？";
        }
        if (SHORT_QUESTION.matcher(reply).matches() && PolicyQuestion.asksReturn(previous)) {
            String reason = reason(previous);
            return (reason.isEmpty() ? "" : reason + "，") + "退货运费谁承担？";
        }
        return question;
    }

    static boolean preservesQuestion(String original, String rewrite) {
        if (!mentionsFee(original)) {
            return true;
        }
        return mentionsFee(rewrite) && isReturnFee(original) == isReturnFee(rewrite)
                && reason(original).equals(reason(rewrite));
    }

    static boolean supports(String question, String sentence) {
        var clause = LIABILITY.matcher(sentence.strip());
        if (!clause.matches() || !mentionsFee(sentence) || isReturnFee(question) != isReturnFee(sentence)) {
            return false;
        }
        String condition = clause.group("condition");
        return condition == null || condition.equals(reason(question));
    }

    static String missingEvidence(String question) {
        String next = isReturnFee(question) && reason(question).isEmpty()
                ? "请说明退货原因，或联系人工客服确认费用。"
                : "请联系人工客服核实费用。";
        return "现有店铺规则没有说明这种情况下运费由谁承担。" + next;
    }

    private ReturnPostage() {}
}
