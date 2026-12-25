package io.github.mengxiangsama.support;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

@Service
class CommerceService {
    record VerifiedOrder(String id, CommerceTools.Shipping shipping, boolean refundQuery) {}
    record Result(String status, String answer, List<Card> products, List<SupportAgent.Source> sources,
                  VerifiedOrder order, ProductQuery product) {
        Result(String status, String answer, List<Card> products, List<SupportAgent.Source> sources) {
            this(status, answer, products, sources, null, null);
        }
    }
    record Card(String id, String name, String description, String price) {}

    private static final Pattern ORDER = Pattern.compile("(?i)(?<![A-Z0-9])DEMO-[0-9]{4}(?![A-Z0-9])");
    private static final String ANSWERED = "ANSWERED";
    private static final String CLARIFY = "NEEDS_CLARIFICATION";
    private static final String UNKNOWN = "INSUFFICIENT_EVIDENCE";

    private final CommerceCatalog catalog;
    private final CommerceTools tools = new CommerceTools();

    CommerceService(ModelConfiguration.Models models) throws IOException {
        this.catalog = new CommerceCatalog(models);
    }

    Optional<Result> answer(String question, String productId, String shopId, String customerId) {
        return answer(question, productId, shopId, customerId, null);
    }

    Optional<Result> answer(String question, String productId, String shopId, String customerId, ProductQuery previous) {
        var orders = ORDER.matcher(question).results().map(m -> m.group().toUpperCase(Locale.ROOT)).distinct().toList();
        String intent = question.replace("[订单号]", "");
        boolean orderQuery = intent.matches("(?is).*(DEMO-|订单号|订单状态|订单进度|查订单|我的退款进度).*");
        boolean personalTracking = intent.matches("(?s).*(我的快递|我的物流|(?:这单|订单).*(?:到哪|发货了吗|派送|物流|进度|状态)).*");
        // “在哪里查看物流” asks for instructions, while “我的快递在哪” requires a verified order.
        boolean lookup = intent.matches("(?s).*(帮我查|查一下|查查|(?:到哪|在哪)(?!里?[查看])|取消|帮我退|催单).*");
        if (!orders.isEmpty() || orderQuery || (TrackingDelay.stalled(intent) ? lookup : personalTracking)) {
            return Optional.of(order(question, orders, shopId, customerId));
        }

        // Both sizes matter for a size exchange. It is not a multi-product stock lookup.
        if (PolicyQuestion.asksSizeExchange(question)) {
            return Optional.empty();
        }
        var items = catalog.products(shopId);
        var named = items.stream().filter(p -> question.contains(p.name())).toList();
        var sizes = PolicyQuestion.sizes(question).stream().distinct().toList();
        if (named.size() > 1 || sizes.size() > 1) {
            return Optional.of(plain(CLARIFY, "请一次选择一款商品和一个尺码。"));
        }
        Integer size = sizes.isEmpty() ? null : sizes.getFirst();
        if (question.matches("(?s).*(推荐|帮我挑|帮我选).*")) {
            return Optional.of(recommend(question, shopId, size));
        }
        var resolved = ProductQuery.resolve(question, shopId, productId, named.isEmpty() ? null : named.getFirst(),
                size, previous);
        if (resolved.isEmpty()) {
            return Optional.empty();
        }
        var query = resolved.get();
        var product = items.stream().filter(p -> p.id().equals(query.id())).findFirst();
        if (product.isEmpty()) {
            return Optional.of(new Result(CLARIFY, "请先告诉我商品名称，或选择要咨询的商品。",
                    items.stream().map(CommerceCatalog.Product::card).toList(), List.of(), null,
                    new ProductQuery(shopId, null, query.size(), query.stock(), query.customReturn())));
        }
        return Optional.of(details(product.get(), query, customerId));
    }

    static String withoutOrderIds(String question) {
        return ORDER.matcher(question).replaceAll(" ");
    }

