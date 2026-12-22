package io.github.mengxiangsama.support;

import java.util.Optional;
import java.util.regex.Pattern;

/** One shop-scoped question. Availability is always looked up again, never remembered. */
record ProductQuery(String shop, String id, Integer size, boolean stock, boolean customReturn) {
    private static final Pattern SIZE_REPLY = Pattern.compile(
            "(?:那|就|换成|换|改成|是|不是|要|我穿|我要)?([0-9]{2})码?(?:呢|的呢)?[。?？!！]*");
    private static final Pattern CHOICE = Pattern.compile(
            "(?:那|就|选|就选|我要)?这(?:双|款|个)(?:[0-9]{2}码)?呢?[。?？!！]*");
    // Only a short reference may inherit a card. Unrecognized names and “另一款” require a new choice.
    private static final Pattern REFERENCE_WORD = Pattern.compile(
            "请问|麻烦|帮我|查一下|查查|看看|那|就|选|这双鞋?子?|这款鞋?子?|这个|它|该款|这件|商品详情"
            + "|介绍一下|多少钱|价格|哪些尺码|哪些码|什么码|尺码|[0-9]{2}码?|我穿|我要|要|换成?|改成|不是|是"
            + "|现货|库存|有货|缺货|断货|现在|目前|还|有|没|吗|呢|的|呀|啊|了|多少"
            + "|定制款?|可以退|可退|能退|退货|怎么退|退|[。?？!！]");

    static Optional<ProductQuery> resolve(String question, String shop, String selected,
                                          CommerceCatalog.Product named, Integer size, ProductQuery previous) {
        String text = PolicyQuestion.compact(question);
        boolean stock = text.matches(".*(现货|有货|库存|缺货|断货).*") && !text.contains("发货");
        boolean custom = text.contains("定制") && text.matches(".*(能退|可以退|退货|退吗|可退|怎么退).*");
        // A name or size in an after-sales question does not make it a catalogue lookup.
        if (text.matches(".*(运费|邮费|快递费|提现).*")
                || !custom && text.matches(".*(不合脚|退货|退款|怎么退|能退|破损|寄回).*")) {
            return Optional.empty();
        }
        boolean choice = CHOICE.matcher(named == null ? text : text.replace(named.name(), "这款")).matches();
        boolean detail = text.matches(".*(价格|多少钱|哪些码|什么码|哪些尺码|商品详情|介绍一下).*")
                || named != null && choice;
        if ("".equals(selected) || previous != null && !previous.shop().equals(shop)) {
            previous = null;
        }
        if (named == null && !REFERENCE_WORD.matcher(text).replaceAll("").isEmpty()) {
            selected = null;
            previous = null;
        }
        String id = named == null ? selected : named.id();
        if (id == null && previous != null) {
            id = previous.id();
        }
        if (previous != null && (previous.id() == null || previous.id().equals(id))) {
            // “42 码有货吗 → 选云步轻跑鞋 41 码” supplies the missing product and corrects the size.
            if (previous.id() == null && id != null && choice) {
                size = size == null ? previous.size() : size;
                stock = previous.stock();
                custom = previous.customReturn();
                detail = true;
            }
            var shortSize = SIZE_REPLY.matcher(text);
            if (previous.stock() && shortSize.matches()) {
                size = Integer.valueOf(shortSize.group(1));
                stock = true;
            }
            if (stock && size == null) {
                size = previous.size();
            }
        }
        return size == null && !stock && !custom && !detail ? Optional.empty()
                : Optional.of(new ProductQuery(shop, id, size, stock, custom));
    }
}
