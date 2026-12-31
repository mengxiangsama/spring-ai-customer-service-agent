package io.github.mengxiangsama.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
class OpenAiIntegrationTest {

    private static final String QUESTION = "鞋小了，能寄回去吗？";
    private static final String REWRITE = "鞋类尺码偏小 退货申请时限与寄回流程";
    private static final String POLICY = "签收后 7 天内";
    private static final String UNRECEIVED = "没有收到货，怎么退款？";
    private static final String UNKNOWN = "你们能代订酒店吗？";
    private static final String ANSWER = "请在签收后 7 天内从订单页面申请退货。";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> calls = new CopyOnWriteArrayList<>();
    private static HttpServer provider;

    @DynamicPropertySource
    static void startProvider(DynamicPropertyRegistry properties) throws IOException {
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/embeddings", OpenAiIntegrationTest::embed);
        provider.createContext("/v1/chat/completions", OpenAiIntegrationTest::chat);
        provider.start();
        properties.add("support.mode", () -> "openai");
        String localToken = UUID.randomUUID().toString();
        properties.add("support.api-key", () -> localToken);
        properties.add("support.threshold", () -> "0.45");
        properties.add("support.top-k", () -> "3");
        properties.add("support.base-url", () -> "http://127.0.0.1:" + provider.getAddress().getPort() + "/v1");
    }

    @AfterAll
    static void stopProvider() {
        if (provider != null) {
            provider.stop(0);
        }
    }

    @BeforeEach
    void isolateQuestion() {
        calls.clear();
    }

    private static JsonNode ask(int port, String question) throws Exception {
        return ask(port, Map.of("question", question));
    }

