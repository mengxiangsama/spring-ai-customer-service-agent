package io.github.mengxiangsama.support;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.ai.document.Document;

import static io.github.mengxiangsama.support.PolicyQuestion.has;

/** A vector hit is a candidate. Only passages supporting the requested fact enter the prompt. */
record PolicyEvidence(String status, String reply, List<Document> sources, List<Document> candidates) {
    static final String INSUFFICIENT = "INSUFFICIENT_EVIDENCE";
    private static final String CLARIFY = "NEEDS_CLARIFICATION";
    private static final String ANSWERED = "ANSWERED";
    private static final Pattern RETURN_WINDOW = Pattern.compile(
            "签收后\\s*(\\d{1,3})\\s*天内[^。！？\\r\\n]*?申请(?:售后|退货)");
    private static final Pattern MAILING_WINDOW = Pattern.compile(
            "(?:审核通过|批准|同意退货)后\\s*\\d+\\s*天内[^。！？]*?(?:寄回|寄出|寄件)");
    private static final Pattern PAYMENT_TIME = Pattern.compile("(?:即时到账|[0-9]+\\s*(?:个工作日|天|小时))");
    private static final Pattern CHANNEL_ESTIMATE = Pattern.compile(
            "通常(?:即时到账|需要\\s*\\d+(?:\\s*至\\s*\\d+)?\\s*(?:个工作日|天|小时))");
    private static final Pattern REFUND_DELAY = Pattern.compile(
            "若超过\\s*\\d+\\s*个工作日仍未到账[，,]请联系人工客服核查。?");
    private static final Pattern TRACKING_RULE = Pattern.compile(
            "若物流轨迹超过\\s*(\\d{1,4})\\s*小时未更新[，,]请联系人工客服核查。?");

    static PolicyEvidence evaluate(String question, List<Document> candidates) {
        boolean returns = PolicyQuestion.asksReturn(question);
        if ((ReturnWindow.shortReply(question) && !returns) || RefundTiming.shortReply(question)
                || TrackingDelay.shortReply(question)) {
            return clarify("请问您说的是签收后的退货期限，还是退款、物流等进度？请补充商品和具体情况。", candidates);
        }
        if (has(question, "提现", "取现", "提到银行卡")) {
            return select(candidates, line -> has(line, "提现", "取现"),
                    "现有店铺规则没有说明提现条件，无法确认能否提现。请联系人工客服核实。");
        }
        if (ReturnPostage.mentionsFee(question)) {
            return select(candidates, line -> ReturnPostage.supports(question, line),
                    ReturnPostage.missingEvidence(question));
        }

        if (PolicyQuestion.asksSizeExchange(question)) {
            return select(candidates, line -> has(line, "换码", "换尺码", "更换其他尺码"),
                    "现有店铺规则没有说明换码条件，请联系人工客服核实能否更换尺码。");
        }
        if (ReturnWindow.mailingDeadline(question)) {
            return select(candidates, line -> MAILING_WINDOW.matcher(line).find(),
                    "店铺资料没有列明退货申请后的寄回时限，请联系人工客服核实。");
        }
        if (returns && question.contains("无理由")) {
            return select(candidates, line -> line.contains("无理由"),
                    "店铺资料没有明确无理由退货的适用条件，请联系人工客服核实。");
        }
        var stage = RefundReview.read(question);
        if (stage != RefundReview.NONE) {
            return reviewEvidence(stage, question, candidates);
        }
        boolean arrival = RefundTiming.aboutArrival(question);
        List<String> channels = arrival ? RefundTiming.channels(question) : List.of();
        if (!returns && arrival) {
            String duration = RefundTiming.duration(question);
            if (duration.contains("自然日")) {
                return clarify("自然日不能直接按工作日计算。请确认退款是否成功，成功后过了几个工作日？", candidates);
            }
            if (!duration.isEmpty() && !duration.contains("工作日")) {
                return clarify("请确认退款是否已成功。您说的天数是自然日，还是退款成功后经过的工作日？", candidates);
            }
            if (!duration.isEmpty()) {
                return refundDelay(candidates, channels);
            }
        }
        boolean steps = !arrival && PolicyQuestion.asksRefundSteps(question);
        var delivery = PolicyQuestion.delivery(question);
        if ((returns || steps) && delivery == PolicyQuestion.Delivery.BEFORE_RECEIPT) {
            return insufficient("现有店铺规则没有说明签收前的退款办理流程，请联系人工客服核实。", candidates);
        }
        if (steps && !returns && delivery == PolicyQuestion.Delivery.UNKNOWN) {
            return clarify("请问商品还未发货、已发货但未签收，还是已经收到想退货？请先确认订单状态。", candidates);
        }

        boolean returnSteps = returns || steps;
        boolean payment = !steps && has(question, "退款", "钱退", "退钱", "到账", "原路退");
        if (returnSteps || payment) {
            var time = ReturnWindow.read(question);
            if (returnSteps && time.needsReceipt()) {
                return clarify("请确认商品是否已签收，并说明从签收起是第几天。下单、付款或发货时间不能代替签收时间。", candidates);
            }
            boolean datedReturn = returnSteps && time.origin() == ReturnWindow.Origin.RECEIPT;
            var supported = select(candidates, line ->
                    (returnSteps && has(line, "退货退款", "保持商品", "审核通过后", "定制商品"))
                    || (datedReturn && line.contains("申请退货") && RETURN_WINDOW.matcher(line).find())
                    || (payment && relevantPayment(line, channels)), SupportAgent.HANDOFF);
            if (!supported.coversChannels(channels)) {
                return missingChannel(candidates);
            }
            if (returnSteps && !datedReturn && !supported.supports(line -> line.contains("退货退款"))) {
                return insufficient(SupportAgent.HANDOFF, candidates);
            }
            if (payment && !supported.coversPayment(question)) {
                return insufficient(SupportAgent.HANDOFF, candidates);
            }
            if (datedReturn) {
                return checkWindow(PolicyQuestion.parseNumber(time.number()), supported);
            }
            return supported;
        }

        if (has(question, "破损", "坏了", "发错", "错发", "少了", "少件", "碎了")) {
            return select(candidates, line -> has(line, "外包装", "运单", "上传照片", "补发"), SupportAgent.HANDOFF);
        }
        if (has(question, "地址", "收件人", "收货地", "改址")) {
            return select(candidates, line -> has(line, "修改地址", "拦截", "完整地址"), SupportAgent.HANDOFF);
        }
        if (TrackingDelay.stalled(question)) {
            return trackingDelay(question, candidates);
        }
        boolean shipping = has(question, "物流", "快递", "到哪儿了");
        boolean dispatch = has(question, "什么时候发", "多久发", "何时发", "发货时效", "几时发")
                || (!shipping && question.contains("发货"));
        if (dispatch || shipping) {
            boolean tracking = shipping && (!dispatch || has(question, "查", "跟踪", "轨迹"));
            return select(candidates, line -> (dispatch && line.contains("现货商品"))
                    || (tracking && line.contains("查看物流")), SupportAgent.HANDOFF);
        }
        if (has(question, "开票", "发票", "票据", "抬头")) {
            return select(candidates, line -> has(line, "开票", "发票", "抬头"), SupportAgent.HANDOFF);
        }
        return insufficient(SupportAgent.HANDOFF, candidates);
    }

