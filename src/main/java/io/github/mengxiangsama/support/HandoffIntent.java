package io.github.mengxiangsama.support;

import java.util.regex.Pattern;

/** Decide locally, before an order lookup, image classification or model call. */
enum HandoffIntent {
    OTHER, TRANSFER, CONFIRM_TRANSFER, WITHDRAWN, SERVICE_INFO;

    private static final Pattern CLAUSE = Pattern.compile("[，,。！？!?；;\\r\\n]+");
    private static final Pattern REFUSAL = Pattern.compile(
            "(?:不要|不用|不想|不需要|别|无需|取消|不转).{0,6}(?:人工|真人)");
    private static final Pattern WITHDRAW = Pattern.compile(
            "(?:算了)?(?:请|还是)?我?(?:暂时)?先?(?:算了|不用了|不要了|不必了|取消(?:转接)?"
            + "|(?:不|别|不用|不要|无需)转接?(?:人工|真人)?了?)(?:吧|谢谢)?");
    private static final Pattern NEED_QUESTION = Pattern.compile("(?:请问)?我?需要.*吗");
    private static final Pattern SERVICE_QUESTION = Pattern.compile(
            "(?:要|需要|会)?(?:收费|怎么收费|多少钱|等多久|等多长时间|排队(?:多久)?|多久能接入|多久)(?:吗|呢)?$");

    // Some customers omit the comma between a problem and a direct request.
    private static final String DENIAL = "(?:被拒绝?|被?驳回|审核未通过|审核没通过|审核失败)";
    private static final String REFUND_DENIAL = "(?:我的|这笔|这单)?(?:退货)?退款(?:申请|审核)?" + DENIAL + "了?";
    private static final String IF = "(?:如果|假如|要是|万一)";
    private static final Pattern IF_CLAUSE = Pattern.compile(IF + ".+");
    private static final String WHEN = "(?:明天|后天|到时候|(?:超过|再等)?[0-9一二三四五六七八九十两]{1,3}(?:个?工作日|天|小时)后?)?";
    // Keep this closed vocabulary: safeClause also uses it inside a masked address.
    private static final Pattern CONDITIONAL = Pattern.compile(
            IF + WHEN + "(?:" + REFUND_DENIAL
            + "|(?:我的|这单|这笔)?(?:退款|订单|快递|物流|包裹|商品)?" + WHEN + "(?:一直|还是|还|仍然|仍)?"
            + "(?:没|没有|未)(?:到账|收到货?|更新|发货|解决|通过))(?:的话)?");
    private static final Pattern ISSUE = Pattern.compile(
            "^(?:我?不要机器人|" + REFUND_DENIAL + "|(?:我的|这单|这笔)?(?:退款|订单|快递|物流|包裹|鞋子|商品)"
            + "(?:一直|还是|还)?(?:没到账|未到账|没收到|没更新|没发货|破损了?|不合脚(?:怎么退)?))"
            + "(?=请|麻烦|帮我|我要|我想|给我)");
    private static final Pattern REQUEST = Pattern.compile(
            "(?:你好|您好|那就|还是|现在|马上|请问)?"
            + "(?<appeal>(?:能不能|可不可以|能否|可以|能|我想要?|我要|我需要|我希望|需要|想要?)?"
            + "(?:麻烦[你您]?|请[你您]?)?(?:给我|帮我|为我)?)"
            + "(?<verb>转接?(?:到|给)?|接通|联系|换|找|叫|接入)?(?:一个|一位|个|位|一下|下)?"
            + "(?:人工|真人)(?:客服|服务|坐席|专员)?(?<detail>.*)");
    private static final String END = "(?:可以吗|行吗|好吗|吧|吗|呢|谢谢)?";
    private static final Pattern SHORT_REQUEST = Pattern.compile(
            "(?:(?:帮我|来)?(?:处理|帮忙|解决|协助|接入|咨询|投诉)(?:一下|下)?(?:退款|退货|售后)?)?" + END);
    // Require a transfer verb and limit the task so questions about staff or wait times stay with the bot.
    private static final String ORDER = "(?:订单号?)?(?:(?i:DEMO-\\d{4})|\\[订单号\\])?的?";
    private static final String ISSUE_DETAIL = "(?:为什么)?(?:还|一直)?(?:没|未)(?:到账|更新|发货|收到)(?:的原因)?";
    private static final Pattern APPEAL_TASK = Pattern.compile(
            "(?:帮我|给我|为我|来)?(?:帮忙|协助)?(?:申诉|复核)(?:一下|下)?(?:我的|这笔)?"
            + "(?:退款(?:申请|审核|被拒问题)?)?" + END);
    private static final Pattern SERVICE_TASK = Pattern.compile(
            "(?:帮我|给我|为我|来)?(?:帮忙|协助)?"
            + "(?:查(?:看|询)?|看看?|核实|核查|处理|解决|咨询|跟进|投诉|审核|取消(?=(?:我的?|这笔|这单)?(?:订单|退款|退货|售后)))"
            + "(?:一下|下)?(?:为什么)?(?:我的?|这笔|这单)?" + ORDER
            + "(?:商品|售后|退货|退换货|换货|退款|运费|物流|快递|包裹|发货|到账){0,3}"
            + "(?:进度|状态|情况|问题|记录|详情|原因|申请|" + ISSUE_DETAIL
            + "|(?:申请)?(?:为什么)?" + DENIAL + "(?:的?(?:原因|问题))?)?" + END);

