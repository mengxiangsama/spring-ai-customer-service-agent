package io.github.mengxiangsama.support;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;

import static org.assertj.core.api.Assertions.assertThat;

class CommerceServiceTest {
    private static final ModelConfiguration.Models DEMO =
            new ModelConfiguration().models("demo", "", "", "", "");
    private static CommerceService service;

    @BeforeAll
    static void setUp() throws IOException {
        service = new CommerceService(DEMO);
    }

    private CommerceService.Result ask(String question, String id) {
        return service.answer(question, id, "demo", "guest").orElseThrow();
    }

    @ParameterizedTest
    @ValueSource(strings = {"怎么退款？", "鞋子不合脚怎么退", "为什么物流没更新？", "钱退到哪了，多久能到？", "退货运费谁承担？",
            "我的物流三天没更新了", "我的快递一直没动", "这单物流怎么没更新？",
            "云步轻跑鞋 42 码不合脚怎么退？", "我的订单还没发货，能换地址吗？", "现货什么时候发货？", "定制款退货运费谁承担？"})
    void leavesPolicyQuestionsForRag(String text) {
        assertThat(service.answer(text, "shoe-1", "demo", "guest")).isEmpty();
        assertThat(service.answer("[订单号] " + text, null, "demo", "guest")).isEmpty();
    }

    @Test
    void clarifiesMissingProductThenSeparatesSpecificationFromReturnPolicy() {
        String question = "这双鞋有 42 码吗？定制款能退吗？";
        assertThat(ask(question, null).status()).isEqualTo("NEEDS_CLARIFICATION");
        var answer = ask(question, "shoe-1");
        assertThat(answer.answer()).contains("有 42 码", "不代表当前有货", "定制款鞋", "人工客服");
        assertThat(answer.sources()).extracting(SupportAgent.Source::source)
                .containsExactly("catalog/demo/shoe-1", "catalog/demo/shoes-returns-2025-01-01");
        var outlet = service.answer(question, "shoe-1", "outlet", "guest").orElseThrow();
        assertThat(outlet.answer()).contains("未列出 42 码", "仅受理质量问题");
        assertThat(outlet.sources()).allMatch(source -> source.source().startsWith("catalog/outlet/"));
    }

    @Test
    void effectiveDatesUseHalfOpenIntervalsAndDoNotFallBackToOtherShops() throws IOException {
        var catalog = new CommerceCatalog(DEMO);
        var shoe = catalog.products("demo").getFirst();
        assertThat(catalog.customReturn(shoe, LocalDate.of(2024, 12, 31)).orElseThrow().getText())
                .contains("定制凭证");
        assertThat(catalog.customReturn(shoe, LocalDate.of(2025, 1, 1)).orElseThrow().getText())
                .doesNotContain("定制凭证").contains("请勿自行寄回");
        assertThat(catalog.customReturn(catalog.products("outlet").getFirst(), LocalDate.of(2024, 12, 31))).isEmpty();
    }

    @Test
    void ranksProductsOnlyInsideShopAndRequestedSizes() {
        var run = ask("推荐一双适合慢跑的鞋", null);
        assertThat(run.products()).extracting(CommerceService.Card::id).containsExactly("shoe-1");
        assertThat(run.answer()).contains("¥299").doesNotContain("¥219");
        var hike = ask("推荐一双防滑徒步鞋", null);
        assertThat(hike.products()).extracting(CommerceService.Card::id).containsExactly("shoe-2");
        assertThat(ask("推荐一双 44 码的鞋", null).products()).extracting(CommerceService.Card::id)
                .containsExactly("shoe-2");
        assertThat(ask("推荐一双 36 码的鞋", null).products()).isEmpty();
    }

    @Test
    void rewritingAnExchangeMustKeepTheDirectionAndBothSizes() {
        String question = "鞋子不合脚，42 码能换成 41 码吗？";
        assertThat(PolicyQuestion.preservesSizeExchange(question, "换码规则 42码换41码")).isTrue();
        assertThat(PolicyQuestion.preservesSizeExchange(question, "换码 41码换42码")).isFalse();
        assertThat(PolicyQuestion.preservesSizeExchange(question, "42码和41码退货流程")).isFalse();
        assertThat(PolicyQuestion.preservesSizeExchange(question, "换码条件")).isFalse();
    }

