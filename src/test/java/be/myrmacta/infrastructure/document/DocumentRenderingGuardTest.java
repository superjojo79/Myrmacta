package be.myrmacta.infrastructure.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.document.model.TemplateProcessingException;
import be.myrmacta.infrastructure.config.DocumentTemplateCostProperties;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.context.ExpressionContext;
import org.thymeleaf.dialect.IDialect;
import org.thymeleaf.engine.AbstractTemplateHandler;
import org.thymeleaf.model.IModelFactory;
import org.thymeleaf.model.ITemplateEvent;
import org.thymeleaf.preprocessor.IPreProcessor;
import org.thymeleaf.standard.expression.IStandardExpression;
import org.thymeleaf.standard.expression.IStandardExpressionParser;
import org.thymeleaf.standard.expression.IStandardVariableExpression;
import org.thymeleaf.standard.expression.StandardExpressionExecutionContext;
import org.thymeleaf.standard.expression.StandardExpressions;
import org.thymeleaf.templatemode.TemplateMode;

/**
 * Garde-fous du rendu : chaque test échoue tout de suite si l'appel qui borne, filtre ou refuse est retiré.
 */
@ExtendWith(BoundedTestExecution.class)
class DocumentRenderingGuardTest {

    private static final String TIME_LIMIT = "Template cost limit exceeded (render time limit exceeded)";

    private static final long ONE_MILLI_IN_NANOS = 1_000_000L;

    @Test
    void checkDeadline_passesUntilTheClockPassesTheDeadline_thenRefuses() {
        ManualClock clock = new ManualClock(0L);
        ExpressionLimits limits = new ExpressionLimits(10, 100, 1_000L, 5L);
        try (ExpressionLimits.Scope ignored = limits.begin(clock)) {
            assertThatCode(ExpressionLimits::checkDeadline).doesNotThrowAnyException();
            clock.advance(5 * ONE_MILLI_IN_NANOS);
            assertThatCode(ExpressionLimits::checkDeadline).doesNotThrowAnyException();
            clock.advance(1L);
            assertThatThrownBy(ExpressionLimits::checkDeadline)
                    .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                    .hasMessage(TIME_LIMIT);
        }
    }

    @Test
    void checkDeadline_outsideARender_doesNothing() {
        assertThatCode(ExpressionLimits::checkDeadline).doesNotThrowAnyException();
    }

    @Test
    void charge_usesTheSameClockAsTheDeadline() {
        ManualClock clock = new ManualClock(0L);
        ExpressionLimits limits = new ExpressionLimits(10, 100, 1_000L, 5L);
        try (ExpressionLimits.Scope ignored = limits.begin(clock)) {
            assertThatCode(() -> ExpressionLimits.charge(1L)).doesNotThrowAnyException();
            clock.advance(5 * ONE_MILLI_IN_NANOS);
            assertThatCode(() -> ExpressionLimits.charge(1L)).doesNotThrowAnyException();
            clock.advance(1L);
            assertThatThrownBy(() -> ExpressionLimits.charge(1L))
                    .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                    .hasMessage(TIME_LIMIT);
        }
    }

    @Test
    void nestedScopes_keepTheirOwnClocks() {
        ManualClock outer = new ManualClock(0L);
        ManualClock inner = new ManualClock(0L);
        ExpressionLimits limits = new ExpressionLimits(10, 100, 1_000L, 5L);
        try (ExpressionLimits.Scope ignored = limits.begin(outer)) {
            try (ExpressionLimits.Scope nested = limits.begin(inner)) {
                inner.advance(5 * ONE_MILLI_IN_NANOS + 1);
                assertThatThrownBy(ExpressionLimits::checkDeadline)
                        .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                        .hasMessage(TIME_LIMIT);
            }
            assertThatCode(ExpressionLimits::checkDeadline).doesNotThrowAnyException();
        }
    }