    private Result order(String question, List<String> ids, String shop, String customer) {
        if (question.matches("(?s).*(取消订单|帮我取消|改址|修改地址|帮我退|立刻退款|马上退款|发起退款).*")) {
            return plain(UNKNOWN, "这里只能查询演示订单，无法修改订单或执行退款。请通过订单页面办理或联系人工客服。");
        }
        // Reject a malformed second identifier instead of silently picking the one that parsed.
        if (ids.size() != 1 || question.contains("[订单号]")
                || withoutOrderIds(question).toUpperCase(Locale.ROOT).contains("DEMO-")) {
            return plain(CLARIFY, "请提供一个演示单号，例如 DEMO-1001 查物流或 DEMO-1002 查退款。请勿发送真实单号。");
        }
        String field = question.matches("(?s).*(退款|退钱|到账|钱退).*") ? "refund"
                : question.matches("(?s).*(快递|物流|运输|包裹|到哪|派送|快件|运单|轨迹).*") ? "shipping" : "status";
        var result = tools.lookup("order", Map.of("orderId", ids.getFirst(), "field", field), shop, customer);
        if (!result.verified()) {
            return plain(UNKNOWN, result.message());
        }
        return new Result(ANSWERED, result.message(), List.of(), List.of(),
                new VerifiedOrder(ids.getFirst(), result.shipping(), field.equals("refund")), null);
    }

    private Result recommend(String question, String shop, Integer size) {
        if (!question.matches("(?s).*(鞋|跑步|慢跑|徒步|爬山|登山|商品|产品|推荐一下).*")) {
            return plain(CLARIFY, "演示商品库收录了鞋款。想找慢跑鞋还是徒步鞋？");
        }
        int limit = question.matches("(?s).*(跑|徒步|登山|爬山|一双|防滑|透气).*") ? 1 : 2;
        var hits = catalog.recommend(shop, question, size, limit);
        if (hits.isEmpty()) {
            return plain(UNKNOWN, "本店商品资料中没有符合该规格的鞋款。");
        }
        var items = catalog.products(shop);
        var cards = hits.stream().map(d -> items.stream()
                .filter(p -> p.id().equals(d.getMetadata().get("key"))).findFirst().orElseThrow().card()).toList();
        String answer = cards.stream().map(c -> c.name() + "（" + c.price() + "）" + c.description())
                .collect(Collectors.joining("\n"));
        var focus = cards.size() == 1 ? new ProductQuery(shop, cards.getFirst().id(), size, false, false) : null;
        return new Result(ANSWERED, answer, cards, hits.stream().map(CommerceService::source).toList(), null, focus);
    }

    private Result details(CommerceCatalog.Product product, ProductQuery query, String customer) {
        Integer size = query.size();
        boolean stock = query.stock();
        boolean customReturn = query.customReturn();
        var sources = new ArrayList<SupportAgent.Source>();
        var answer = new StringBuilder();
        String status = ANSWERED;
        if (size != null || stock || !customReturn) {
            sources.add(source(product.document()));
            if (size == null) {
                answer.append(product.document().getText());
                if (stock) {
                    answer.append("请告诉我要查询库存的尺码。");
                    status = CLARIFY;
                }
            } else if (!product.sizes().contains(size)) {
                answer.append(product.name()).append("未列出 ").append(size).append(" 码。");
            } else {
                answer.append(product.name()).append("有 ").append(size).append(" 码这个规格。");
                if (stock) {
                    var result = tools.lookup("stock", Map.of("productId", product.id(), "size", size),
                            product.shop(), customer);
                    answer.append(result.message());
                    status = result.verified() ? ANSWERED : UNKNOWN;
                } else {
                    answer.append("规格信息不代表当前有货。");
                }
            }
        }
        if (customReturn) {
            var policy = catalog.customReturn(product, LocalDate.now(ZoneId.of("Asia/Shanghai")));
            if (policy.isPresent()) {
                sources.add(source(policy.get()));
                answer.append(policy.get().getText());
            } else {
                answer.append("暂时无法确认适用的定制款退货规则，请联系人工客服。");
                status = UNKNOWN;
            }
        }
        return new Result(status, answer.toString(), List.of(product.card()), List.copyOf(sources), null, query);
    }

    private static Result plain(String status, String answer) {
        return new Result(status, answer, List.of(), List.of());
    }

    private static SupportAgent.Source source(Document doc) {
        return new SupportAgent.Source((String) doc.getMetadata().get("title"), doc.getId(), doc.getScore(), doc.getText());
    }
}
