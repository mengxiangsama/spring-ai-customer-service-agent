package io.github.mengxiangsama.support;

import java.util.regex.Pattern;

/** Complete only a short reply to a known policy question. Never concatenate the transcript. */
final class PolicyQuestion {
    private static final String DAY = "([0-9]{1,3}|[一二两三四五六七八九十]{1,3})";
    private static final Pattern DAY_REPLY = Pattern.compile(
            "(?:那|如果|要是|已经|现在|到了|是|签收后?|收货后?|收到后?)*第?" + DAY
                    + "[天日](?:了|呢|还能退吗|能退吗|怎么办|可以吗)*[?？。!！]*");
    private static final Pattern RECEIVED_DAY = Pattern.compile("(?:签收|收货|收到)(?:后|已经|的)*第?" + DAY + "[天日]");
    private static final Pattern ORDER_REPLY = Pattern.compile(
            "(?:我|这单|订单|商品|还|已经|刚|是)*(?:没发货|未发货|没发|发货了|已发货|未签收|没收到|未收到|已签收|签收|已收货|收货|收到货|收到了|已收到)"
                    + "(?:了|呢|怎么办|怎么退)*[?？。!！]*");

    static String complete(String question, String previous) {
        if (previous == null || previous.isBlank()) {
            return question;
        }
        String compact = compact(question);
        var day = DAY_REPLY.matcher(compact);
        if (day.matches() && asksReturn(previous)) {
            String product = previous.contains("鞋") ? "鞋子" : "商品";
            String reason = previous.contains("不合脚") ? "不合脚" : "";
            return product + reason + "，签收第" + day.group(1) + "天还能申请退货吗？";
        }
        if (ORDER_REPLY.matcher(compact).matches() && asksRefundSteps(previous)) {
            return compact.replaceAll("[?？。!！]+$", "") + "，怎么申请退款？";
        }
        return question;
    }

    static boolean needsDayContext(String question) {
        return DAY_REPLY.matcher(compact(question)).matches();
    }

    static int daySinceReceipt(String question) {
        var day = RECEIVED_DAY.matcher(compact(question));
        if (!day.find()) {
            return -1;
        }
        String value = day.group(1).replace('两', '二');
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

    static boolean asksReturn(String text) {
        return has(text, "退货", "退掉", "不合脚", "鞋小", "尺码", "不合适", "寄回", "能退吗", "可以退吗")
                || text.replace("怎么退款", "").replace("怎么退钱", "").contains("怎么退");
    }

    static boolean asksRefundSteps(String text) {
        return has(text, "退款", "退钱", "退回钱")
                && !has(text, "到账", "进度", "到哪", "原路", "退到", "多久", "何时", "时间", "几天", "提现", "成功");
    }

    static boolean received(String text) {
        return has(text, "收到", "已收货", "签收", "收货了", "收货后")
                && !has(text, "没收到", "未收到", "未签收", "没签收", "未收货", "没收货");
    }

    static boolean has(String text, String... terms) {
        for (String term : terms) {
            if (text.contains(term)) {
                return true;
            }
        }
        return false;
    }

    private static String compact(String question) {
        return question.replaceAll("[\\s，,]", "");
    }

    private PolicyQuestion() {}
}