    @Test
    void resetMaterialized_clearsTheRunningTotal_andDoesNothingOutsideARender() {
        assertThatCode(ExpressionLimits::resetMaterialized).doesNotThrowAnyException();

        ExpressionLimits limits = new ExpressionLimits(10, 100, 0L, 60_000L);
        try (ExpressionLimits.Scope ignored = limits.begin()) {
            ExpressionLimits.accountMaterialized(8);
            ExpressionLimits.resetMaterialized();
            assertThatCode(() -> ExpressionLimits.accountMaterialized(8)).doesNotThrowAnyException();
        }
    }

    @Test
    void accountMaterialized_addsOnlyAfterTheFirstOperand_andStopsAtTheCeiling() {
        ExpressionLimits limits = new ExpressionLimits(10, 10, 1_000L, 60_000L);
        try (ExpressionLimits.Scope ignored = limits.begin()) {
            ExpressionLimits.accountMaterialized(10);
            ExpressionLimits.accountMaterialized(0);
            assertThatThrownBy(() -> ExpressionLimits.accountMaterialized(1))
                    .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                    .hasMessage("Template cost limit exceeded (string longer than 10 characters)");
        }
    }

    @Test
    void accountMaterialized_chargesOneUnitPer64Characters_andRefusesWhenTheBudgetIsGone() {
        ExpressionLimits enough = new ExpressionLimits(10, 10_000, 1L, 60_000L);
        try (ExpressionLimits.Scope ignored = enough.begin()) {
            ExpressionLimits.accountMaterialized(64);
            assertThatCode(() -> ExpressionLimits.accountMaterialized(64)).doesNotThrowAnyException();
        }

        ExpressionLimits broke = new ExpressionLimits(10, 10_000, 1L, 60_000L);
        try (ExpressionLimits.Scope ignored = broke.begin()) {
            ExpressionLimits.accountMaterialized(64);
            ExpressionLimits.accountMaterialized(64);
            assertThatThrownBy(() -> ExpressionLimits.accountMaterialized(64))
                    .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                    .hasMessage("Template cost limit exceeded (evaluation budget exhausted)");
        }
    }

    @Test
    void accountMaterialized_outsideARender_doesNothing() {
        assertThatCode(() -> ExpressionLimits.accountMaterialized(10_000)).doesNotThrowAnyException();
    }

    @Test
    void theSystemClock_stillOpensABudget() {
        ExpressionLimits limits = new ExpressionLimits(10, 100, 5L, 60_000L);
        try (ExpressionLimits.Scope ignored = limits.begin()) {
            assertThatCode(() -> ExpressionLimits.charge(5L)).doesNotThrowAnyException();
            assertThatThrownBy(() -> ExpressionLimits.charge(1L))
                    .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                    .hasMessageContaining("evaluation budget exhausted");
        }
    }

    @Test
    void everyHandlerEvent_ticksTheDeadlineBeforeDelegating() {
        IModelFactory models = SafeHtmlTemplateEngineFactory.htmlStringEngine()
                .getConfiguration()
                .getModelFactory(TemplateMode.HTML);
        List<Case> cases = List.of(
                new Case("start", handler -> handler.handleTemplateStart(event(org.thymeleaf.model.ITemplateStart.class))),
                new Case("end", handler -> handler.handleTemplateEnd(event(org.thymeleaf.model.ITemplateEnd.class))),
                new Case("xml", handler -> handler.handleXMLDeclaration(
                        models.createXMLDeclaration("1.0", "UTF-8", "yes"))),
                new Case("doctype", handler -> handler.handleDocType(models.createHTML5DocType())),
                new Case("cdata", handler -> handler.handleCDATASection(models.createCDATASection("x"))),
                new Case("comment", handler -> handler.handleComment(models.createComment("c"))),
                new Case("text", handler -> handler.handleText(models.createText("bonjour"))),
                new Case("standalone", handler -> handler.handleStandaloneElement(models.createStandaloneElementTag("br"))),
                new Case("open", handler -> handler.handleOpenElement(models.createOpenElementTag("p"))),
                new Case("close", handler -> handler.handleCloseElement(models.createCloseElementTag("p"))),
                new Case("pi", handler -> handler.handleProcessingInstruction(
                        models.createProcessingInstruction("xml-stylesheet", "href=\"a\""))));

        for (Case one : cases) {
            RecordingHandler next = new RecordingHandler();
            RenderDeadlineHandler handler = new RenderDeadlineHandler();
            handler.setNext(next);
            ManualClock clock = new ManualClock(0L);
            ExpressionLimits limits = new ExpressionLimits(10, 100, 1_000L, 5L);
            try (ExpressionLimits.Scope ignored = limits.begin(clock)) {
                one.call.accept(handler);
                assertThat(next.events).as(one.name).containsExactly(one.name);

                clock.advance(5 * ONE_MILLI_IN_NANOS + 1);
                assertThatThrownBy(() -> one.call.accept(handler))
                        .as(one.name)
                        .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                        .hasMessage(TIME_LIMIT);
                assertThat(next.events).as(one.name).containsExactly(one.name);
            }
        }
    }

