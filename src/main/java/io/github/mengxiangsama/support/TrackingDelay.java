package io.github.mengxiangsama.support;

import java.util.List;
import java.util.regex.Pattern;

import static io.github.mengxiangsama.support.PolicyQuestion.compact;
import static io.github.mengxiangsama.support.PolicyQuestion.has;

/** An interval without tracking updates is distinct from time since payment or delivery. */
final class TrackingDelay {
    private static final String STALLED = "(?:没(?:有)?|未|不|无)(?:再|新)?(?:更新|变化|动静|动|进展|消息)|停滞|卡住";
    private static final Pattern EVENT = Pattern.compile("(?<stall>" + STALLED + ")"
            + "|(?:已经|刚刚?|现在|已|又|终于|恢复)(?:更新|签收|有动静|动了)|更新了|签收了|恢复正常");
    private static final String NUMBER = "(?:[0-9]{1,4}|[一二两三四五六七八九十]{1,3})";
    private static final String UNIT = "(?:个?小时|天)";
    private static final Pattern INTERVAL = Pattern.compile(
            "(?:第|快要?|大约|约|差不多|将近|不超过|未超过|超过|不到|还不到|不足|至少|刚过|刚好|正好|刚满)?"
            + NUMBER + UNIT);
    private static final Pattern SHORT_REPLY = Pattern.compile(
            "(?:那|现在|已经|都|等了|过了|是|整整){0,3}(" + INTERVAL.pattern() + ")"
            + "了?(?:(?:还|仍然|仍)?(?:" + STALLED + "))?了?(?:呢|怎么办)?[?？。!！]*");
    private static final Pattern STALL_REPORT = Pattern.compile(
            "(?:那|这单|我的|我|是|指的是|物流轨迹|物流|轨迹|快递|包裹|怎么|为什么|一直|现在|已经|都|等了|过了){0,5}"
            + "(?:(" + INTERVAL.pattern() + ")了?)?(?:还|仍然|仍|一直)?(?:" + STALLED + ")"
            + "了?(?:呢|怎么办)?[?？。!！]*");
    // Only compare exact elapsed amounts. “第三天” and “快两天” are not completed durations.
    private static final Pattern ELAPSED = Pattern.compile(
            "(?:我的订单|我的|这单)?(?:物流轨迹|物流状态|物流|快递|快件|包裹)(?:已经|已|连续)?(?:正好|刚好|刚满)?"
            + "(" + NUMBER + ")(" + UNIT + ")了?(?:还|仍)?(?:" + STALLED + ").*");

    static boolean stalled(String text) {
        if (!has(text, "物流", "快递", "快件", "包裹", "运单", "轨迹")
                || has(text, "退款", "退货", "到账", "改址", "地址", "破损", "发票", "运费", "邮费", "快递费")) {
            return false;
        }
        var events = EVENT.matcher(compact(text));
        boolean stalled = false;
        while (events.find()) {
            stalled = events.group("stall") != null;
        }
        return stalled;
    }

    static boolean shortReply(String text) {
        return SHORT_REPLY.matcher(compact(text)).matches();
    }

    static String complete(String question) {
        var time = SHORT_REPLY.matcher(compact(question));
        return time.matches() ? "物流轨迹" + time.group(1) + "未更新，怎么办？" : question;
    }

    static String pendingInterval(String question) {
        var time = SHORT_REPLY.matcher(compact(question));
        return time.matches() ? time.group(1) : "";
    }

    static String orderFollowUp(String question, String pendingInterval) {
        var report = STALL_REPORT.matcher(compact(question));
        if (!report.matches()) {
            return "";
        }
        String time = report.group(1) != null ? report.group(1) : pendingInterval;
        return "物流轨迹" + time + "未更新，怎么办？";
    }

    // Never pass an order, its status or free-form customer notes to the retrieval model.
    static String policyQuery(String question) {
        String text = compact(question);
        var report = STALL_REPORT.matcher(text);
        String time = report.find() && report.group(1) != null && intervals(text).size() == 1
                ? report.group(1) : "";
        return "物流轨迹" + time + "未更新，怎么办？";
    }

    static boolean preservesQuestion(String original, String rewrite) {
        if (!stalled(original)) {
            return true;
        }
        return stalled(rewrite) && !has(rewrite, "发货时效", "付款后")
                && intervals(original).equals(intervals(rewrite));
    }

    private static List<String> intervals(String text) {
        return INTERVAL.matcher(compact(text)).results().map(match -> match.group()).toList();
    }

    static int elapsedHours(String question) {
        var elapsed = ELAPSED.matcher(compact(question));
        if (!elapsed.matches() || intervals(question).size() != 1) {
            return -1;
        }
        int amount = PolicyQuestion.parseNumber(elapsed.group(1));
        return elapsed.group(2).equals("天") ? amount * 24 : amount;
    }

    private TrackingDelay() {}
}
