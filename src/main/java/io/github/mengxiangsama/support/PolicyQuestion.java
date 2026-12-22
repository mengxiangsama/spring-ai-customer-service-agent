package io.github.mengxiangsama.support;

import java.util.List;
import java.util.regex.Pattern;

/** Complete only a short reply to a known policy question. Never concatenate the transcript. */
final class PolicyQuestion {
    private static final String DAY = "([0-9]{1,3}|[一二两三四五六七八九十]{1,3})";
    private static final Pattern DAY_REPLY = Pattern.compile(
            "(?:那|如果|要是|已经|现在|到了|是|签收后?|收货后?|收到后?)*第?" + DAY
                    + "[天日](?:了|呢|还能退吗|能退吗|怎么办|可以吗)*[?？。!！]*");
    private static final Pattern RECEIVED_DAY = Pattern.compile("(?:签收|收货|收到)(?:后|已经|的)*第?" + DAY + "[天日]");

    private static final Pattern SHOE_SIZE = Pattern.compile("(?<![0-9])([0-9]{2})\\s*码");

    enum Delivery { UNKNOWN, BEFORE_RECEIPT, RECEIVED }

    private static final String NEGATIVE = "(?:未曾?|没(?:有)?)";
    private static final String PARCEL = "(?:签收|收货|收到(?:快递|包裹|商品|货物|货|东西)?)";
    private static final String DISPATCH = "(?:已(?:经)?发货了?|刚发货了?|发货了)";
    private static final Pattern NOT_DELIVERED = Pattern.compile(NEGATIVE + "(?:发货|" + PARCEL + "|发(?!票)(?=怎么|$))");
    private static final String IN_TRANSIT = "(?:还在路上|还?在?运输中|派送中|签收前)";
    private static final Pattern SHIPPED = Pattern.compile(DISPATCH + "|" + IN_TRANSIT);

    // Accept a short status reply, optionally combining dispatch with non-receipt.
    // Requiring the whole reply to match keeps a change of subject out of the refund flow.
    private static final Pattern ORDER_REPLY = Pattern.compile(
            "(?:我|我的|这单|订单|商品|货|包裹|快递|这件商品){0,2}(?:还|仍|尚|刚刚?|已经|是)?"
                    + "(?:" + NEGATIVE + "发货?|" + DISPATCH + "|" + IN_TRANSIT + "|"
                    + "(?:" + DISPATCH + "(?:但(?:是)?|可是|不过)?(?:还|仍|尚)?)?"
                    + "(?:已(?:经)?|" + NEGATIVE + ")?" + PARCEL + ")"
                    + "(?:了|呢|怎么办|怎么退)*[?？。!！]*");

    static String complete(String question, String previous) {
        if (previous == null || previous.isBlank()) {
            return question;
        }
        if (ReturnPostage.mentionsFee(previous) || ReturnPostage.mentionsFee(question)) {
            return ReturnPostage.complete(question, previous);
        }
        if (RefundTiming.aboutArrival(previous) && RefundTiming.shortReply(question)) {
            return RefundTiming.complete(question, previous);
        }
        if (TrackingDelay.stalled(previous)) {
            return TrackingDelay.complete(question);
        }
        String compact = compact(question);
        var day = DAY_REPLY.matcher(compact);
        if (day.matches() && canFollowUpReturn(previous)) {
            String product = previous.contains("鞋") ? "鞋子" : "商品";
            String reason = previous.contains("不合脚") ? "不合脚" : "";
            return product + reason + "，签收第" + day.group(1) + "天还能申请退货吗？";
        }
        if (ORDER_REPLY.matcher(compact).matches() && asksRefundSteps(previous)) {
            return compact.replaceFirst("(?:怎么退|怎么办)?[?？。!！]*$", "") + "，怎么申请退款？";
        }
        return question;
    }

    private static boolean canFollowUpReturn(String previous) {
        Delivery state = delivery(previous);
        return state != Delivery.BEFORE_RECEIPT
                && (asksReturn(previous) || (state == Delivery.RECEIVED && asksRefundSteps(previous)));
    }

    static boolean needsDayContext(String question) {
        return DAY_REPLY.matcher(compact(question)).matches();
    }

    static int daySinceReceipt(String question) {
        var day = RECEIVED_DAY.matcher(compact(question));
        if (!day.find()) {
            return -1;
        }
        return parseNumber(day.group(1));
    }

    static int parseNumber(String number) {
        String value = number.replace('两', '二');
        if (Character.isDigit(value.charAt(0))) {
            return Integer.parseInt(value);
        }
        String digits = "〇一二三四五六七八九";
        if (value.length() == 1) {
            return value.equals("十") ? 10 : digits.indexOf(value);
        }
        int ten = value.indexOf('十');
        if (ten < 0) {
            return -1;
        }
        int tens = ten == 0 ? 1 : digits.indexOf(value.charAt(0));
        int ones = ten == value.length() - 1 ? 0 : digits.indexOf(value.charAt(ten + 1));
        return tens * 10 + ones;
    }

    static List<Integer> sizes(String question) {
        return SHOE_SIZE.matcher(question).results().map(m -> Integer.valueOf(m.group(1))).toList();
    }

    static boolean asksSizeExchange(String question) {
        String text = compact(question);
        return has(text, "换码", "换尺码")
                || text.contains("换货") && SHOE_SIZE.matcher(text).find()
                || text.matches(".*[0-9]{2}码(?:能|可以|想|要)?换成?[0-9]{2}码.*");
    }

    static boolean preservesSizeExchange(String question, String rewrite) {
        return !asksSizeExchange(question) || asksSizeExchange(rewrite) && sizes(question).equals(sizes(rewrite));
    }

    static boolean asksReturn(String text) {
        text = RefundTiming.normalizeTopic(text);
        return has(text, "退货", "退掉", "不合脚", "鞋小", "尺码", "不合适", "寄回", "能退吗", "可以退吗")
                || text.replace("怎么退款", "").replace("怎么退钱", "").contains("怎么退");
    }

    static boolean asksRefundSteps(String text) {
        return has(text, "退款", "退钱", "退回钱")
                && !mentionsRefundReceipt(text)
                && !has(text, "到账", "进度", "到哪", "原路", "退到", "多久", "何时", "时间", "几天", "提现", "成功");
    }

    private static boolean mentionsRefundReceipt(String text) {
        return has(text, "收到退款", "收到了退款") || RefundTiming.missingPayment(text);
    }

    static Delivery delivery(String text) {
        String status = compact(text);
        // A refund reaching the buyer is not a parcel reaching the buyer.
        if (mentionsRefundReceipt(status)) {
            return Delivery.UNKNOWN;
        }
        if (NOT_DELIVERED.matcher(status).find() || status.contains("签收前")) {
            return Delivery.BEFORE_RECEIPT;
        }
        if (has(status, "收到", "已收货", "签收", "收货了", "收货后")) {
            return Delivery.RECEIVED;
        }
        return SHIPPED.matcher(status).find() ? Delivery.BEFORE_RECEIPT : Delivery.UNKNOWN;
    }

    static boolean has(String text, String... terms) {
        for (String term : terms) {
            if (text.contains(term)) {
                return true;
            }
        }
        return false;
    }

    static String compact(String question) {
        return question.replaceAll("[\\s，,]", "");
    }

    private PolicyQuestion() {}
}