    private static JsonNode ask(int port, Map<String,String> body) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return ask(client, port, body);
        }
    }

    private static JsonNode ask(HttpClient client, int port, Map<String,String> body) throws Exception {
        return call(client, port, "ask", body);
    }

    private static JsonNode call(HttpClient client, int port, String path, Map<String,String> body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/" + path))
                .timeout(Duration.ofSeconds(15));
        if (body != null) {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        }
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    @Test
    void rewritingAnAppealAsPaymentTimingCannotIntroduceAnEstimate(@LocalServerPort int port) throws Exception {
        String question = "银行卡退款被拒后怎么申诉？";
        var result = ask(port, question);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(question),
                embedding -> assertThat(embedding).isEqualTo(question));
        assertThat(result.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(result.path("sources").size()).isZero();
        assertThat(result.path("answer").asString()).contains("申诉", "人工").doesNotContain("工作日", "已提交");
    }

    @Test
    void onlyTheRefundQuestionSurvivesAMultipartAddress(@LocalServerPort int port) throws Exception {
        String question = "银行卡退款多久到账？";
        var result = ask(port, "收货地址：虚构市样例路12号，示例小区，三单元，乙室，" + question);
        assertThat(calls).hasSize(3).allSatisfy(payload -> assertThat(payload)
                .doesNotContain("样例路", "示例小区", "三单元", "乙室", "[地址]"));
        assertThat(calls.get(1)).isEqualTo(question);
        assertThat(result.at("/sources/0/source").asString()).isEqualTo("refund.md");
        assertThat(result.path("answer").asString()).contains("1 至 3 个工作日").doesNotContain("修改地址");
    }

    @Test
    void addressMaskingKeepsTheLastHandoffDecisionWithoutCallingModels(@LocalServerPort int port) throws Exception {
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()) {
            String address = "地址是虚构市样例路12号，三单元，示例房间";
            var cancel = ask(client, port, Map.of("question", "请转人工，" + address + "，算了不用了"));
            assertThat(cancel.path("answer").asString()).contains("未转接");
            var inquiry = ask(client, port, Map.of("question", address + "，转人工查退款进度，要等多久？"));
            assertThat(inquiry.path("answer").asString()).contains("排队");
            var transfer = ask(client, port, Map.of("question", address + "，请转人工帮我申诉退款", "image", TestPhoto.png()));
            assertThat(transfer.path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            assertThat(transfer.path("question").asString()).isEqualTo("[地址]，请转人工帮我申诉退款");
            var session = call(client, port, "session", null);
            assertThat(session.toString()).doesNotContain("样例路", "三单元", "示例房间", "base64");
            call(client, port, "desk/action", Map.of("action", "ACCEPT", "ticketId", session.path("ticketId").asString()));
            assertThat(ask(client, port, Map.of("question", "怎么退款？")).path("status").asString()).isEqualTo("HUMAN");
            assertThat(calls).isEmpty();
        }
    }

    @Test
    void aConditionalTransferWaitsForConfirmationBeforeOpeningATicket(@LocalServerPort int port) throws Exception {
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()) {
            var reply = ask(client, port, Map.of("question", "如果退款没到账，请帮我转人工", "image", TestPhoto.png()));
            assertThat(reply.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(reply.path("rewrittenQuery").asString()).isEmpty();
            var transfer = ask(client, port, Map.of("question", "退款没到账，请帮我转人工"));
            assertThat(transfer.path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            assertThat(calls).isEmpty();
        }
    }

    @Test
    void aRefundAppealReachesTheDeskWithoutAnyModelCall(@LocalServerPort int port) throws Exception {
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()) {
            var inquiry = ask(client, port, Map.of("question", "转人工申诉退款要等多久？"));
            assertThat(inquiry.path("answer").asString()).contains("排队").doesNotContain("工作日");
            var cancel = ask(client, port, Map.of("question", "请转人工申诉退款，算了不用了"));
            assertThat(cancel.path("answer").asString()).contains("未转接");
            String order = "AB" + "4321".repeat(3);
            var transfer = ask(client, port, Map.of("question", "请转人工查一下订单号" + order + "的退款被拒原因",
                    "image", TestPhoto.png()));
            assertThat(transfer.path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            assertThat(transfer.path("rewrittenQuery").asString()).isEmpty();
            var session = call(client, port, "session", null);
            assertThat(session.toString()).contains("[订单号]的退款被拒原因").doesNotContain(order, "base64");
            call(client, port, "desk/action", Map.of("action", "ACCEPT", "ticketId", session.path("ticketId").asString()));
            var follow = ask(client, port, Map.of("question", "怎么申诉？"));
            assertThat(follow.path("status").asString()).isEqualTo("HUMAN");
            assertThat(calls).isEmpty();
        }
    }

    @Test
    void aHandoffWithDetailsSkipsVisionRewriteRetrievalAndGeneration(@LocalServerPort int port) throws Exception {
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()) {
            String order = "AB" + "1234".repeat(3);
            var transfer = ask(client, port, Map.of("question", "请帮我转人工查一下订单号" + order + "的退款进度",
                    "image", TestPhoto.png()));
            assertThat(transfer.path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            assertThat(transfer.path("question").asString()).isEqualTo("请帮我转人工查一下[订单号]的退款进度");
            assertThat(transfer.path("rewrittenQuery").asString()).isEmpty();
            assertThat(transfer.path("sources").size()).isZero();
            var note = ask(client, port, Map.of("question", "鞋子破损了，怎么退？"));
            assertThat(note.path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            var session = call(client, port, "session", null);
            assertThat(session.toString()).doesNotContain(order, "base64");
            String ticket = session.path("ticketId").asString();
            call(client, port, "desk/action", Map.of("action", "ACCEPT", "ticketId", ticket));
            var followUp = ask(client, port, Map.of("question", "那第八天呢？"));
            assertThat(followUp.path("status").asString()).isEqualTo("HUMAN");
            var desk = call(client, port, "desk", null);
            assertThat(desk.at("/stats/accepted").asInt()).isOne();
            assertThat(desk.at("/stats/questions").asInt()).isZero();
            assertThat(desk.at("/session/messages").valueStream()
                    .filter(m -> m.path("role").asString().equals("customer")).map(m -> m.path("text").asString()).toList())
                    .containsExactly("请帮我转人工查一下[订单号]的退款进度", "鞋子破损了，怎么退？", "那第八天呢？");
            assertThat(calls).isEmpty();
        }
    }

    @Test
    void aReturnPolicyCannotEstablishThatASizeExchangeIsAvailable(@LocalServerPort int port) throws Exception {
        String question = "鞋子不合脚，42码能换成41码吗？";
        var result = ask(port, question);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(question),
                embedding -> assertThat(embedding).isEqualTo(question));
        assertThat(result.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(result.path("sources").size()).isZero();
        assertThat(result.path("answer").asString()).contains("换码", "人工客服").doesNotContain(POLICY);
    }

    @Test
    void onlyTheRecommendationNeedsEmbeddingWhenStockIsCheckedLocally(@LocalServerPort int port) throws Exception {
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()) {
            var recommendation = ask(client, port, Map.of("question", "推荐一双 44 码的鞋"));
            assertThat(recommendation.at("/products/0/id").asString()).isEqualTo("shoe-2");
            assertThat(calls).containsExactly("推荐一双 44 码的鞋");
            calls.clear();
            var unknown = ask(client, port, Map.of("question", "有现货吗？"));
            assertThat(unknown.path("answer").asString()).contains("山行徒步鞋", "44 码", "暂无");
            var stock = ask(client, port, Map.of("question", "那42码呢？"));
            assertThat(stock.path("answer").asString()).contains("山行徒步鞋", "有现货");
            assertThat(stock.at("/sources/0/source").asString()).isEqualTo("catalog/demo/shoe-2");
            assertThat(calls).isEmpty();
        }
    }

    @Test
    void onlyTheGenericTrackingQuestionReachesModelsAfterAnOrderLookup(@LocalServerPort int port) throws Exception {
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()) {
            ask(client, port, Map.of("question", "查 DEMO-1001 的物流"));
            assertThat(calls).isEmpty();
            var reply = ask(client, port, Map.of("question", "已经49小时没更新了"));
            assertThat(reply.at("/sources/0/source").asString()).isEqualTo("shipping.md");
            assertThat(calls).hasSize(2).allSatisfy(payload -> assertThat(payload)
                    .contains("物流轨迹49小时未更新").doesNotContain("DEMO-", "运输中", "分拨中心"));
            calls.clear();
            var refund = ask(client, port, Map.of("question", "那退款呢？"));
            assertThat(refund.path("answer").asString()).contains("未申请退款");
            ask(client, port, Map.of("question", "DEMO-1003 物流一直没动"));
            ask(client, port, Map.of("question", "XDEMO-1001 和 DEMO-1002 的物流"));
            assertThat(calls).isEmpty();
            var direct = ask(client, port, Map.of("question", "DEMO-1001 物流49小时没更新，备注样例甲"));
            assertThat(direct.path("answer").asString()).contains("运输中", "已超过 48 小时");
            assertThat(calls).hasSize(2).allSatisfy(payload -> assertThat(payload)
                    .contains("物流轨迹49小时未更新").doesNotContain("DEMO-", "备注样例甲", "运输中", "分拨中心"));
        }
    }

    @Test
    void orderDigitsCannotBecomePartOfTheWaitingTime(@LocalServerPort int port) throws Exception {
        var result = ask(port, "查物流 demo-1001 24小时没更新");
        assertThat(result.path("answer").asString()).contains("尚未超过 48 小时").doesNotContain("已超过");
        assertThat(calls).hasSize(2).allSatisfy(payload -> assertThat(payload)
                .contains("物流轨迹24小时未更新").doesNotContain("0124小时", "demo-", "1001", "分拨中心"));
    }

    @Test
    void failedPolicyLookupAfterSwitchingOrdersCannotReviveTheOldOrder(@LocalServerPort int port) throws Exception {
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()) {
            ask(client, port, Map.of("question", "查 DEMO-1002 的物流"));
            var reply = ask(client, port, Map.of("question", "DEMO-1001 物流53小时没更新"));
            assertThat(reply.path("answer").asString()).contains("运输中", "人工客服").doesNotContain("已签收", "已超过");
            assertThat(reply.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
            assertThat(reply.path("sources").size()).isZero();
            var next = ask(client, port, Map.of("question", "那退款呢？"));
            assertThat(next.path("answer").asString()).contains("未申请退款").doesNotContain("审核中");
            assertThat(calls).singleElement().satisfies(payload ->
                    assertThat(payload).contains("53小时").doesNotContain("DEMO-", "运输中", "已签收"));
        }
    }

    @Test
    void theModelCannotMoveOrDropTheReceiptDay(@LocalServerPort int port) throws Exception {
        for (String question : List.of("签收第八天还能退吗？", "收到货已经八天了，还能退吗？", "签收第七天还能退吗？")) {
            calls.clear();
            var answer = ask(port, question);
            assertThat(calls).satisfiesExactly(
                    rewrite -> assertThat(rewrite).contains(question),
                    embedding -> assertThat(embedding).isEqualTo(question));
            assertThat(answer.path("rewrittenQuery").asString()).isEqualTo(question);
            assertThat(answer.at("/sources/0/source").asString()).isEqualTo("returns.md");
            if (question.contains("七")) {
                assertThat(answer.path("answer").asString()).contains("第 7 天", "申请售后").doesNotContain("超过");
            } else {
                assertThat(answer.path("answer").asString()).contains("第 8 天", "超过", "人工");
            }
        }
    }

    @Test
    void retrievesWithModelRewriteAndAnswersOriginalQuestion(@LocalServerPort int port) throws Exception {
        JsonNode result = ask(port, QUESTION);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(QUESTION).doesNotContain(POLICY),
                search -> assertThat(search).isEqualTo(REWRITE),
                generation -> assertThat(generation).contains(QUESTION, POLICY));
        assertThat(result.path("mode").asString()).isEqualTo("openai");
        assertThat(result.path("rewrittenQuery").asString()).isEqualTo(REWRITE);
        assertThat(result.path("answer").asString()).isEqualTo(ANSWER);
        assertThat(result.path("sources").size()).isOne();
        assertThat(result.at("/sources/0/source").asString()).isEqualTo("returns.md");
        assertThat(result.at("/sources/0/excerpt").asString()).contains(POLICY);
    }

    @Test
    void missingEvidenceSkipsFinalChatCall(@LocalServerPort int port) throws Exception {
        JsonNode result = ask(port, UNKNOWN);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(UNKNOWN),
                search -> assertThat(search).isEqualTo("代订酒店"));
        assertThat(result.path("answer").asString()).isEqualTo(SupportAgent.HANDOFF);
        assertThat(result.path("sources").size()).isZero();
    }

    @Test
    void wrongModelRewriteCannotTurnAnUnreceivedParcelIntoAReturn(@LocalServerPort int port) throws Exception {
        // The rewrite drops the negation. Even the fallback search retrieves a misleading document.
        var result = ask(port, UNRECEIVED);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(UNRECEIVED),
                search -> assertThat(search).isEqualTo(UNRECEIVED));
        assertThat(result.path("rewrittenQuery").asString()).isEqualTo(UNRECEIVED);
        assertThat(result.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(result.path("sources").size()).isZero();
        assertThat(result.path("answer").asString()).contains("人工").doesNotContain(POLICY, "寄回");
    }

    @ParameterizedTest
    @CsvSource({
            "鞋子不合脚，退货运费谁承担？, 鞋子不合脚，退货运费谁承担？",
            "商品破损，退货运费谁承担？, 商品破损，退货运费谁承担？",
            "尺码偏大，寄回的邮费谁付？, 尺码偏大 退货运费承担规则"
    })
    void onlyRewritesPreservingTheFeeAndReasonReachRetrieval(
            String question, String expectedSearch, @LocalServerPort int port) throws Exception {
        var reply = ask(port, question);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(question),
                embedding -> assertThat(embedding).isEqualTo(expectedSearch));
        assertThat(reply.path("rewrittenQuery").asString()).isEqualTo(expectedSearch);
        assertThat(reply.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(reply.path("sources").size()).isZero();
        assertThat(reply.path("answer").asString()).contains("运费", "人工").doesNotContain("请说明退货原因", POLICY);
    }

    @Test
    void trackingRewriteCannotChangeTheStatusOrTime(@LocalServerPort int port) throws Exception {
        for (String time : List.of("49小时", "两天", "不到49小时", "不超过48小时", "一天")) {
            calls.clear();
            String question = "物流轨迹" + time + "未更新";
            String expectedSearch = time.equals("一天") ? "快递一天没更新怎么办" : question;
            var result = ask(port, question);
            assertThat(calls).satisfiesExactly(
                    rewrite -> assertThat(rewrite).contains(question),
                    embedding -> assertThat(embedding).isEqualTo(expectedSearch));
            assertThat(result.path("rewrittenQuery").asString()).isEqualTo(expectedSearch);
            assertThat(result.at("/sources/0/source").asString()).isEqualTo("shipping.md");
            assertThat(result.path("answer").asString()).contains("人工客服核查").doesNotContain("付款后");
        }
    }

    @Test
    void aRewriteCannotReplaceRefundReviewWithPaymentSuccess(@LocalServerPort int port) throws Exception {
        String question = "银行卡退款还在审核中，多久能到账？";
        var result = ask(port, question);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(question),
                embedding -> assertThat(embedding).isEqualTo(question));
        assertThat(result.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(result.path("answer").asString()).contains("审核", "人工").doesNotContain("1 至 3");
        assertThat(result.path("sources").size()).isZero();
    }

    @Test
    void aBankQuestionOnlySendsTheBankEstimateToGeneration(@LocalServerPort int port) throws Exception {
        String question = "银行卡退款多久到账？";
        var result = ask(port, question);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(question),
                embedding -> assertThat(embedding).isEqualTo(question),
                generation -> assertThat(generation).contains("银行卡支付通常需要", question)
                        .doesNotContain("余额支付", "即时到账"));
        assertThat(result.at("/sources/0/excerpt").asString()).contains("银行卡").doesNotContain("余额");
        assertThat(result.path("answer").asString()).contains("1 至 3 个工作日");
    }

    @Test
    void anUnsupportedRefundChannelCannotBeChangedBeforeRetrieval(@LocalServerPort int port) throws Exception {
        String question = "微信支付退款多久到账？";
        var result = ask(port, question);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(question),
                embedding -> assertThat(embedding).isEqualTo(question));
        assertThat(result.path("status").asString()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(result.path("sources").size()).isZero();
        assertThat(result.path("answer").asString()).contains("人工").doesNotContain("银行卡", "即时到账");
    }

    @Test
    void rewritingCannotTurnCalendarDaysIntoBusinessDays(@LocalServerPort int port) throws Exception {
        String question = "银行卡退款已经4天还没到账";
        var result = ask(port, question);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(question),
                embedding -> assertThat(embedding).isEqualTo(question));
        assertThat(result.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
        assertThat(result.path("answer").asString()).contains("自然日", "工作日").doesNotContain("签收");
        assertThat(result.path("sources").size()).isZero();
    }

    @Test
    void losingNonReceiptFallsBackBeforeEmbeddingAndUsesOnlyConditionalAdvice(@LocalServerPort int port)
            throws Exception {
        String question = "银行卡退款4个工作日还没到账";
        var result = ask(port, question);
        assertThat(calls).satisfiesExactly(
                rewrite -> assertThat(rewrite).contains(question),
                embedding -> assertThat(embedding).isEqualTo(question));
        assertThat(result.path("status").asString()).isEqualTo("ANSWERED");
        assertThat(result.at("/sources/0/source").asString()).isEqualTo("refund.md");
        assertThat(result.path("answer").asString()).contains("若超过", "人工客服核查").doesNotContain("已经到账");
    }

    @ParameterizedTest
    @ValueSource(strings = {"000 0000 0000", "０００－００００－００００", "000　0000　0000"})
    void contactDetailsDoNotTriggerCallsOrEnterTheNextRetrieval(String phone, @LocalServerPort int port) throws Exception {
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()) {
            String contact = "电话" + phone + "，邮箱guest@example.invalid";
            var only = ask(client, port, Map.of("question", contact));
            assertThat(only.path("answer").asString()).contains("无需", "联系方式");
            assertThat(calls).isEmpty();
            String question = "银行卡退款多久到账？";
            var result = ask(client, port, Map.of("question", contact + "，" + question));
            assertThat(result.path("question").asString()).contains("[号码]", "[邮箱]");
            assertThat(result.at("/sources/0/source").asString()).isEqualTo("refund.md");
            assertThat(calls).hasSize(3).allSatisfy(payload -> assertThat(payload)
                    .doesNotContain("000 0000", "000－", "000　", "guest@", "[号码]", "[邮箱]"));
            assertThat(calls.get(1)).isEqualTo(question);
            calls.clear();
            var transfer = ask(client, port, Map.of("question", contact + "，请转人工"));
            assertThat(transfer.path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            assertThat(call(client, port, "desk", null).toString()).doesNotContain("guest@", "000 0000", "000－", "000　");
            assertThat(calls).isEmpty();
        }
    }

    @Test
    void separatedCodesStayOutOfEveryModelRequestAndTheDesk(@LocalServerPort int port) throws Exception {
        try (var client = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build()) {
            String code = "98 76 54";
            String question = "银行卡退款多久到账？";
            var only = ask(client, port, Map.of("question", "短信验证码是 " + code));
            assertThat(only.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(only.path("answer").asString()).contains("验证码");
            var mine = ask(client, port, Map.of("question", "我的短信验证码是 " + code));
            assertThat(mine.path("status").asString()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(calls).isEmpty();
            var result = ask(client, port, Map.of("question", "校验码：" + code + "，" + question));
            assertThat(calls).hasSize(3).allSatisfy(payload ->
                    assertThat(payload).doesNotContain(code, "987654", "校验码", "[私密信息]"));
            assertThat(calls.get(1)).isEqualTo(question);
            assertThat(result.at("/sources/0/source").asString()).isEqualTo("refund.md");
            calls.clear();
            var handoff = ask(client, port, Map.of("question", "验证码 " + code + "，请转人工"));
            assertThat(handoff.path("status").asString()).isEqualTo("HANDOFF_REQUESTED");
            ask(client, port, Map.of("question", "动态码为 98-76-54"));
            var desk = call(client, port, "desk", null);
            assertThat(desk.toString()).contains("[私密信息]").doesNotContain(code, "98-76-54", "987654");
            assertThat(calls).isEmpty();
        }
    }

    @Test
    void masksContactDetailsBeforeRewriteEmbeddingAndGeneration(@LocalServerPort int port) throws Exception {
        String phone = "1" + "00".repeat(5);
        String order = "AB" + "1234".repeat(3);
        var response = ask(port, QUESTION + " 电话" + phone + "，订单号" + order + "。地址是虚构市例子路12号");
        assertThat(calls).hasSize(3).allSatisfy(payload ->
                assertThat(payload).doesNotContain(phone, order, "例子路"));
        assertThat(response.toString()).doesNotContain(phone, order, "例子路");
    }

    @Test
    void imageGoesOnlyToClassifierAndCategoryGoesToRetrieval(@LocalServerPort int port) throws Exception {
        var result = ask(port, Map.of("question", "如图怎么办？", "image", TestPhoto.png()));
        assertThat(calls).satisfiesExactly(
                vision -> assertThat(vision).contains("image_url", "base64"),
                rewrite -> assertThat(rewrite).contains("破损").doesNotContain("base64"),
                embedding -> assertThat(embedding).isEqualTo("商品破损"),
                generation -> assertThat(generation).contains("保留外包装").doesNotContain("base64"));
        assertThat(result.at("/sources/0/source").asString()).isEqualTo("damage.md");
        assertThat(result.path("answer").asString()).contains("保留外包装");
    }

    private static void chat(HttpExchange exchange) throws IOException {
        var request = JSON.readTree(exchange.getRequestBody());
        String messages = request.path("messages").toString();
        calls.add(messages);
        if (messages.contains("物流轨迹53小时未更新")) {
            exchange.sendResponseHeaders(400, -1);
            exchange.close();
            return;
        }
        String content = messages.contains(POLICY) ? ANSWER : REWRITE;
        if (messages.contains("签收第八天还能退吗")) {
            content = "签收第七天能退货吗";
        } else if (messages.contains("签收第七天还能退吗")) {
            content = "下单第七天能退货吗";
        }
        if (messages.contains("物流轨迹49小时未更新")) {
            content = "物流轨迹49小时已更新";
        } else if (messages.contains("物流轨迹两天未更新")) {
            content = "物流轨迹三天未更新";
        } else if (messages.contains("物流轨迹不到49小时未更新")) {
            content = "物流轨迹49小时未更新";
        } else if (messages.contains("物流轨迹不超过48小时未更新")) {
            content = "物流轨迹超过48小时未更新";
        } else if (messages.contains("物流轨迹一天未更新")) {
            content = "快递一天没更新怎么办";
        }
        if (messages.contains("银行卡退款被拒后怎么申诉")) {
            content = "银行卡退款多久到账";
        } else if (messages.contains("银行卡退款还在审核中")) {
            content = "银行卡退款成功后多久能到账？";
        } else if (messages.contains("银行卡支付通常需要")) {
            content = "银行卡支付通常需要 1 至 3 个工作日。";
        } else if (messages.contains("银行卡退款多久到账")) {
            content = "余额退款多久到账";
        } else if (messages.contains("微信支付退款多久到账")) {
            content = "退款多久到账";
        } else if (messages.contains("银行卡退款已经4天还没到账")) {
            content = "银行卡退款已经4个工作日还没到账";
        } else if (messages.contains("银行卡退款4个工作日还没到账")) {
            content = "银行卡退款4个工作日已经到账";
        } else if (messages.contains("商品破损，退货运费")) {
            content = "退货运费承担规则";
        } else if (messages.contains("尺码偏大，寄回的邮费")) {
            content = "尺码偏大 退货运费承担规则";
        }
        if (messages.contains(UNKNOWN)) {
            content = "代订酒店";
        }
        if (messages.contains("image_url")) {
            content = "DAMAGE";
        } else if (messages.contains("保留外包装")) {
            content = "请保留外包装并上传照片。";
        } else if (messages.contains("疑似显示商品破损")) {
            content = "商品破损";
        }
        var message = Map.of("role", "assistant", "content", content);
        var choice = Map.of("index", 0, "message", message, "finish_reason", "stop");
        respond(exchange, Map.of("object", "chat.completion", "id", "chatcmpl-test", "created", 1,
                "model", request.path("model"), "choices", List.of(choice),
                "usage", Map.of("prompt_tokens", 1, "completion_tokens", 1, "total_tokens", 2)));
    }

    private static void embed(HttpExchange exchange) throws IOException {
        var request = JSON.readTree(exchange.getRequestBody());
        var data = new ArrayList<Map<String, Object>>();
        for (var input : request.path("input")) {
            String text = input.asString();
            calls.add(text);
            // A high-similarity return policy does not establish pre-delivery or postage terms.
            boolean match = text.equals(REWRITE) || text.equals(UNRECEIVED) || text.contains(POLICY)
                    || text.contains("退货运费") || text.contains("还能退吗");
            float[] vector = match ? new float[]{1, 0} : new float[]{0, 1};
            if (text.contains("银行卡支付通常") || text.startsWith("银行卡退款") || text.contains("退款多久到账")) {
                vector = new float[]{0.7f, 0.7f};
            }
            if (text.contains("物流轨迹") || text.contains("快递一天没更新")) {
                vector = new float[]{0.3f, 0.95f};
            }
            if (text.equals("代订酒店")) {
                vector = new float[]{-1, 0};
            }
            if (text.equals("商品破损") || text.contains("保留外包装")) {
                vector = new float[]{0, -1};
            }
            Object value = vector;
            if ("base64".equals(request.path("encoding_format").asString(""))) {
                byte[] bytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                        .putFloat(vector[0]).putFloat(vector[1]).array();
                value = Base64.getEncoder().encodeToString(bytes);
            }
            data.add(Map.of("object", "embedding", "index", data.size(), "embedding", value));
        }
        respond(exchange, Map.of("object", "list", "model", request.path("model"), "data", data,
                "usage", Map.of("prompt_tokens", 1, "total_tokens", 1)));
    }

    private static void respond(HttpExchange exchange, Object body) throws IOException {
        try (exchange) {
            byte[] bytes = JSON.writeValueAsBytes(body);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