    @Test
    void tick_resetsTheMaterializedTotalBeforeTheNextExpression() {
        RenderDeadlineHandler handler = new RenderDeadlineHandler();
        handler.setNext(new RecordingHandler());
        IModelFactory models = SafeHtmlTemplateEngineFactory.htmlStringEngine()
                .getConfiguration()
                .getModelFactory(TemplateMode.HTML);
        ExpressionLimits limits = new ExpressionLimits(10, 100, 0L, 60_000L);
        try (ExpressionLimits.Scope ignored = limits.begin()) {
            ExpressionLimits.accountMaterialized(8);
            handler.handleText(models.createText("x"));
            assertThatCode(() -> ExpressionLimits.accountMaterialized(8)).doesNotThrowAnyException();
        }
    }

    @Test
    void theDeadlineDialect_registersTheHandlerOnHtmlTextAndXml_atTheReviewedPrecedence() {
        RenderDeadlineDialect dialect = new RenderDeadlineDialect();

        assertThat(dialect.getName()).isEqualTo("render-deadline");
        assertThat(dialect.getDialectPreProcessorPrecedence()).isEqualTo(1_000);
        assertThat(dialect.getPreProcessors()).hasSize(3);
        assertThat(dialect.getPreProcessors())
                .extracting(IPreProcessor::getTemplateMode)
                .containsExactlyInAnyOrder(TemplateMode.HTML, TemplateMode.TEXT, TemplateMode.XML);
        assertThat(dialect.getPreProcessors()).allSatisfy(preprocessor -> {
            assertThat(preprocessor.getPrecedence()).isEqualTo(1_000);
            assertThat(preprocessor.getHandlerClass()).isEqualTo(RenderDeadlineHandler.class);
        });
    }

    @Test
    void onlyALimitedEngine_installsTheDeadlineDialect_andTheGuardedParser() {
        TemplateEngine unlimited = SafeHtmlTemplateEngineFactory.htmlStringEngine();
        TemplateEngine unlimitedText = SafeHtmlTemplateEngineFactory.textStringEngine();
        ExpressionLimits limits = new ExpressionLimits(10, 100, 1_000L, 60_000L);
        TemplateEngine limited = SafeHtmlTemplateEngineFactory.htmlStringEngine(limits);
        TemplateEngine limitedText = SafeHtmlTemplateEngineFactory.textStringEngine(limits);

        assertThat(names(unlimited)).doesNotContain("render-deadline");
        assertThat(names(unlimitedText)).doesNotContain("render-deadline");
        assertThat(names(limited)).contains("render-deadline");
        assertThat(names(limitedText)).contains("render-deadline");
        for (TemplateEngine engine : List.of(unlimited, unlimitedText, limited, limitedText)) {
            assertThat(StandardExpressions.getExpressionParser(engine.getConfiguration()))
                    .isInstanceOf(GuardedExpressionParser.class);
            assertThat(StandardExpressions.getVariableExpressionEvaluator(engine.getConfiguration()))
                    .isInstanceOf(SafeThymeleafVariableExpressionEvaluator.class);
        }
    }