    private static PolicyEvidence trackingDelay(String question, List<Document> candidates) {
        var evidence = select(candidates, line -> TRACKING_RULE.matcher(line).matches()
                || (line.contains("查看物流") && line.contains("查询快递进度")), SupportAgent.HANDOFF);
        for (var source : evidence.sources()) {
            String body = source.getText().split("\\R", 2)[1];
            var rule = TRACKING_RULE.matcher(body);
            if (!rule.find()) {
                continue;
            }
            int limit = Integer.parseInt(rule.group(1));
            int hours = TrackingDelay.elapsedHours(question);
            String answer = body;
            if (hours > limit) {
                answer = rule.replaceFirst("按您提供的时长，物流轨迹已超过 " + limit + " 小时未更新，请联系人工客服核查。");
            } else if (hours >= 0) {
                answer = "按您提供的时长，尚未超过 " + limit + " 小时。" + body;
            }
            return new PolicyEvidence(ANSWERED, answer, List.of(source), candidates);
        }
        return insufficient("现有规则没有说明物流轨迹长时间未更新时如何处理，请联系人工客服核实。", candidates);
    }

    private static final Pattern REVIEW_WINDOW = Pattern.compile(
            "退款申请(?:通常)?在\\s*\\d+\\s*个工作日内完成审核。?");

    private static PolicyEvidence reviewEvidence(RefundReview stage, String question, List<Document> candidates) {
        String guidance = switch (stage) {
            case REVIEW -> "现有资料没有说明退款审核需要多久。";
            case APPROVED -> "仅凭审核通过无法确认退款是否成功或款项何时到账。";
            case REJECTED -> "现有资料无法确认退款被拒的具体原因，也没有说明如何申诉或重新申请。";
            case APPEAL -> "现有资料没有说明如何申诉、复核或重新申请退款。";
            case APPLICATION -> "现有资料没有说明从提交退款申请到款项到账需要多久。";
            case UNCONFIRMED -> "退款尚未确认成功，无法按到账时限判断进度。";
            case NONE -> throw new IllegalArgumentException("Expected a refund review question");
        };
        String fallback = guidance + "请联系人工客服核实。";
        if (stage == RefundReview.REVIEW && has(question, "多久", "几天", "多长时间")
                && !has(question, "到账", "收到钱", "成功")) {
            return select(candidates, line -> REVIEW_WINDOW.matcher(line).matches(), fallback);
        }
        return insufficient(fallback, candidates);
    }

