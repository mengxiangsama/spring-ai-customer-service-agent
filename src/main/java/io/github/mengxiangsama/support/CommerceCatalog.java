package io.github.mengxiangsama.support;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/** Only static product facts and versioned policies go into this index. */
final class CommerceCatalog {
    record Product(String shop, String id, String category, String name, String description,
                   String price, List<Integer> sizes) {
        CommerceService.Card card() {
            return new CommerceService.Card(id, name, description, price);
        }

        Document document() {
            String text = name + "，" + price + "。" + description + " 尺码：" + sizes + "。";
            return entry(shop, id, name, text);
        }
    }

    record Rule(String shop, String category, LocalDate from, LocalDate until, String text) {
        Document document() {
            return entry(shop, category + "-returns-" + from, "定制款退货规定（" + from + " 起）", text);
        }
    }

    private final List<Product> products;
    private final List<Rule> rules;
    private final VectorStore index;

    CommerceCatalog(ModelConfiguration.Models models) throws IOException {
        var json = JsonMapper.builder().build();
        products = List.of(json.readValue(new ClassPathResource("catalog/products.json").getContentAsByteArray(),
                Product[].class));
        rules = List.of(json.readValue(new ClassPathResource("catalog/returns.json").getContentAsByteArray(),
                Rule[].class));
        var embeddings = "demo".equals(models.mode()) ? new CatalogEmbeddings() : models.embeddings();
        index = SimpleVectorStore.builder(embeddings).build();
        index.add(products.stream().map(Product::document).toList());
        index.add(rules.stream().map(Rule::document).toList());
    }

    private static Document entry(String shop, String key, String title, String text) {
        return new Document("catalog/" + shop + "/" + key, text,
                Map.of("shop", shop, "key", key, "title", title));
    }

    List<Product> products(String shop) {
        return products.stream().filter(p -> p.shop().equals(shop)).toList();
    }

    List<Document> recommend(String shop, String query, Integer size, int limit) {
        var ids = products(shop).stream().filter(p -> size == null || p.sizes().contains(size))
                .map(Product::id).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        // Filter against server-selected product IDs before ranking. No user text enters a filter.
        var filters = new FilterExpressionBuilder();
        return index.similaritySearch(SearchRequest.builder().query(query).topK(limit)
                .filterExpression(filters.and(filters.eq("shop", shop), filters.in("key", ids.toArray())).build())
                .build());
    }

    Optional<Document> customReturn(Product product, LocalDate date) {
        var applicable = rules.stream()
                .filter(r -> r.shop().equals(product.shop()) && r.category().equals(product.category()))
                .filter(r -> !date.isBefore(r.from()) && date.isBefore(r.until())).toList();
        // An overlapping or missing version cannot be resolved by similarity.
        if (applicable.size() != 1) {
            return Optional.empty();
        }
        var rule = applicable.getFirst().document();
        var filters = new FilterExpressionBuilder();
        return index.similaritySearch(SearchRequest.builder().query("定制款退货").topK(1)
                .filterExpression(filters.and(filters.eq("shop", product.shop()),
                        filters.eq("key", rule.getMetadata().get("key"))).build()).build()).stream().findFirst();
    }

    /** Tiny offline vocabulary for the sample catalogue. */
    private static class CatalogEmbeddings implements EmbeddingModel {
        private float[] features(String text) {
            return new float[]{1, text.matches(".*(跑|轻量|透气|通勤).*") ? 2 : 0,
                    text.matches(".*(徒步|登山|户外|防滑|耐磨|爬山).*") ? 2 : 0,
                    text.contains("定制") ? 2 : 0};
        }

        @Override
        public float[] embed(Document document) {
            return features(document.getText());
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            var input = request.getInstructions();
            return new EmbeddingResponse(IntStream.range(0, input.size())
                    .mapToObj(i -> new Embedding(features(input.get(i)), i)).toList());
        }
    }
}