    @Test
    void aPendingQuestionCannotSelectTheSameIdInAnotherShop() {
        var first = ask("云步轻跑鞋有货吗", null);
        var outlet = service.answer("39码", null, "outlet", "guest", first.product()).orElseThrow();
        assertThat(outlet.status()).isEqualTo("NEEDS_CLARIFICATION");
        assertThat(outlet.sources()).isEmpty();
        assertThat(outlet.answer()).doesNotContain("有现货", "缺货");
    }

    @Test
    void distinguishesOutOfStockFromUnknownStockAndDifferentVariants() {
        assertThat(ask("42 码有现货吗？", "shoe-1").answer()).contains("缺货");
        assertThat(ask("41 码有现货吗？", "shoe-1").answer()).contains("有现货");
        assertThat(ask("山行徒步鞋 42 码有现货吗？", "shoe-1").answer()).contains("有现货");
        assertThat(ask("39 码有货吗", "shoe-1").status()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(ask("有货吗", "shoe-1").status()).isEqualTo("NEEDS_CLARIFICATION");
    }

    @ParameterizedTest
    @CsvSource({
            "DEMO-1001 订单状态, 已发货, 运输中",
            "查一下 demo-1001 的物流, 运输中, 已发货",
            "DEMO-1002 退款进度, 审核中, 已签收"
    })
    void returnsOnlyRequestedField(String text, String expected, String other) {
        var result = ask(text, null);
        assertThat(result.status()).isEqualTo("ANSWERED");
        assertThat(result.answer()).contains(expected).doesNotContain(other, "guest", "DEMO-");
        assertThat(result.sources()).isEmpty();
        assertThat(result.products()).isEmpty();
    }

    @Test
    void anInvalidReferenceCannotSelectAnotherOrderInTheSameMessage() {
        for (String question : List.of("XDEMO-1001 和 DEMO-1002 的物流", "DEMO-1001A 和 DEMO-1002 订单状态",
                "DEMO-1002 和 DEMO-10010 的退款进度")) {
            var result = ask(question, null);
            assertThat(result.status()).isEqualTo("NEEDS_CLARIFICATION");
            assertThat(result.answer()).doesNotContain("已签收", "审核中", "运输中", "售后处理中");
        }
        assertThat(ask("demo-1001 和 DEMO-1001 的物流", null).answer()).contains("运输中");
    }

    @Test
    void cannotRevealOrderExistenceOrChangeState() {
        var unknown = ask("查订单 DEMO-9999", null);
        assertThat(unknown.status()).isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(ask("查订单 DEMO-1003", null)).isEqualTo(unknown);
        assertThat(service.answer("DEMO-1001", null, "outlet", "guest").orElseThrow()).isEqualTo(unknown);
        assertThat(service.answer("DEMO-1001", null, "demo", "other").orElseThrow()).isEqualTo(unknown);
        assertThat(ask("查订单 DEMO-1004", null).answer()).contains("超时").doesNotContain("已发货", "已签收");
        assertThat(ask("我的订单到哪了", null).status()).isEqualTo("NEEDS_CLARIFICATION");
        assertThat(ask("取消订单 DEMO-1001", null).answer()).contains("无法修改订单");
        assertThat(ask("DEMO-1001", null).answer()).contains("已发货");
    }

    @Test
    void toolRejectsIdentitySuppliedInJson() {
        var order = List.of(ToolCallbacks.from(new CommerceTools())).stream()
                .filter(c -> c.getToolDefinition().name().equals("order")).findFirst().orElseThrow();
        var context = new ToolContext(Map.of("shop", "demo", "customer", "other"));
        assertThat(order.getToolDefinition().inputSchema()).doesNotContain("customer", "shop");
        assertThat(order.call("""
                {"orderId":"DEMO-1001","field":"status","customer":"guest","shop":"demo"}
                """, context)).contains("无法核实").doesNotContain("已发货");
    }
}