    private static boolean relevantPayment(String line, List<String> requested) {
        var methods = RefundTiming.channels(line);
        if (methods.isEmpty()) {
            return has(line, "原路退回", "到账", "退款进度");
        }
        return (requested.isEmpty() || requested.containsAll(methods))
                && (has(line, "原路退回", "到账", "退款进度") || CHANNEL_ESTIMATE.matcher(line).find());
    }

    // A reminder to contact support after several days is not a payment estimate.
    private boolean coversChannels(List<String> requested) {
        return requested.stream().allMatch(method -> supports(body -> Arrays.stream(body.split("。"))
                .anyMatch(line -> RefundTiming.channels(line).equals(List.of(method))
                        && CHANNEL_ESTIMATE.matcher(line).find())));
    }

    private static PolicyEvidence missingChannel(List<Document> candidates) {
        return insufficient("现有资料未列明您所问支付方式的退款到账时限，请联系人工客服核实。", candidates);
    }

    private static PolicyEvidence refundDelay(List<Document> candidates, List<String> channels) {
        // Give the conditional guidance verbatim. A duration alone cannot prove a refund succeeded.
        var evidence = select(candidates, line -> relevantPayment(line, channels)
                && !line.contains("原路退回"), SupportAgent.HANDOFF);
        if (!evidence.coversChannels(channels)) {
            return missingChannel(candidates);
        }
        for (var source : evidence.sources()) {
            String body = source.getText().split("\\R", 2)[1];
            if (body.contains("退款进度") && REFUND_DELAY.matcher(body).find()
                    && RefundTiming.channels(body).containsAll(channels)) {
                return new PolicyEvidence(ANSWERED, body, List.of(source), candidates);
            }
        }
        return insufficient("现有规则没有说明这种情况下如何核查退款到账进度，请联系人工客服确认。", candidates);
    }

    private boolean supports(Predicate<String> fact) {
        return sources.stream().map(d -> d.getText().split("\\R", 2)[1]).anyMatch(fact);
    }

    private boolean coversPayment(String question) {
        if (has(question, "到哪", "退到", "原路") && !supports(body -> body.contains("原路退回"))) {
            return false;
        }
        if (has(question, "多久", "何时", "时间", "几天") && !supports(body -> PAYMENT_TIME.matcher(body).find())) {
            return false;
        }
        return !has(question, "进度", "查询") || supports(body -> body.contains("退款进度"));
    }

    private static PolicyEvidence checkWindow(int day, PolicyEvidence evidence) {
        for (Document source : evidence.sources) {
            var text = source.getText().split("\\R", 2);
            var match = RETURN_WINDOW.matcher(text[1]);
            if (match.find()) {
                int limit = Integer.parseInt(match.group(1));
                if (day <= limit) {
                    String answer = "按您提供的签收第 " + day + " 天计算，仍在规则列明的申请期限内。" + text[1];
                    return new PolicyEvidence(ANSWERED, answer, List.of(source), evidence.candidates);
                }
                String answer = "按「" + text[0] + "」，签收第 " + day + " 天已经超过规则列明的签收后 " + limit
                        + " 天内申请退货的范围。是否有例外，请联系人工客服核实。";
                return new PolicyEvidence(ANSWERED, answer, List.of(source), evidence.candidates);
            }
        }
        return insufficient("未找到签收后的退货期限，请联系人工客服核实。", evidence.candidates);
    }

    private static PolicyEvidence select(List<Document> candidates, Predicate<String> keep, String fallback) {
        var sources = new ArrayList<Document>();
        for (Document document : candidates) {
            String[] parts = document.getText().split("\\R", 2);
            String excerpt = Arrays.stream(parts[1].split("(?<=。)|\\R"))
                    .filter(keep).collect(Collectors.joining());
            if (!excerpt.isBlank()) {
                sources.add(document.mutate().text(parts[0] + "\n" + excerpt).build());
            }
        }
        return sources.isEmpty() ? insufficient(fallback, candidates)
                : new PolicyEvidence(ANSWERED, null, sources, candidates);
    }

    private static PolicyEvidence insufficient(String reply, List<Document> candidates) {
        return new PolicyEvidence(INSUFFICIENT, reply, List.of(), candidates);
    }

    private static PolicyEvidence clarify(String reply, List<Document> candidates) {
        return new PolicyEvidence(CLARIFY, reply, List.of(), candidates);
    }
}
