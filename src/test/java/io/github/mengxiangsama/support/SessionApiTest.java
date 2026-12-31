package io.github.mengxiangsama.support;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "support.mode=demo", "support.top-k=3", "support.threshold=0.45"
})
class SessionApiTest {
    @LocalServerPort int port;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void rejectionFollowUpsStayInTheSameSessionUntilATopicSwitch() throws Exception {
        try (var a = customer(); var b = customer()) {
            ask(a, "我还没收到退款");
            for (String q : java.util.List.of("被拒了", "为什么被拒？", "怎么申诉？", "需要哪些材料？", "还能重新申请吗？")) {
                var reply = ask(a, q);
                assertThat(reply.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
                assertThat(reply.path("rewrittenQuery").asString()).contains("退款", "被拒", q);
                assertThat(reply.path("sources").size()).isZero();
                assertThat(reply.path("answer").asString()).contains("人工").doesNotContain("工作日", "已提交");
            }
            assertThat(ask(b, "怎么申诉？").path("rewrittenQuery").asString()).doesNotContain("退款", "被拒");
            assertThat(ask(a, "鞋子不合脚怎么退？").at("/sources/0/source").asString()).isEqualTo("returns.md");
            assertThat(ask(a, "怎么申诉？").path("rewrittenQuery").asString()).doesNotContain("退款", "被拒");
            ask(a, "退款被拒了");
            call(a, "session/reset", Map.of(), 200);
            assertThat(ask(a, "需要哪些材料？").path("rewrittenQuery").asString()).doesNotContain("退款", "被拒");
        }
    }

    @Test
    void reviewWaitIsScopedToTheCurrentRefundConversation() throws Exception {
        try (var a = customer(); var b = customer()) {
            ask(a, "退款多久到账？");
            ask(b, "银行卡退款成功后多久能到账？");
            var review = ask(a, "还在审核中");
            assertThat(review.path("rewrittenQuery").asString()).contains("退款", "审核中");
            var wait = ask(a, "四个工作日了");
            assertThat(wait.path("answer").asString()).contains("审核", "人工").doesNotContain("若超过");
            assertThat(wait.path("sources").size()).isZero();
            assertThat(ask(b, "四个工作日了").path("answer").asString()).contains("退款进度", "若超过");
            call(a, "session/reset", Map.of(), 200);
            assertThat(ask(a, "四个工作日了").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            ask(a, "DEMO-1002 退款进度");
            var policy = ask(a, "审核要多久？");
            assertThat(policy.path("rewrittenQuery").asString()).contains("退款", "审核").doesNotContain("DEMO", "1002");
            assertThat(policy.path("answer").asString()).contains("审核", "人工").doesNotContain("1 至 3");
        }
    }

    @Test
    void paymentMethodFollowsRefundTimingOnlyInTheSameConversation() throws Exception {
        try (var a = customer(); var b = customer()) {
            ask(a, "怎么退款？");
            ask(a, "已经收到了");
            ask(a, "那多久到账？");
            var bank = ask(a, "我是银行卡支付的");
            assertThat(bank.path("question").asString()).isEqualTo("我是银行卡支付的");
            assertThat(bank.path("rewrittenQuery").asString()).contains("退款", "银行卡", "到账");
            assertThat(bank.path("answer").asString()).contains("1 至 3 个工作日").doesNotContain("余额");
            assertThat(bank.at("/sources/0/source").asString()).isEqualTo("refund.md");
            assertThat(ask(b, "那银行卡呢？").path("sources").size()).isZero();
            assertThat(ask(a, "那微信支付呢？").path("sources").size()).isZero();
            assertThat(ask(a, "那余额呢？").path("answer").asString()).contains("即时到账").doesNotContain("银行卡");
            ask(a, "物流三天没更新");
            assertThat(ask(a, "那银行卡呢？").path("sources").size()).isZero();
            ask(a, "退款多久到账？");
            call(a, "session/reset", Map.of(), 200);
            assertThat(ask(a, "那余额呢？").path("sources").size()).isZero();
        }
    }

    @Test
    void aSingleRecommendationCarriesTheProductButNotAnAssumptionOfStock() throws Exception {
        try (var customer = customer()) {
            var card = ask(customer, "推荐一双适合慢跑的鞋");
            assertThat(card.at("/products/0/id").asString()).isEqualTo("shoe-1");
            assertThat(ask(customer, "多少钱？").path("answer").asString()).contains("云步轻跑鞋", "¥299");
            var sizes = ask(customer, "有 42 码吗？");
            assertThat(sizes.path("answer").asString()).contains("云步轻跑鞋", "不代表当前有货");
            assertThat(ask(customer, "那有现货吗？").path("answer").asString()).contains("42 码", "暂时缺货");
            var change = ask(customer, "那 41 码呢？");
            assertThat(change.path("answer").asString()).contains("云步轻跑鞋", "41 码", "有现货");
            assertThat(change.at("/sources/0/source").asString()).isEqualTo("catalog/demo/shoe-1");
            var custom = ask(customer, "这款定制款能退吗？");
            assertThat(custom.at("/sources/0/source").asString()).isEqualTo("catalog/demo/shoes-returns-2025-01-01");
            assertThat(custom.path("answer").asString()).contains("人工客服").doesNotContain("库存", "41 码");
        }
    }

    @Test
    void missingProductAndMissingSizeCanBeSuppliedInEitherOrder() throws Exception {
        try (var a = customer(); var b = customer()) {
            assertThat(ask(a, "山行徒步鞋有现货吗？").path("answer").asString()).contains("查询库存的尺码");
            assertThat(ask(b, "42 码有货吗？").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            var stock = ask(a, "42码");
            assertThat(stock.path("answer").asString()).contains("山行徒步鞋", "42 码", "有现货");
            assertThat(stock.path("question").asString()).isEqualTo("42码");
            assertThat(ask(b, "云步轻跑鞋").path("answer").asString()).contains("42 码", "暂时缺货");
            var missing = ask(a, "那41码呢？");
            assertThat(missing.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
            assertThat(missing.path("answer").asString()).contains("暂无", "人工客服").doesNotContain("暂时缺货");
            assertThat(ask(a, "有42码吗？").path("answer").asString()).contains("不代表当前有货");
            ask(b, "山行徒步鞋有库存吗？");
            assertThat(ask(b, "42").path("answer").asString()).contains("山行徒步鞋", "有现货");
        }
    }

    @Test
    void aNamedProductOverridesAnOldSelectionAndNewSelectionsDoNotInheritSizes() throws Exception {
        try (var customer = customer()) {
            var switched = call(customer, "ask", Map.of("question", "山行徒步鞋 42 码有货吗？", "productId", "shoe-1"), 200);
            assertThat(switched.at("/products/0/id").asString()).isEqualTo("shoe-2");
            var current = ask(customer, "这双还有货吗？");
            assertThat(current.path("answer").asString()).contains("山行徒步鞋", "有现货").doesNotContain("云步");
            var previous = call(customer, "ask", Map.of("question", "有现货吗？", "productId", "shoe-1"), 200);
            assertThat(previous.path("answer").asString()).contains("云步轻跑鞋", "查询库存的尺码");
            var size = call(customer, "ask", Map.of("question", "42码", "productId", "shoe-1"), 200);
            assertThat(size.path("answer").asString()).contains("云步轻跑鞋", "暂时缺货");
            var different = ask(customer, "山行徒步鞋有库存吗？");
            assertThat(different.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            var exact = call(customer, "ask", Map.of("question", "42码", "productId", "shoe-2"), 200);
            assertThat(exact.path("answer").asString()).contains("山行徒步鞋", "有现货");
        }
    }

    @Test
    void anotherStyleOrAnUnknownNameNeverUsesStockFromTheCurrentCard() throws Exception {
        try (var customer = customer()) {
            for (String text : java.util.List.of("另一双有现货吗？", "换一款，42码有货吗？", "飞鱼板鞋42码有货吗？",
                    "那跑鞋有货吗？", "还有别的款式有货吗？", "另一款多少钱？")) {
                ask(customer, "山行徒步鞋42码有货吗？");
                var reply = call(customer, "ask", Map.of("question", text, "productId", "shoe-2"), 200);
                assertThat(reply.path("status").asString()).as(text).isEqualTo("NEEDS_CLARIFICATION");
                assertThat(reply.path("sources").size()).isZero();
                assertThat(reply.path("answer").asString()).doesNotContain("山行", "有现货", "缺货", "¥");
            }
            ask(customer, "山行徒步鞋42码有货吗？");
            ask(customer, "另一双有现货吗？");
            assertThat(ask(customer, "云步轻跑鞋").path("answer").asString()).contains("查询库存的尺码");
        }
    }

    @Test
    void aProductChoiceCanConfirmOrCorrectTheRequestedSize() throws Exception {
        try (var customer = customer()) {
            ask(customer, "42 码有货吗？");
            assertThat(ask(customer, "就山行徒步鞋").path("answer").asString()).contains("42 码", "有现货");
            call(customer, "session/reset", Map.of(), 200);
            ask(customer, "42 码有货吗？");
            var revised = ask(customer, "选云步轻跑鞋 41 码");
            assertThat(revised.path("answer").asString()).contains("41 码", "有现货").doesNotContain("42 码");
            assertThat(ask(customer, "那山行徒步鞋呢？").at("/products/0/id").asString()).isEqualTo("shoe-2");
        }
    }

    @Test
    void exchangingAPurchasedSizeIsNotAStockLookup() throws Exception {
        try (var customer = customer()) {
            ask(customer, "云步轻跑鞋有库存吗？");
            var exchange = ask(customer, "我想换货，42码换41码");
            assertThat(exchange.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
            assertThat(exchange.path("answer").asString()).contains("换码", "人工客服").doesNotContain("现货", "选择一款");
            assertThat(exchange.path("sources").size()).isZero();
            assertThat(exchange.path("products").size()).isZero();
            assertThat(ask(customer, "41码").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
        }
    }

    @Test
    void aClearedAmbiguousOrUnrelatedSelectionCannotReviveStockContext() throws Exception {
        try (var customer = customer()) {
            ask(customer, "云步轻跑鞋有库存吗？");
            var clear = Map.of("question", "42码", "productId", "", "messageId", "clear");
            assertThat(call(customer, "ask", clear, 200).path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            call(customer, "ask", Map.of("question", "42码", "messageId", "clear"), 409);
            ask(customer, "云步轻跑鞋 42 码有货吗？");
            assertThat(ask(customer, "推荐一下鞋子").path("products").size()).isEqualTo(2);
            assertThat(ask(customer, "这双还有货吗？").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            ask(customer, "云步轻跑鞋有库存吗？");
            var policy = ask(customer, "鞋子不合脚怎么退？");
            assertThat(policy.at("/sources/0/source").asString()).isEqualTo("returns.md");
            assertThat(ask(customer, "那第八天呢？").path("answer").asString()).contains("超过", "例外");
            assertThat(ask(customer, "42码").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            ask(customer, "山行徒步鞋有库存吗？");
            call(customer, "session/reset", Map.of(), 200);
            assertThat(ask(customer, "42码").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
        }
    }

    @Test
    void aReceiptClarificationOnlyCompletesTheWaitingReturnQuestionInItsOwnSession() throws Exception {
        try (var a = customer(); var b = customer()) {
            var first = ask(a, "第八天还能退吗？");
            assertThat(first.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(first.path("answer").asString()).contains("签收");
            var resolved = ask(a, "是签收后");
            assertThat(resolved.path("question").asString()).isEqualTo("是签收后");
            assertThat(resolved.path("rewrittenQuery").asString()).contains("签收第八天", "退货");
            assertThat(resolved.path("answer").asString()).contains("超过", "7 天", "人工");
            assertThat(ask(b, "是签收后").path("answer").asString()).doesNotContain("超过", "第 8 天");
            ask(b, "鞋子不合脚怎么退？");
            assertThat(ask(b, "下单已经八天了").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(ask(b, "我收货才 3 天").path("answer").asString()).contains("第 3 天", "申请售后");
            ask(a, "第八天还能退吗？");
            call(a, "session/reset", Map.of(), 200);
            assertThat(ask(a, "是签收后").path("answer").asString()).doesNotContain("超过", "第 8 天");
        }
    }

    @Test
    void dayFollowUpsCannotTurnAnExchangeIntoAReturn() throws Exception {
        try (var customer = customer()) {
            ask(customer, "鞋子不合脚，42码能换成41码吗？");
            for (String turn : java.util.List.of("那第七天呢？", "那第八天呢？")) {
                var reply = ask(customer, turn);
                assertThat(reply.path("rewrittenQuery").asString()).contains("42码", "41码", "换码", turn);
                assertThat(reply.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
                assertThat(reply.path("answer").asString()).contains("换码", "人工").doesNotContain("申请售后", "超过");
                assertThat(reply.path("sources").size()).isZero();
            }
            var change = ask(customer, "签收第八天还能退吗？");
            assertThat(change.path("answer").asString()).contains("第 8 天", "超过").doesNotContain("换码");
            assertThat(change.at("/sources/0/source").asString()).isEqualTo("returns.md");
        }
    }

    @Test
    void clientsHaveSeparateHistoriesAndIndependentTickets() throws Exception {
        try (var a = customer(); var b = customer()) {
            ask(a, "鞋子不合脚，怎么退？");
            var answer = ask(a, "那第八天呢？");
            assertThat(answer.path("answer").asString()).contains("超过", "例外");
            assertThat(ask(b, "那第八天呢？").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(ask(a, "找真人").path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            String ticket = call(a, "desk", null, 200).at("/session/ticketId").asString();
            var action = Map.of("action", "ACCEPT", "ticketId", ticket);
            call(b, "desk/action", action, 409);
            call(a, "desk/action", action, 200);
            call(a, "desk/action", Map.of("action", "REPLY", "ticketId", ticket, "text", "请说明情况"), 200);
            assertThat(call(a, "session", null, 200).toString()).contains("请说明情况");
            assertThat(call(b, "session", null, 200).toString()).doesNotContain(ticket, "请说明情况");
            call(a, "session/reset", Map.of(), 200);
            assertThat(ask(a, "那第八天呢？").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
        }
    }

    @Test
    void privacyNoticesPreserveOnlyTheCurrentSessionsPolicyQuestion() throws Exception {
        try (var a = customer(); var b = customer()) {
            ask(a, "鞋子不合脚怎么退？");
            ask(b, "怎么退款？");
            for (String message : java.util.List.of("验证码 98 76 54", "地址是虚构市样例路12号",
                    "电话000 0000 0000，邮箱guest@example.invalid")) {
                var reply = ask(a, message);
                assertThat(reply.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
                assertThat(reply.path("rewrittenQuery").asString()).isEmpty();
                assertThat(reply.path("sources").size()).isZero();
            }
            var later = ask(a, "那第八天呢？");
            assertThat(later.path("answer").asString()).contains("第 8 天", "超过", "人工");
            assertThat(later.at("/sources/0/source").asString()).isEqualTo("returns.md");
            ask(b, "邮箱：guest@example.invalid");
            assertThat(ask(b, "已发货但未签收").path("answer").asString()).contains("签收前", "人工");
            call(a, "session/reset", Map.of(), 200);
            assertThat(ask(a, "那第八天呢？").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
        }
    }

    @Test
    void contactOnlyMessagesClearVerifiedOrderAndProductReferences() throws Exception {
        try (var c = customer()) {
            assertThat(ask(c, "查一下 DEMO-1001 的物流").path("answer").asString()).contains("运输中");
            ask(c, "手机号：000 0000 0000");
            assertThat(ask(c, "那退款呢？").path("answer").asString()).doesNotContain("未申请退款");
            ask(c, "山行徒步鞋有现货吗？");
            ask(c, "邮箱：guest@example.invalid");
            assertThat(ask(c, "42码有货吗？").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
        }
    }

    @Test
    void aMaskedNumberCannotSilentlySelectThePreviousOrder() throws Exception {
        try (var c = customer()) {
            ask(c, "DEMO-1001 物流");
            var next = ask(c, "000 0000 0000，那退款呢？");
            assertThat(next.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(next.path("answer").asString()).contains("演示单号").doesNotContain("未申请退款");
            assertThat(ask(c, "那退款呢？").path("answer").asString()).doesNotContain("未申请退款");
            var explicit = ask(c, "电话000 0000 0000，查 DEMO-1002 的退款进度");
            assertThat(explicit.path("answer").asString()).contains("审核中");
            ask(c, "查物流 DEMO-1001 24小时没更新");
            var delay = ask(c, "000 0000 0000，已经49小时了");
            assertThat(delay.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(delay.path("answer").asString()).doesNotContain("运输中", "已经超过");
        }
    }

    @Test
    void aPhoneNumberCannotReplaceThePostageQuestion() throws Exception {
        try (var c = customer()) {
            ask(c, "退货运费谁承担？");
            ask(c, "手机号码是000 0000 0000");
            var reason = ask(c, "鞋子不合脚，联系方式：000 0000 0000");
            assertThat(reason.path("rewrittenQuery").asString()).contains("鞋子不合脚", "运费").doesNotContain("[号码]");
            assertThat(reason.path("answer").asString()).contains("运费", "人工").doesNotContain("申请售后");
            assertThat(reason.path("sources").size()).isZero();
        }
    }

    @Test
    void codesDoNotBreakReceiptOrPaymentFollowUps() throws Exception {
        try (var a = customer()) {
            ask(a, "鞋子不合脚怎么退？");
            var follow = ask(a, "验证码 9 8 7 6 5 4，那第八天呢？");
            assertThat(follow.path("question").asString()).isEqualTo("[私密信息]，那第八天呢？");
            assertThat(follow.path("answer").asString()).contains("第 8 天", "超过", "人工");
            assertThat(follow.at("/sources/0/source").asString()).isEqualTo("returns.md");
            ask(a, "退款多久到账？");
            var bank = ask(a, "银行卡付的，校验码：９８７　６５４");
            assertThat(bank.path("answer").asString()).contains("1 至 3 个工作日").doesNotContain("余额");
            assertThat(bank.path("rewrittenQuery").asString()).doesNotContain("987", "654", "私密信息");
            var cancel = ask(a, "请转人工，验证码 98 76 54，先不转了");
            assertThat(cancel.path("answer").asString()).contains("未转接");
            assertThat(call(a, "session", null, 200).toString()).doesNotContain("987　654", "98 76 54", "9 8 7");
        }
    }

    @Test
    void aMaskedAddressIsNotAnAddressChangeRequest() throws Exception {
        try (var a = customer()) {
            String address = "收货地址：虚构市样例路12号，示例小区，三单元，乙室，";
            var fee = ask(a, address + "退货运费谁承担？");
            assertThat(fee.path("answer").asString()).contains("运费", "人工").doesNotContain("修改地址");
            assertThat(fee.path("sources").size()).isZero();
            var refund = ask(a, address + "怎么退款？");
            assertThat(refund.path("answer").asString()).contains("订单状态");
            assertThat(refund.path("rewrittenQuery").asString()).contains("退款").doesNotContain("地址");
            var changed = ask(a, "请转人工，" + address + "先不转了，怎么退款？");
            assertThat(changed.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(changed.path("rewrittenQuery").asString()).contains("退款").doesNotContain("地址");
            var shoes = ask(a, address + "鞋子不合脚怎么退？");
            assertThat(shoes.at("/sources/0/source").asString()).isEqualTo("returns.md");
            assertThat(ask(a, "那第八天呢？").path("answer").asString()).contains("超过", "7 天");
            var snapshot = call(a, "session", null, 200).toString();
            assertThat(snapshot).contains("[地址]", "鞋子不合脚").doesNotContain("样例路", "示例小区", "三单元", "乙室");
        }
    }

    @Test
    void addressFragmentsNeverBecomeCommandsOrUnmaskedNotes() throws Exception {
        try (var a = customer()) {
            String address = "地址是虚构市样例路12号，";
            var onlyAddress = ask(a, address + "三单元，甲室");
            assertThat(onlyAddress.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(onlyAddress.path("sources").size()).isZero();
            assertThat(onlyAddress.path("rewrittenQuery").asString()).isEmpty();
            var change = ask(a, address + "怎么改收货地址？");
            assertThat(change.at("/sources/0/source").asString()).isEqualTo("address.md");
            for (String text : java.util.List.of("人工客服大厦，转人工路，甲单元", "转人工，先别转了",
                    "如果退款被拒，请转人工申诉退款", "先不要转人工", "请转人工，别转人工了")) {
                var reply = ask(a, address + text);
                assertThat(reply.path("status").asString()).isNotEqualTo("HANDOFF_REQUESTED");
                assertThat(reply.toString()).doesNotContain("大厦", "转人工路", "甲单元", "样例路");
            }
            var conditional = ask(a, address + "如果送不到虚构小区甲栋，请转人工");
            assertThat(conditional.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(conditional.toString()).doesNotContain("虚构小区", "甲栋", "样例路");
            var retry = Map.of("messageId", "handoff", "question", address + "请转人工");
            assertThat(call(a, "ask", retry, 200).path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            call(a, "ask", Map.of("messageId", "handoff", "question", address + "不用转人工"), 409);
        }
    }

    @Test
    void realIdentifiersAreMaskedAndDemoOrdersAreReadOnly() throws Exception {
        try (var a = customer()) {
            String contact = "1" + "00".repeat(5);
            String order = "XY" + "9876".repeat(3);
            ask(a, "电话" + contact + " 订单号 " + order + "，地址是示例市测试路12号，怎么改？");
            var session = call(a, "session", null, 200).toString();
            assertThat(session).contains("[地址]", "[号码]", "[订单号]").doesNotContain(contact, order, "测试路");
            assertThat(ask(a, "订单号DEMO-1001的物流").path("answer").asString()).contains("运输中");
            assertThat(ask(a, "DEMO-1003订单状态").path("answer").asString()).doesNotContain("待付款");
        }
    }

    @Test
    void imageInputIsCheckedAndDemoNeverClaimsToSeeDamage() throws Exception {
        try (var a = customer()) {
            call(a, "ask", Map.of("question", "如图", "image", "data:image/png;base64,YWJj"), 400);
            var reply = call(a, "ask", Map.of("question", "如图", "image", TestPhoto.png()), 200);
            assertThat(reply.get("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(reply.get("answer").asString()).contains("无法识别");
            assertThat(call(a, "session", null, 200).toString()).doesNotContain("base64");
        }
    }

    @Test
    void approvedRulesAreLocalAndRemovable() throws Exception {
        try (var a = customer(); var b = customer()) {
            String q = "有礼盒包装吗？";
            var draft = Map.of("action", "DRAFT", "question", q, "answer", "模拟店铺提供礼盒选项。");
            String id = call(a, "desk/faq", draft, 200).at("/0/id").asString();
            call(a, "desk/faq", draft, 409);
            assertThat(ask(a, q).path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
            var publish = Map.of("action", "PUBLISH", "id", id);
            call(b, "desk/faq", publish, 409);
            call(a, "desk/faq", publish, 200);
            call(a, "session/reset", Map.of(), 200);
            assertThat(ask(a, q).path("answer").asString()).contains("礼盒选项");
            assertThat(ask(b, q).path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
            call(a, "desk/faq", Map.of("action", "REMOVE", "id", id), 200);
            assertThat(ask(a, q).path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
            call(a, "desk/faq", Map.of("action", "DRAFT", "question", "DEMO-1001 订单状态", "answer", "未知"), 400);
        }
    }

    @Test
    void orderFollowupsAreLocalAndCannotCrossSessions() throws Exception {
        try (var a = customer(); var b = customer()) {
            ask(a, "DEMO-1002 订单状态");
            assertThat(ask(a, "那退款呢？").path("answer").asString()).contains("退款申请审核中");
            assertThat(ask(b, "那退款呢？").path("answer").asString()).doesNotContain("退款申请审核中");
            ask(a, "DEMO-1003 订单状态");
            assertThat(ask(a, "那退款呢？").path("answer").asString()).doesNotContain("退款申请审核中");
        }
    }

    @Test
    void shippingLookupCanContinueWithAnExplicitDelayAndThenARefundQuery() throws Exception {
        try (var customer = customer()) {
            ask(customer, "查一下 demo-1001 的物流");
            var delay = ask(customer, "已经49小时没更新了");
            assertThat(delay.path("question").asString()).isEqualTo("已经49小时没更新了");
            assertThat(delay.path("answer").asString()).contains("运输中", "已超过 48 小时", "人工客服核查");
            assertThat(delay.path("rewrittenQuery").asString()).contains("物流", "49小时", "未更新")
                    .doesNotContain("1001", "运输中");
            assertThat(delay.at("/sources/0/source").asString()).isEqualTo("shipping.md");
            assertThat(ask(customer, "那退款呢？").path("answer").asString()).contains("未申请退款");
            assertThat(ask(customer, "已经49小时了").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
        }
    }

    @Test
    void aDurationIsOnlyBoundToAnExplicitStallInTheSameSession() throws Exception {
        try (var a = customer(); var b = customer()) {
            ask(a, "查一下 DEMO-1001 的物流");
            var bare = ask(a, "已经49小时了");
            assertThat(bare.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(bare.path("answer").asString()).doesNotContain("已超过", "丢件");
            var confirmed = ask(a, "是物流一直没更新");
            assertThat(confirmed.at("/sources/0/source").asString()).isEqualTo("shipping.md");
            assertThat(confirmed.path("answer").asString()).contains("运输中", "已超过 48 小时");
            assertThat(confirmed.path("rewrittenQuery").asString()).contains("49小时");
            assertThat(ask(a, "刚好48小时").path("answer").asString()).contains("尚未超过");
            assertThat(ask(a, "现在49小时了").path("answer").asString()).contains("已超过 48 小时");
            assertThat(ask(b, "已经49小时没更新了").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            call(a, "session/reset", Map.of(), 200);
            assertThat(ask(a, "已经49小时了").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
        }
    }

    @Test
    void newInformationReplacesOrCancelsAnUnconfirmedDuration() throws Exception {
        try (var customer = customer()) {
            ask(customer, "查 DEMO-1001 的物流");
            ask(customer, "三天了");
            var corrected = ask(customer, "我已经24小时没更新了");
            assertThat(corrected.path("answer").asString()).contains("尚未超过 48 小时");
            assertThat(corrected.path("rewrittenQuery").asString()).contains("24小时").doesNotContain("三天");
            assertThat(ask(customer, "那现在到哪了？").path("answer").asString()).contains("运输中");
            ask(customer, "已经49小时了");
            ask(customer, "指的是下单时间");
            assertThat(ask(customer, "一直没动").path("answer").asString()).doesNotContain("已超过", "运输中");
        }
    }

    @Test
    void aNewOrUnverifiedOrderNeverReusesThePreviousShipment() throws Exception {
        try (var customer = customer()) {
            var first = ask(customer, "DEMO-1001 物流一直没更新");
            assertThat(first.path("answer").asString()).contains("运输中", "查看物流");
            assertThat(ask(customer, "已经49小时了").path("answer").asString()).contains("已超过 48 小时");
            ask(customer, "DEMO-1002 物流");
            var delivered = ask(customer, "已经49小时没更新了");
            assertThat(delivered.path("answer").asString()).contains("已签收", "核实").doesNotContain("运输中", "已超过");
            assertThat(delivered.path("sources").size()).isZero();
            assertThat(ask(customer, "那退款呢？").path("answer").asString()).contains("审核中");

            for (String invalid : java.util.List.of("DEMO-1003", "DEMO-1004", "DEMO-1001 和 DEMO-1002",
                    "XDEMO-1001 和 DEMO-1002", "订单号XDEMO-1001 和 DEMO-1002", "DEMO-1002 和 DEMO-10010")) {
                ask(customer, "查 DEMO-1001 的物流");
                var rejected = ask(customer, invalid + " 的物流一直没更新");
                assertThat(rejected.path("status").asString()).isNotEqualTo("ANSWERED");
                assertThat(rejected.path("rewrittenQuery").asString()).isEmpty();
                assertThat(rejected.path("sources").size()).isZero();
                var next = ask(customer, "那退款呢？");
                assertThat(next.path("answer").asString()).doesNotContain("未申请退款", "审核中");
            }
        }
    }

    @Test
    void aStalledParcelGetsPolicyGuidanceButOrderQueriesStillUseTheLocalTool() throws Exception {
        try (var a = customer(); var b = customer()) {
            var first = ask(a, "我的快递一直没动");
            assertThat(first.at("/sources/0/source").asString()).isEqualTo("shipping.md");
            assertThat(ask(a, "已经49小时了").path("answer").asString()).contains("已超过 48 小时");
            assertThat(ask(b, "已经49小时了").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            call(a, "session/reset", Map.of(), 200);
            assertThat(ask(a, "已经49小时了").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(ask(a, "我的快递到哪了").path("answer").asString()).contains("演示单号");
            assertThat(ask(a, "我的物流没更新，帮我查一下").path("answer").asString()).contains("演示单号");
            assertThat(ask(a, "我的快递没更新，现在在哪？").path("answer").asString()).contains("演示单号");
            assertThat(ask(a, "我的快递没更新，在哪里查看物流？").path("answer").asString()).contains("查看物流");
            assertThat(ask(a, "这单物流状态三天没更新").path("answer").asString()).contains("人工客服核查");
            assertThat(ask(a, "物流没更新，帮我查一下").path("answer").asString()).contains("演示单号");
            assertThat(ask(a, "DEMO-1001 的物流怎么没更新").path("answer").asString()).contains("运输中");
            var denied = ask(a, "DEMO-1003 的物流怎么没更新");
            assertThat(denied.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
            assertThat(denied.path("rewrittenQuery").asString()).isEmpty();
            assertThat(denied.path("sources").size()).isZero();
        }
    }

    @Test
    void elapsedRefundTimeIsLocalToOneConversation() throws Exception {
        try (var a = customer(); var b = customer()) {
            ask(a, "银行卡退货退款多久到账？");
            var days = ask(a, "已经四天了");
            assertThat(days.path("answer").asString()).contains("自然日", "工作日").doesNotContain("签收");
            var clarified = ask(a, "是工作日");
            assertThat(clarified.path("rewrittenQuery").asString()).contains("银行卡", "退款", "四个工作日");
            assertThat(clarified.at("/sources/0/source").asString()).isEqualTo("refund.md");
            assertThat(ask(b, "四个工作日了").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            call(a, "session/reset", Map.of(), 200);
            var reset = ask(a, "四个工作日了");
            assertThat(reset.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(reset.path("rewrittenQuery").asString()).doesNotContain("银行卡", "退款");
        }
    }

    @Test
    void refundFollowUpsUseTheLatestDeliveryState() throws Exception {
        try (var customer = customer()) {
            assertThat(ask(customer, "怎么退款？").path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            var pending = ask(customer, "已发货但未签收");
            assertThat(pending.path("rewrittenQuery").asString()).contains("未签收", "退款");
            assertThat(pending.path("sources").size()).isZero();
            assertThat(pending.path("answer").asString()).contains("人工").doesNotContain("寄回");
            var received = ask(customer, "已经收到了");
            assertThat(received.at("/sources/0/source").asString()).isEqualTo("returns.md");
            assertThat(ask(customer, "那第八天呢？").path("answer").asString()).contains("超过", "例外");
        }
    }

    @Test
    void aReturnReasonOnlyContinuesTheFeeQuestionInTheSameConversation() throws Exception {
        try (var a = customer(); var b = customer()) {
            assertThat(ask(a, "退货运费谁承担？").path("answer").asString()).contains("退货原因");
            var fees = ask(a, "鞋子不合脚");
            assertThat(fees.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
            assertThat(fees.path("rewrittenQuery").asString()).contains("鞋子不合脚", "退货运费");
            assertThat(fees.path("sources").size()).isZero();
            assertThat(fees.path("answer").asString()).contains("运费", "人工").doesNotContain("请说明退货原因");
            assertThat(ask(b, "鞋子不合脚").at("/sources/0/source").asString()).isEqualTo("returns.md");
            assertThat(ask(a, "鞋子不合脚怎么退？").at("/sources/0/source").asString()).isEqualTo("returns.md");
            assertThat(ask(a, "那第八天呢？").path("answer").asString()).contains("超过", "例外");
        }
    }

    @Test
    void questionsAboutTheQueueNeverUseBankRefundTimesOrOpenTickets() throws Exception {
        try (var customer = customer()) {
            for (String question : java.util.List.of("转人工查退款进度要多久？", "转人工查退款进度，要等多久？",
                    "请问转人工查退款进度，收费吗？", "转人工核实订单号 DEMO-1002 的退款进度要收费吗？")) {
                var result = ask(customer, question);
                assertThat(result.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
                assertThat(result.path("answer").asString()).contains("人工", "无法确认").doesNotContain("工作日", "审核中");
                assertThat(result.path("sources").size()).isZero();
                assertThat(result.path("rewrittenQuery").asString()).isEmpty();
            }
            var cancelled = ask(customer, "请帮我转人工查退款进度，我先不转了");
            assertThat(cancelled.path("answer").asString()).contains("未转接").doesNotContain("工作日");
            assertThat(call(customer, "desk", null, 200).at("/stats/handoffs").asInt()).isZero();
        }
    }

    @Test
    void aCorrectionCanKeepAnOrderLookupWithTheBotOrSendItToTheDesk() throws Exception {
        try (var customer = customer()) {
            var lookup = ask(customer, "请转人工，不要转了，先帮我查一下 DEMO-1001 的物流");
            assertThat(lookup.path("answer").asString()).contains("运输中");
            var before = call(customer, "desk", null, 200);
            assertThat(before.at("/session/state").asString()).isEqualTo("BOT");
            assertThat(before.at("/stats/handoffs").asInt()).isZero();

            String text = "先不转了，还是请转人工核实 DEMO-1002 的退款进度";
            var request = Map.of("messageId", "transfer", "question", text);
            var reply = call(customer, "ask", request, 200);
            assertThat(reply.path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            assertThat(reply.path("answer").asString()).doesNotContain("审核中", "未申请退款");
            assertThat(reply.path("sources").size()).isZero();
            call(customer, "ask", request, 200);
            var desk = call(customer, "desk", null, 200);
            assertThat(desk.at("/session/state").asString()).isEqualTo("WAITING");
            assertThat(desk.at("/stats/handoffs").asInt()).isOne();
            assertThat(desk.at("/stats/questions").asInt()).isOne();
            assertThat(desk.at("/session/messages").valueStream()
                    .filter(message -> message.path("text").asString().equals(text)).count()).isOne();
        }
    }

    @Test
    void handoffWordsInFollowUpsNeverHideCustomerMessagesFromTheDesk() throws Exception {
        try (var customer = customer()) {
            var logistics = ask(customer, "不转人工，帮我查一下 DEMO-1001 的物流");
            assertThat(logistics.path("answer").asString()).contains("运输中");
            ask(customer, "请转人工");
            String ticket = call(customer, "session", null, 200).path("ticketId").asString();
            var waiting = Map.of("messageId", "waiting", "question", "请转人工，还有一个包裹破损了");
            var human = Map.of("messageId", "human", "question", "我已联系人工，请核实外包装破损");
            assertThat(call(customer, "ask", waiting, 200).path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            call(customer, "desk/action", Map.of("action", "ACCEPT", "ticketId", ticket), 200);
            assertThat(call(customer, "ask", human, 200).path("status").asString()).isEqualTo("HUMAN");
            for (var retry : java.util.List.of(waiting, human)) {
                assertThat(call(customer, "ask", retry, 200).path("status").asString()).isEqualTo("HUMAN");
            }
            call(customer, "ask", Map.of("messageId", "waiting", "question", "改过的留言"), 409);
            var desk = call(customer, "desk", null, 200);
            assertThat(desk.at("/session/ticketId").asString()).isEqualTo(ticket);
            assertThat(desk.at("/stats/handoffs").asInt()).isOne();
            assertThat(desk.at("/stats/questions").asInt()).isOne();
            assertThat(desk.at("/session/messages").valueStream()
                    .filter(message -> message.path("role").asString().equals("customer"))
                    .map(message -> message.path("text").asString()).toList())
                    .containsExactly("不转人工，帮我查一下 DEMO-1001 的物流", "请转人工",
                            waiting.get("question"), human.get("question"));
        }
    }

    private HttpClient customer() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    }

    private JsonNode ask(HttpClient client, String text) throws Exception {
        return call(client, "ask", Map.of("messageId", UUID.randomUUID().toString(), "question", text), 200);
    }

    private JsonNode call(HttpClient client, String endpoint, Object body, int expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/" + endpoint))
                .timeout(Duration.ofSeconds(8));
        if (body != null) {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        }
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(expected);
        return json.readTree(response.body());
    }
}
