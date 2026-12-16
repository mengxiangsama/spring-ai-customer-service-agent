package io.github.mengxiangsama.support;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

/** Offline regression suite. Add examples in rag-evaluation.json without changing the evaluator. */
class RagEvaluationTest {
    record Example(String previous, String question, List<String> searchTerms, String status,
                   Map<String, String> evidence, List<String> required, List<String> forbidden) {}

    @Test
    void evaluateDemoAnswers() throws IOException {
        var models = new ModelConfiguration().models("demo", "", "", "", "");
        var rules = new PathMatchingResourcePatternResolver().getResources("classpath*:knowledge/*.md");
        var agent = new SupportAgent(models, rules, 3, 0.45);
        Example[] examples;
        try (var input = new ClassPathResource("rag-evaluation.json").getInputStream()) {
            examples = JsonMapper.builder().build().readValue(input, Example[].class);
        }

        assertThat(Arrays.stream(examples).flatMap(e -> e.evidence().keySet().stream()).distinct())
                .contains("returns.md", "refund.md", "address.md", "shipping.md", "damage.md", "invoice.md");
        var metrics = Map.of("ANSWERED", new Score(), "INSUFFICIENT_EVIDENCE", new Score(),
                "NEEDS_CLARIFICATION", new Score());
        var followUps = new Score();
        try {
            assertAll("Demo RAG", Arrays.stream(examples).map(example -> (Executable) () -> {
                var score = metrics.get(example.status());
                score.total++;
                boolean followUp = example.previous() != null;
                if (followUp) {
                    followUps.total++;
                }
                String previous = followUp ? agent.ask(example.previous()).standaloneQuestion() : "";
                var reply = agent.ask(example.question(), previous);
                verify(example, reply);
                score.passed++;
                if (followUp) {
                    followUps.passed++;
                }
            }));
        } finally {
            System.out.printf("[RAG demo] evidence+answer=%s refusal=%s clarification=%s follow-up=%s%n",
                    metrics.get("ANSWERED"), metrics.get("INSUFFICIENT_EVIDENCE"),
                    metrics.get("NEEDS_CLARIFICATION"), followUps);
        }
        assertThat(metrics.values()).allMatch(score -> score.total > 0);
        assertThat(followUps.total).isPositive();
    }

    private static void verify(Example expected, SupportAgent.Reply actual) {
        String label = (expected.previous() == null ? "" : expected.previous() + " → ") + expected.question();
        assertThat(expected.required()).as(label).isNotEmpty();
        assertThat(expected.forbidden()).as(label).isNotEmpty();
        assertThat(expected.evidence().isEmpty()).as(label).isEqualTo(!"ANSWERED".equals(expected.status()));
        assertThat(actual.status()).as(label).isEqualTo(expected.status());
        assertThat(actual.answer()).as(label).contains(expected.required().toArray(String[]::new))
                .doesNotContain(expected.forbidden().toArray(String[]::new));
        if (expected.searchTerms() != null) {
            assertThat(actual.rewrittenQuery()).as(label).contains(expected.searchTerms().toArray(String[]::new));
        }
        assertThat(actual.sources()).as(label).extracting(SupportAgent.Source::source)
                .containsExactlyInAnyOrderElementsOf(expected.evidence().keySet());
        for (var source : actual.sources()) {
            String fact = expected.evidence().get(source.source());
            assertThat(source.excerpt()).as(label).contains(fact);
            assertThat(actual.candidates()).as(label).anySatisfy(candidate -> {
                assertThat(candidate.source()).isEqualTo(source.source());
                assertThat(candidate.excerpt()).contains(fact);
            });
        }
    }

    private static class Score {
        int total;
        int passed;

        @Override
        public String toString() {
            return passed + "/" + total;
        }
    }
}
