package io.github.mengxiangsama.support;

import java.util.regex.Pattern;

import static io.github.mengxiangsama.support.PolicyQuestion.compact;
import static io.github.mengxiangsama.support.PolicyQuestion.has;

/** The customer's wording identifies the question, never a verified refund status. */
enum RefundReview {
    NONE(""), APPLICATION("退款申请提交后"), REVIEW("退款审核"), APPROVED("退款审核通过"),
    REJECTED("退款审核被拒"), APPEAL("退款申诉"), UNCONFIRMED("退款还没成功");

    private final String topic;

    RefundReview(String topic) {
        this.topic = topic;
    }

    private static final Pattern REVIEW_REPLY = Pattern.compile(
            "(?:那|现在|目前|显示|还是|还在|一直|正在|还没有|还没|尚未|已|已经){0,3}(?:审核|审批)"
            + "(?:中|通过|被拒|还没通过|没通过|未通过|被驳回|完成)?(?:了|后|以后)?"
            + "(?:需要|要|得)?(?:多久|几天|多长时间)?(?:呢|怎么办)?[?？。!！]*");
    private static final Pattern PENDING = Pattern.compile(
            "(?:还没(?:有)?|尚未|仍未)(?:审核|审批)?通过|(?:没(?:有)?|未)(?:审核|审批)通过");
    private static final Pattern SUCCESS_REPLY = Pattern.compile(
            "(?:那|如果|现在|显示)?退款(?:已经|已)?成功(?:了|后|以后)?(?:呢|多久能?到账)?[?？。!！]*");
    private static final Pattern WAIT = Pattern.compile(
            "(?:那|还|还要|要)?(?:多久|几天|什么时候)(?:能|才|才能)?(?:到账|通过|审核完)?[?？。!！]*");
    private static final Pattern APPLICATION_EVENT = Pattern.compile("申请(?:了)?退款|退款申请");
    private static final Pattern REJECTION_REPLY = Pattern.compile(
            "(?:现在|显示|已经|刚刚)?(?:被拒绝?|被?驳回|审核未通过|审核失败)了?(?:怎么办)?[?？。!！]*");
    private static final Pattern DENIAL_NEGATED = Pattern.compile(
            "(?:没(?:有)?|不是|未|并非)(?:被拒绝?|被?驳回|审核失败|拒绝)");
    private static final Pattern APPEAL_REPLY = Pattern.compile(
            "(?:那|我|还|请问){0,3}(?:(?:为什么|为啥)(?:被拒绝?|被?驳回|没通过)?|什么原因|怎么办"
            + "|(?:要?怎么|如何|在哪儿?|能不能|可以|能|可不可以|想)?(?:重新|再次|再)?"
            + "(?:申诉|复核|申请复核|申请(?:退款)?|补充(?:材料|资料|证明|凭证))"
            + "|(?:需要|要)(?:提交|准备|提供)?(?:什么|哪些)(?:材料|资料|证明|凭证)?)"
            + "(?:吗|呢|啊)?[?？。!！]*");

    static RefundReview read(String question) {
        String text = compact(question);
        if (!text.contains("退款")) {
            return NONE;
        }
        if (PENDING.matcher(text).find()) {
            return REVIEW;
        }
        String outcome = DENIAL_NEGATED.matcher(text).replaceAll("");
        if (has(outcome, "被拒", "拒绝", "驳回", "未通过", "没通过", "不通过", "审核失败")) {
            return REJECTED;
        }
        if (has(text, "申诉", "复核", "重新申请退款", "再次申请退款")) {
            return APPEAL;
        }
        if (has(text, "未成功", "没成功", "没有成功", "未退款", "没退款", "没有退款", "退款失败")) {
            return UNCONFIRMED;
        }
        if (has(text, "审核通过", "审批通过", "审核已通过", "审核已经通过")) {
            return APPROVED;
        }
        if (has(text, "审核", "审批", "待审", "多久能通过", "几天能通过", "多久有结果")) {
            return REVIEW;
        }
        if (!outcome.equals(text) && !has(text, "退款成功", "退款已成功", "退款已经成功")) {
            return UNCONFIRMED;
        }
        // “签收第八天怎么申请退款” gives the receipt day, not time since application.
        // Keep word boundaries between separate retrieval keywords such as “退货申请 退款规则”.
        var application = APPLICATION_EVENT.matcher(question);
        if (application.find()) {
            String after = question.substring(application.end());
            if (has(after, "到账", "多久", "几天", "什么时候", "成功", "提交后")
                    || !RefundTiming.duration(after).isEmpty()) {
                return APPLICATION;
            }
        }
        return NONE;
    }

    static String complete(String question, String previous) {
        String reply = compact(question);
        var prior = read(previous);
        String channel = String.join("和", RefundTiming.channels(previous));
        if (previous.contains("退款") && REJECTION_REPLY.matcher(reply).matches()) {
            return channel + "退款" + reply;
        }
        if ((prior == REJECTED || prior == APPEAL) && APPEAL_REPLY.matcher(reply).matches()) {
            return channel + prior.topic + "，" + reply;
        }
        if (prior != NONE && SUCCESS_REPLY.matcher(reply).matches()) {
            return channel + "退款成功后多久到账？";
        }
        if (REVIEW_REPLY.matcher(reply).matches() && previous.contains("退款")) {
            return channel + "退款" + reply;
        }
        if (prior != NONE && (RefundTiming.shortReply(reply) || WAIT.matcher(reply).matches())) {
            return channel + prior.topic + "，" + RefundTiming.resolveUnit(reply, previous);
        }
        return question;
    }

    static boolean preserves(String original, String rewrite) {
        if (read(original) != NONE || read(rewrite) != NONE) {
            // A rewrite could change a question into a claim that the review finished.
            return original.equals(rewrite);
        }
        return has(original, "退款成功", "退款已成功", "退款已经成功")
                == has(rewrite, "退款成功", "退款已成功", "退款已经成功");
    }
}
