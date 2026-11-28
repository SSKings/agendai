package com.sskings.agendai.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Os padrões que o CodeQL do CI barra, pegos aqui, no {@code ./mvnw verify}, antes de virar alerta no PR. Varre o
 * código de produção E o de teste: o CodeQL não distingue dado de teste de dado de fora, e o padrão que se aceita no
 * teste acaba copiado para a produção. Regras em CLAUDE.md ("Código seguro").
 */
class SecureCodingRulesTest {

    static final Path MAIN = Path.of("src/main/java");
    static final Path TEST = Path.of("src/test/java");

    /** Literal de string (com escapes) e text block; o que sobra é código. */
    static final Pattern STRING = Pattern.compile("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\])*\"");
    static final Pattern SQL = Pattern.compile("^\\s*(SELECT|INSERT|UPDATE|DELETE|WITH|CREATE|ALTER|DROP|CALL)\\s|(^|\\s)(FROM|WHERE|VALUES|SET|JOIN)\\s",
            Pattern.CASE_INSENSITIVE);
    /** Constante de compilação (MAIÚSCULAS, opcionalmente qualificada): o CodeQL não a trata como entrada. */
    static final Pattern CONSTANT_END = Pattern.compile("(^|[^\\w.])([A-Z]\\w*\\.)*[A-Z][A-Z0-9_]*$");
    static final Pattern CONSTANT_START = Pattern.compile("^([A-Z]\\w*\\.)*[A-Z][A-Z0-9_]*\\b(?!\\s*[.(])");

    record Source(Path path, String text) {}

    static List<Source> sources(Path root) {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(p -> p.toString().endsWith(".java")).map(p -> {
                try {
                    return new Source(p, Files.readString(p));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Literais de SQL concatenados com algo que não é literal (variável, chamada, parâmetro): a consulta tem de ser
     * parametrizada ({@code ?} / {@code :nome}). Literal + literal (quebra de linha) pode.
     */
    static List<String> concatenatedSql(Source s) {
        List<String> found = new ArrayList<>();
        Matcher m = STRING.matcher(s.text());
        while (m.find()) {
            String literal = m.group();
            if (!SQL.matcher(literal.replace("\"", "")).find()) continue;
            String before = s.text().substring(0, m.start()).stripTrailing();
            String after = s.text().substring(m.end()).stripLeading();
            boolean joinedBefore = before.endsWith("+") && !endsWithLiteral(before.substring(0, before.length() - 1));
            boolean joinedAfter = after.startsWith("+") && !startsWithLiteral(after.substring(1));
            if (joinedBefore || joinedAfter) {
                found.add(s.path() + ":" + line(s.text(), m.start()) + "  " + literal.lines().findFirst().orElse(""));
            }
        }
        return found;
    }

    static boolean endsWithLiteral(String code) {
        String c = code.stripTrailing();
        return c.endsWith("\"") || CONSTANT_END.matcher(c).find();
    }

    static boolean startsWithLiteral(String code) {
        String c = code.stripLeading();
        return c.startsWith("\"") || CONSTANT_START.matcher(c).find();
    }

    static int line(String text, int offset) {
        return (int) text.substring(0, offset).chars().filter(c -> c == '\n').count() + 1;
    }

    /** O mesmo teste aplicado a um trecho de código (para provar que a regra pega o que deve). */
    static List<String> concatenatedSql(String code) {
        return concatenatedSql(new Source(Path.of("exemplo.java"), code));
    }

    @Test
    @DisplayName("Nenhum SQL montado por concatenação, nem em teste (java/concatenated-sql-query)")
    void noConcatenatedSql() {
        List<String> found = new ArrayList<>();
        for (Path root : List.of(MAIN, TEST)) sources(root).forEach(s -> found.addAll(concatenatedSql(s)));
        assertThat(found).as("use parâmetros (? ou :nome) em vez de concatenar").isEmpty();
    }

    @Test
    @DisplayName("A regra pega concatenação com variável e deixa passar literal + literal e consulta parametrizada")
    void ruleWorks() {
        assertThat(concatenatedSql("st.execute(\"SELECT * FROM x WHERE id = '\" + id + \"'\");")).hasSize(1);
        assertThat(concatenatedSql("String sql = \"SELECT \" + function + \"(?)\";")).hasSize(1);
        assertThat(concatenatedSql("q(\"DELETE FROM t WHERE a = \" + a);")).hasSize(1);
        assertThat(concatenatedSql("q(\"SELECT a\" +\n  \" FROM t WHERE b = ?\");")).isEmpty();
        assertThat(concatenatedSql("em.createNativeQuery(\"SELECT outbox_purge(:before, :max)\");")).isEmpty();
        assertThat(concatenatedSql("log.info(\"Limpeza: \" + n);")).as("texto sem SQL").isEmpty();
        assertThat(concatenatedSql("get(base + \"/bookings?from=\" + day);")).as("URL não é SQL").isEmpty();
        assertThat(concatenatedSql("@Query(\"select b from B b order by \" + ACTIVE_FIRST)")).as("constante").isEmpty();
        assertThat(concatenatedSql("q(\"select a from t where b = \" + Outra.CONSTANTE);")).isEmpty();
        assertThat(concatenatedSql("q(\"select a from t where b = \" + CONSTANTE.valor());")).as("chamada não é constante").hasSize(1);
        assertThat(concatenatedSql("q(\"select a from t where b = \" + valor);")).as("minúsculas também").hasSize(1);
    }

    @Test
    @DisplayName("Aleatoriedade só de SecureRandom no código de produção (java/insecure-randomness)")
    void secureRandomOnly() {
        List<String> found = new ArrayList<>();
        Pattern weak = Pattern.compile("new\\s+(java\\.util\\.)?Random\\s*\\(|Math\\.random\\s*\\(|ThreadLocalRandom\\.current\\s*\\(");
        for (Source s : sources(MAIN)) {
            String code = STRING.matcher(s.text()).replaceAll("\"\"");
            Matcher m = weak.matcher(code);
            while (m.find()) found.add(s.path() + ":" + line(code, m.start()));
        }
        assertThat(found).as("token, código e chave vêm de SecureRandom").isEmpty();
    }

    @Test
    @DisplayName("Sem printStackTrace nem System.out/err no código de produção (o log estruturado é o único canal)")
    void noConsoleOutput() {
        List<String> found = new ArrayList<>();
        Pattern console = Pattern.compile("\\.printStackTrace\\s*\\(|System\\.(out|err)\\.");
        for (Source s : sources(MAIN)) {
            String code = STRING.matcher(s.text()).replaceAll("\"\"");
            Matcher m = console.matcher(code);
            while (m.find()) found.add(s.path() + ":" + line(code, m.start()));
        }
        assertThat(found).isEmpty();
    }
}
