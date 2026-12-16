package io.github.mengxiangsama.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.Resource;
import org.springframework.util.Assert;

record KnowledgeBase(VectorStore store, int size) {

    static KnowledgeBase load(Resource[] files, EmbeddingModel embeddings) throws IOException {
        Assert.notEmpty(files, "Knowledge base cannot be empty");
        var documents = new ArrayList<Document>();
        for (Resource file : files) {
            String[] sections = file.getContentAsString(StandardCharsets.UTF_8).strip().split("\\R", 2);
            String source = file.getFilename();
            Assert.isTrue(sections.length == 2 && sections[0].startsWith("# ")
                    && !sections[0].substring(2).isBlank() && !sections[1].isBlank(),
                    "Expected a Markdown heading and body in " + source);
            String title = sections[0].substring(2).strip();
            documents.add(new Document(source, title + "\n" + sections[1].strip(),
                    Map.of("title", title, "source", source)));
        }
        var store = SimpleVectorStore.builder(embeddings).build();
        store.add(documents);
        return new KnowledgeBase(store, documents.size());
    }
}
