package io.github.mengxiangsama.support;

import java.util.regex.Pattern;

import static io.github.mengxiangsama.support.PolicyQuestion.compact;

/** Resolve the customer's starting point separately from the deadline in the retrieved policy. */
record ReturnWindow(Origin origin, String number) {
    enum Origin { NONE, RECEIPT, ORDER, UNSPECIFIED, UNCLEAR }

    private static final ReturnWindow NONE = new ReturnWindow(Origin.NONE, "");
    private static final ReturnWindow UNCLEAR = new ReturnWindow(Origin.UNCLEAR, "");
    private static final String DAYS = "(?:[0-9]{1,3}|[一二两三四五六七八九十]{1,3})";
    private static final String ORDER = "(?:下单|付款|支付|购买|发货)";
    private static final String TIME = "(?:(?<receipt>签收|收货|收到(?:了)?(?:货物|货|包裹|快递|商品|东西)?)"
            + "|(?<order>" + ORDER + "))?"
            + "(?:后|的|已经|已|了|才|刚好|正好|刚满|现在是|今天是){0,4}"
            + "(?<estimate>快要?|大约|约|将近|差不多|不到|不足|超过|至少|不满)?第?"
            + "(?<days>" + DAYS + ")[天日](?!之?内|无理由)(?<range>左右|上下|多|半)?";
    private static final Pattern INTERVAL = Pattern.compile(TIME);
    private static final Pattern DAY_REPLY = Pattern.compile(
            "(?:那|如果|要是|我|已经|现在|到了|今天是|其实是|是|刚才说错了){0,3}"
            + "(?:" + ORDER + "(?:已经|后)?第?" + DAYS + "天了?才?)?" + TIME
            + "了?(?:呢|怎么办|可以吗|还?(?:能不能|可以|能)退货?吗?)?[?？。!！]*");
    private static final Pattern CONFIRM_RECEIPT = Pattern.compile(
            "(?:我说的|指的)?是?(?:从|按)?(?:签收|收货|收到货)(?:后|算起|开始算|开始)?[。!！]*");

    static ReturnWindow read(String question) {
        var times = INTERVAL.matcher(compact(question));
        ReturnWindow result = NONE;
        while (times.find()) {
            if (times.group("estimate") != null || times.group("range") != null
                    || PolicyQuestion.parseNumber(times.group("days")) <= 0) {
                return UNCLEAR;
            }
            Origin start = times.group("receipt") != null ? Origin.RECEIPT
                    : times.group("order") != null ? Origin.ORDER : Origin.UNSPECIFIED;
            // “下单八天，收货两天” has one usable receipt day. Conflicting receipt days need clarification.
            if (result.origin == Origin.RECEIPT && start == Origin.ORDER) {
                continue;
            }
            if (result.origin != Origin.NONE && !(result.origin == Origin.ORDER && start == Origin.RECEIPT)) {
                return UNCLEAR;
            }
            result = new ReturnWindow(start, times.group("days"));
        }
        return result;
    }

    static boolean shortReply(String text) {
        return DAY_REPLY.matcher(compact(text)).matches();
    }

    boolean needsReceipt() {
        return origin != Origin.NONE && origin != Origin.RECEIPT;
    }

    static boolean mailingDeadline(String question) {
        return PolicyQuestion.has(question, "寄回", "寄出", "寄走", "寄件")
                && (INTERVAL.matcher(compact(question)).find()
                    || PolicyQuestion.has(question, "多久", "几天", "期限", "时限", "最晚", "什么时候", "天内"));
    }

    static String complete(String question, String previous) {
        boolean exchange = PolicyQuestion.asksSizeExchange(previous);
        boolean dayReply = shortReply(question);
        if (dayReply && previous.contains("无理由") && PolicyQuestion.asksReturn(previous)) {
            return "无理由退货，" + question;
        }
        if (dayReply && !PolicyQuestion.asksReturn(question)) {
            if (exchange) {
                var sizes = PolicyQuestion.sizes(previous);
                String pair = sizes.size() == 2 ? sizes.getFirst() + "码换成" + sizes.getLast() + "码，" : "";
                return pair + "换码，" + question;
            }
            if (mailingDeadline(previous)) {
                return "退货寄回期限，" + question;
            }
        }
        var delivery = PolicyQuestion.delivery(previous);
        if (exchange || delivery == PolicyQuestion.Delivery.BEFORE_RECEIPT) {
            return question;
        }
        boolean returns = PolicyQuestion.asksReturn(previous);
        boolean refund = !returns && PolicyQuestion.asksRefundSteps(previous);
        if (!refund && !returns) {
            return question;
        }
        ReturnWindow time;
        if (dayReply) {
            time = read(question);
            if (refund && delivery != PolicyQuestion.Delivery.RECEIVED && time.origin != Origin.RECEIPT) {
                return question;
            }
            if (time.origin == Origin.ORDER || time.origin == Origin.UNCLEAR
                    || time.origin == Origin.UNSPECIFIED && read(previous).needsReceipt()) {
                return "退货，" + question;
            }
        } else if (CONFIRM_RECEIPT.matcher(compact(question)).matches()) {
            time = read(previous);
            if (time.origin != Origin.UNSPECIFIED) {
                return question;
            }
        } else {
            return question;
        }
        String product = previous.contains("鞋") ? "鞋子" : "商品";
        String reason = previous.contains("不合脚") ? "不合脚" : "";
        return product + reason + "，签收第" + time.number + (refund ? "天怎么申请退款？" : "天还能申请退货吗？");
    }

    static boolean preservesQuestion(String original, String rewrite) {
        if (original.contains("无理由") != rewrite.contains("无理由")) {
            return false;
        }
        if (mailingDeadline(original) && !mailingDeadline(rewrite)) {
            return false;
        }
        if (!PolicyQuestion.asksReturn(original) && !PolicyQuestion.asksSizeExchange(original)
                && !PolicyQuestion.asksRefundSteps(original)) {
            return true;
        }
        var before = read(original);
        return before.origin == Origin.NONE || !before.needsReceipt() && before.equals(read(rewrite))
                && (!PolicyQuestion.asksReturn(original) || PolicyQuestion.asksReturn(rewrite))
                && (!PolicyQuestion.asksRefundSteps(original) || PolicyQuestion.asksRefundSteps(rewrite))
                && PolicyQuestion.delivery(original) == PolicyQuestion.delivery(rewrite);
    }
}
