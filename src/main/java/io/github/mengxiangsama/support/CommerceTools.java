package io.github.mengxiangsama.support;

import java.util.Map;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import tools.jackson.databind.json.JsonMapper;

/** Local read-only fixtures. Shop and customer come exclusively from the server's ToolContext. */
final class CommerceTools {
    enum Shipping {
        IN_TRANSIT("运输中，包裹已离开分拨中心"), DELIVERED("已签收"), PENDING("未发货");

        final String label;
        Shipping(String label) {
            this.label = label;
        }
    }

    record Lookup(boolean verified, String message, Shipping shipping) {
        Lookup(boolean verified, String message) {
            this(verified, message, null);
        }
    }
    private record Order(String shop, String owner, String status, Shipping shipping, String refund) {}
    private record Variant(String shop, String productId, int size) {}

    private static final Map<String, Order> ORDERS = Map.of(
            "DEMO-1001", new Order("demo", "guest", "已发货", Shipping.IN_TRANSIT, "未申请退款"),
            "DEMO-1002", new Order("demo", "guest", "售后处理中", Shipping.DELIVERED, "退款申请审核中，尚未退款"),
            "DEMO-1003", new Order("demo", "other", "待付款", Shipping.PENDING, "未申请退款"),
            "DEMO-1004", new Order("demo", "guest", null, null, null));

    private static final Map<Variant, Integer> STOCK = Map.of(
            new Variant("demo", "shoe-1", 41), 6,
            new Variant("demo", "shoe-1", 42), 0,
            new Variant("demo", "shoe-2", 42), 3,
            new Variant("outlet", "shoe-1", 39), 2);

    private final JsonMapper json = JsonMapper.builder().build();
    private final ToolCallback[] callbacks = ToolCallbacks.from(this);

    Lookup lookup(String tool, Map<String, ?> args, String shop, String customer) {
        if (shop == null || customer == null) {
            return new Lookup(false, "无法验证查询身份，请联系人工客服。");
        }
        var context = new ToolContext(Map.of("shop", shop, "customer", customer));
        for (ToolCallback callback : callbacks) {
            if (callback.getToolDefinition().name().equals(tool)) {
                String result = callback.call(json.writeValueAsString(args), context);
                return json.readValue(result, Lookup.class);
            }
        }
        throw new IllegalArgumentException("Unknown commerce tool");
    }

    @Tool(description = "查询当前顾客在本店演示订单的单项状态、物流或退款进度。")
    public Lookup order(String orderId, String field, ToolContext context) {
        Order order = ORDERS.get(orderId);
        if (order == null || !order.shop().equals(context.getContext().get("shop"))
                || !order.owner().equals(context.getContext().get("customer"))) {
            return new Lookup(false, "无法核实这笔演示订单，请检查单号或联系人工客服。");
        }
        if (order.status() == null) {
            return new Lookup(false, "演示订单查询超时，请稍后重试或联系人工客服。");
        }
        return switch (field) {
            case "shipping" -> new Lookup(true, "演示物流进度：" + order.shipping().label + "。", order.shipping());
            case "refund" -> new Lookup(true, "演示退款进度：" + order.refund() + "。");
            case "status" -> new Lookup(true, "演示订单状态：" + order.status() + "。");
            default -> new Lookup(false, "不支持该查询。");
        };
    }

    @Tool(description = "只读查询本店商品指定尺码的演示库存。")
    public Lookup stock(String productId, int size, ToolContext context) {
        Integer quantity = STOCK.get(new Variant((String) context.getContext().get("shop"), productId, size));
        if (quantity == null) {
            return new Lookup(false, "暂无该尺码的库存数据，请联系人工客服核实。");
        }
        return new Lookup(true, "演示库存显示该尺码" + (quantity > 0 ? "有现货。" : "暂时缺货。"));
    }
}