    @Test
    void theGuardedParser_doesNotExecuteAPreprocessedExpression() {
        TemplateEngine engine = SafeHtmlTemplateEngineFactory.htmlStringEngine();
        Context context = new Context();
        context.setVariable("payload", "${label}");
        context.setVariable("label", "INJECTED-MARKER");

        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
                () -> engine.process("<p th:text=\"__${payload}__\">x</p>", context));

        assertThat(thrown).isNotNull();
        assertThat(messages(thrown)).doesNotContain("INJECTED-MARKER");
    }

    @Test
    void guardedExpressions_checkTheDeadlineOnBothExecuteOverloads() {
        ExpressionLimits limits = new ExpressionLimits(10, 100, 1_000L, 5L);
        TemplateEngine engine = SafeHtmlTemplateEngineFactory.htmlStringEngine(limits);
        ExpressionContext context = new ExpressionContext(
                engine.getConfiguration(), Locale.ROOT, Map.of("title", "Hello"));
        IStandardExpressionParser parser = StandardExpressions.getExpressionParser(engine.getConfiguration());
        IStandardExpression expression = parser.parseExpression(context, "${title}");

        assertThat(expression.getStringRepresentation()).contains("title");
        ManualClock clock = new ManualClock(0L);
        try (ExpressionLimits.Scope ignored = limits.begin(clock)) {
            assertThat(expression.execute(context)).isEqualTo("Hello");
            assertThat(expression.execute(context, StandardExpressionExecutionContext.RESTRICTED)).isEqualTo("Hello");
            // Un littéral ne passe pas par l'évaluateur : seul cet execute vérifie l'échéance.
            IStandardExpression literal = parser.parseExpression(context, "'hello'");
            assertThat(literal.execute(context)).isEqualTo("hello");
            assertThat(literal.execute(context, StandardExpressionExecutionContext.RESTRICTED)).isEqualTo("hello");
            clock.advance(5 * ONE_MILLI_IN_NANOS + 1);
            assertThatThrownBy(() -> literal.execute(context))
                    .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                    .hasMessage(TIME_LIMIT);
            assertThatThrownBy(() -> literal.execute(context, StandardExpressionExecutionContext.RESTRICTED))
                    .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                    .hasMessage(TIME_LIMIT);
            assertThatThrownBy(() -> expression.execute(context))
                    .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                    .hasMessage(TIME_LIMIT);
            assertThatThrownBy(() -> expression.execute(context, StandardExpressionExecutionContext.RESTRICTED))
                    .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                    .hasMessage(TIME_LIMIT);
        }
    }

    @Test
    void theEvaluator_isLimitedOnlyWhenItCarriesBounds() {
        assertThat(SafeThymeleafVariableExpressionEvaluator.INSTANCE.limited()).isFalse();
        SafeThymeleafVariableExpressionEvaluator limited =
                new SafeThymeleafVariableExpressionEvaluator(new ExpressionLimits(1, 1, 1L, 1L));
        assertThat(limited.limited()).isTrue();

        IStandardVariableExpression blank = raw("   ");
        assertThatThrownBy(() -> limited.evaluate(null, blank, StandardExpressionExecutionContext.RESTRICTED))
                .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                .hasMessage("Unsupported Thymeleaf expression: " + "   ");
        assertThatThrownBy(() -> SafeThymeleafVariableExpressionEvaluator.INSTANCE.evaluate(
                        null, raw(null), StandardExpressionExecutionContext.RESTRICTED))
                .isInstanceOf(org.thymeleaf.exceptions.TemplateProcessingException.class)
                .hasMessage("Unsupported Thymeleaf expression: null");
    }

    @Test
    void aSeparatedExpression_doesNotInheritThePreviousConcatenation() {
        ThymeleafHtmlTemplateProcessor processor = new ThymeleafHtmlTemplateProcessor(
                new DocumentTemplateCostProperties(1_000, 20, 100_000L, 60_000L));
        Map<String, Object> model = Map.of("a", "a".repeat(15), "b", "b".repeat(12), "c", "c".repeat(6));

        String out = processor.process("<p th:text=\"${a}\">x</p><p th:text=\"${b}+${c}\">y</p>", model);

        assertThat(out).contains("a".repeat(15)).contains("b".repeat(12) + "c".repeat(6));
    }

    @Test
    void oneExpression_stillRefusesAConcatenationPastTheCeiling() {
        ThymeleafHtmlTemplateProcessor processor = new ThymeleafHtmlTemplateProcessor(
                new DocumentTemplateCostProperties(1_000, 20, 100_000L, 60_000L));

        assertThatThrownBy(() -> processor.process(
                        "<p th:text=\"${b}+${c}\">y</p>",
                        Map.of("b", "b".repeat(12), "c", "c".repeat(12))))
                .isInstanceOf(TemplateProcessingException.class)
                .satisfies(ex -> assertThat(messages(ex)).contains("string longer than 20 characters"));
    }

    @Test
    void resetOnWrite_resetsBeforeDelegatingFlushAndClose() throws Exception {
        Class<?> type = Class.forName(
                "be.myrmacta.infrastructure.document.ThymeleafHtmlTemplateProcessor$ResetOnWrite");
        java.lang.reflect.Constructor<?> constructor = type.getDeclaredConstructor(java.io.Writer.class);
        constructor.setAccessible(true);
        java.lang.reflect.Method write = type.getDeclaredMethod("write", char[].class, int.class, int.class);
        java.lang.reflect.Method flush = type.getDeclaredMethod("flush");
        java.lang.reflect.Method close = type.getDeclaredMethod("close");
        write.setAccessible(true);
        flush.setAccessible(true);
        close.setAccessible(true);
        int[] calls = new int[2];
        java.io.StringWriter delegate = new java.io.StringWriter() {
            @Override
            public void flush() {
                calls[0]++;
            }

            @Override
            public void close() {
                calls[1]++;
            }
        };
        Object writer = constructor.newInstance(delegate);
        ExpressionLimits limits = new ExpressionLimits(10, 100, 0L, 60_000L);
        try (ExpressionLimits.Scope ignored = limits.begin()) {
            ExpressionLimits.accountMaterialized(8);
            write.invoke(writer, new char[] {'o', 'k'}, 0, 2);
            assertThatCode(() -> ExpressionLimits.accountMaterialized(8)).doesNotThrowAnyException();
        }
        flush.invoke(writer);
        close.invoke(writer);
        assertThat(calls).containsExactly(1, 1);
        assertThat(delegate.toString()).isEqualTo("ok");
    }

    @Test
    void anOutOfMemoryRaisedWhileRendering_isReportedAsTooExpensive() {
        ThymeleafHtmlTemplateProcessor processor = new ThymeleafHtmlTemplateProcessor();
        Object bomb = new Object() {
            @Override
            public String toString() {
                throw new OutOfMemoryError("simulated");
            }
        };

        assertThatThrownBy(() -> processor.process("<p th:text=\"${#strings.length(bomb)}\">x</p>", Map.of("bomb", bomb)))
                .isInstanceOf(TemplateProcessingException.class)
                .hasMessage("Failed to process Thymeleaf template: the template is too expensive to render")
                .hasCauseInstanceOf(OutOfMemoryError.class);
    }

    @Test
    void fragmentsDoNotReadAFileOrAUrl() throws Exception {
        Path secret = Files.createTempFile("myrmacta-secret", ".html");
        Files.writeString(secret, "SECRET-FILE-CONTENT");
        try {
            ThymeleafHtmlTemplateProcessor processor = new ThymeleafHtmlTemplateProcessor();
            String out = processor.process(
                    "<div th:replace=\"${fragment}\">FALLBACK</div>"
                            + "<div th:insert=\"${link}\">FALLBACK</div>"
                            + "<div th:include=\"${remote}\">FALLBACK</div>",
                    Map.of(
                            "fragment", "<b th:text=\"${secret}\">z</b>",
                            "link", secret.toUri().toString(),
                            "remote", "https://example.invalid/secret",
                            "secret", "EXECUTED-SECRET"));
            assertThat(out).contains("FALLBACK").doesNotContain("EXECUTED-SECRET").doesNotContain("SECRET-FILE-CONTENT");
        } finally {
            Files.deleteIfExists(secret);
        }
    }

    @Test
    void forbiddenTypesAndMethods_areRefusedWithTheExpressionInTheMessage() {
        ThymeleafHtmlTemplateProcessor processor = new ThymeleafHtmlTemplateProcessor();
        for (String expression : List.of(
                "${T(java.lang.Runtime)}",
                "${T(java.lang.System)}",
                "${T(java.lang.Class)}",
                "${T(java.lang.Thread)}",
                "${T(java.lang.reflect.Method)}",
                "${T(java.lang.ClassLoader)}",
                "${T(java.lang.Math).abs(-1)}",
                "${new java.lang.ProcessBuilder('id')}",
                "${title.class}",
                "${title.getClass()}",
                "${#strings.getClass()}",
                "${#strings.wait()}",
                "${#strings.notify()}",
                "${#strings.notifyAll()}",
                "${#beans.x}",
                "${#request.x}",
                "${#exec.x}")) {
            assertThatThrownBy(() -> processor.process("<p th:text=\"" + expression + "\">x</p>", Map.of("title", "Hello")))
                    .as(expression)
                    .isInstanceOf(TemplateProcessingException.class)
                    .satisfies(ex -> {
                        String chain = messages(ex);
                        assertThat(chain).contains("Unsupported Thymeleaf expression");
                        assertThat(chain).doesNotContain("Hello");
                    });
        }
    }

    private static String messages(Throwable error) {
        StringBuilder chain = new StringBuilder();
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current.getMessage() != null) {
                chain.append(current.getMessage()).append('\n');
            }
        }
        return chain.toString();
    }

    private static List<String> names(TemplateEngine engine) {
        List<String> names = new ArrayList<>();
        for (IDialect dialect : engine.getDialects()) {
            names.add(dialect.getName());
        }
        return names;
    }

    private static IStandardVariableExpression raw(String value) {
        return new IStandardVariableExpression() {
            @Override
            public String getExpression() {
                return value;
            }

            @Override
            public boolean getUseSelectionAsRoot() {
                return false;
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static <T extends ITemplateEvent> T event(Class<T> type) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "toString" -> type.getSimpleName();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> null;
                };
            }
            Class<?> returned = method.getReturnType();
            if (returned == boolean.class) {
                return false;
            }
            if (returned == int.class || returned == short.class || returned == byte.class) {
                return 0;
            }
            if (returned == long.class) {
                return 0L;
            }
            if (returned == char.class) {
                return '\0';
            }
            return null;
        };
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private record Case(String name, Consumer<RenderDeadlineHandler> call) {}

    private static final class RecordingHandler extends AbstractTemplateHandler {
        private final List<String> events = new ArrayList<>();

        @Override
        public void handleTemplateStart(org.thymeleaf.model.ITemplateStart model) {
            events.add("start");
        }

        @Override
        public void handleTemplateEnd(org.thymeleaf.model.ITemplateEnd model) {
            events.add("end");
        }

        @Override
        public void handleXMLDeclaration(org.thymeleaf.model.IXMLDeclaration model) {
            events.add("xml");
        }

        @Override
        public void handleDocType(org.thymeleaf.model.IDocType model) {
            events.add("doctype");
        }

        @Override
        public void handleCDATASection(org.thymeleaf.model.ICDATASection model) {
            events.add("cdata");
        }

        @Override
        public void handleComment(org.thymeleaf.model.IComment model) {
            events.add("comment");
        }

        @Override
        public void handleText(org.thymeleaf.model.IText model) {
            events.add("text");
        }

        @Override
        public void handleStandaloneElement(org.thymeleaf.model.IStandaloneElementTag model) {
            events.add("standalone");
        }

        @Override
        public void handleOpenElement(org.thymeleaf.model.IOpenElementTag model) {
            events.add("open");
        }

        @Override
        public void handleCloseElement(org.thymeleaf.model.ICloseElementTag model) {
            events.add("close");
        }

        @Override
        public void handleProcessingInstruction(org.thymeleaf.model.IProcessingInstruction model) {
            events.add("pi");
        }
    }
}