    // Only complete, known phrases can survive inside a masked address. REFUSAL is
    // intentionally broader, so never copy the arbitrary text it can match.
    static String safeClause(String clause) {
        if (CLAUSE.matcher(clause).find()) {
            return "";
        }
        if (WITHDRAW.matcher(clause).matches() || CONDITIONAL.matcher(clause).matches()
                || SERVICE_QUESTION.matcher(clause).matches() || detect(clause) != OTHER) {
            return clause;
        }
        // An unknown condition must not disappear and turn the next clause into a command.
        if (IF_CLAUSE.matcher(clause).matches()) {
            return "如果[条件]";
        }
        return REFUSAL.matcher(clause).find() ? "不转人工" : "";
    }

    static HandoffIntent detect(String question) {
        // Only the matching copy is normalized. Keep the masked original for the desk.
        String[] clauses = CLAUSE.splitAsStream(question.replaceAll("\\h+", ""))
                .filter(part -> !part.isEmpty()).toArray(String[]::new);
        boolean withdrawn = false;
        for (int i = clauses.length - 1; i >= 0; i--) {
            String clause = ISSUE.matcher(clauses[i]).replaceFirst("");
            if (WITHDRAW.matcher(clause).matches()) {
                // A subsequent business question still needs normal routing.
                if (i != clauses.length - 1 && !withdrawn) {
                    return OTHER;
                }
                withdrawn = true;
                continue;
            }
            if (REFUSAL.matcher(clause).find()) {
                return OTHER;
            }
            var condition = CONDITIONAL.matcher(clause);
            boolean inline = condition.lookingAt();
            boolean conditional = inline || i > 0 && IF_CLAUSE.matcher(clauses[i - 1]).matches();
            if (conditional) {
                clause = clause.substring(inline ? condition.end() : 0).replaceFirst("^就", "");
            }
            var suffix = SERVICE_QUESTION.matcher(clause);
            boolean inquiry = suffix.find();
            if (inquiry) {
                clause = clause.substring(0, suffix.start());
            }
            var request = REQUEST.matcher(clause);
            if (!request.matches() || NEED_QUESTION.matcher(clause).matches()) {
                continue;
            }
            boolean direct = !request.group("appeal").isEmpty();
            String detail = request.group("detail");
            boolean withTask = request.group("verb") != null
                    && (SERVICE_TASK.matcher(detail).matches() || APPEAL_TASK.matcher(detail).matches())
                    && (direct || !detail.endsWith("吗") || detail.endsWith("可以吗"));
            if (!SHORT_REQUEST.matcher(detail).matches() && !withTask) {
                continue;
            }
            if (withdrawn) {
                return WITHDRAWN;
            }
            // “转人工查退款，要等多久？” asks about the service. “请帮我转人工，要等多久？” also asks to join.
            boolean asksNext = i + 1 < clauses.length && SERVICE_QUESTION.matcher(clauses[i + 1]).matches();
            if (inquiry || !direct && asksNext) {
                return SERVICE_INFO;
            }
            return conditional ? CONFIRM_TRANSFER : TRANSFER;
        }
        return OTHER;
    }
}
