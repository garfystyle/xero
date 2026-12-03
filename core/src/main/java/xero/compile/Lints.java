package xero.compile;

import xero.data.Names;
import xero.lang.Ast;
import xero.lang.Ast.Span;
import xero.lang.Diagnostic;
import xero.lang.Keywords;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class Lints {
    private record Site(String file, Span at) {}

    private final Context c;
    private final Map<String, Site> assigned = new LinkedHashMap<>();
    private final Set<String> read = new HashSet<>();
    private final List<String> texts = new ArrayList<>();
    private boolean opaque;

    Lints(Context c) {
        this.c = c;
    }

    void assigned(String name, Span at) {
        assigned.putIfAbsent(name, new Site(c.diagnostics.file, at));
    }

    void read(String name) {
        read.add(name);
        name(name);
    }

    void name(String name) {
        if (name.indexOf('%') >= 0) text(name);
    }

    void parameterRead(String text, Span at, boolean quoteName) {
        if (text == null || text.indexOf('%') < 0 || c.current == null) return;
        Ast.Func declared = (c.current.process() ? c.processes : c.functions).getOrDefault(c.current.name(), c.current);
        java.util.regex.Matcher m = Wire.PARAMETER_READ.matcher(text);
        while (m.find()) {
            String name = m.group(1);
            if (declared.params().stream().noneMatch(p -> p.name().equals(name))) continue;
            String outer = c.variables.get(name);
            if (m.group().startsWith("%var(") && ("game".equals(outer) || "save".equals(outer))) continue;
            String fixed = text.replace(m.group(), "%var_line(" + name + ")");
            c.warning(m.group() + " читает не параметр, а одноимённую переменную: без неё здесь 0, параметр доступен через %var_line(" + name + ")", at, null,
                    quoteName ? Hints.replace(at, "`" + fixed + "`") : null);
            return;
        }
    }

    boolean pauses(Ast.Block block) {
        if (block == null) return false;
        for (Ast.Stmt s : block.stmts()) if (pauses(s)) return true;
        return false;
    }

    private boolean pauses(Ast.Stmt s) {
        if (!c.calls.count(s).isEmpty()) return true;
        return switch (s) {
            case Ast.Jump j -> !j.kind().equals("continue");
            case Ast.Run r -> calls(r.call()) || pauses(r.body());
            case Ast.If i -> pauses(i.otherwise()) || i.branches().stream().anyMatch(b -> pauses(b.body()));
            case Ast.Repeat r -> pauses(r.body());
            case Ast.ForRange f -> pauses(f.body());
            case Ast.ForEach f -> pauses(f.body());
            case Ast.While w -> pauses(w.body());
            case Ast.Forever f -> pauses(f.body());
            default -> false;
        };
    }

    private boolean calls(Ast.Expr e) {
        Ast.Expr inner = e instanceof Ast.Targeted t ? t.inner() : e;
        if (!(inner instanceof Ast.Call call)) return false;
        if (c.userCall(call) || call.qualifier() == null && call.name().equals("call")) return true;
        Names.Entry entry = c.names.resolve(Names.Space.ACTION, call.shown());
        return entry != null && Wire.LOOP_EXITS.contains(entry.action().canonical());
    }

    void text(String text) {
        if (text != null && !text.isEmpty()) texts.add(text);
    }

    void opaque() {
        opaque = true;
    }

    private boolean failed() {
        for (Diagnostic d : c.diagnostics) if (d.error()) return true;
        return false;
    }

    void report() {
        if (opaque || failed()) return;
        for (Map.Entry<String, Site> e : assigned.entrySet()) {
            String name = e.getKey();
            String scope = c.variables.get(name);
            if (read.contains(name) || c.declared.contains(name) || name.startsWith(Wire.TEMP) || name.indexOf('%') >= 0
                    || !("local".equals(scope) || "line".equals(scope)) || mentioned(name)) continue;
            String meant = misspelled(name);
            if (meant == null) continue;
            Span at = e.getValue().at();
            c.diagnostics.add(new Diagnostic(false, "«" + name + "» задана, но нигде не читается", at.start(), at.end(),
                    Suggest.meant(meant), Hints.replace(at, Keywords.name(meant))).in(e.getValue().file()));
        }
    }

    private String misspelled(String name) {
        if (name.length() < 4) return null;
        String best = null;
        int bestDistance = name.length() <= 6 ? 1 : 2;
        for (String other : new java.util.TreeSet<>(read)) {
            if (other.equals(name) || other.startsWith(Wire.TEMP) || other.indexOf('%') >= 0 || digitless(other).equals(digitless(name)))
                continue;
            int d = Suggest.distance(name.toLowerCase(java.util.Locale.ROOT), other.toLowerCase(java.util.Locale.ROOT));
            if (d <= bestDistance && (best == null || d < bestDistance)) {
                best = other;
                bestDistance = d;
            }
        }
        return best;
    }

    private static String digitless(String name) {
        StringBuilder out = new StringBuilder();
        for (char ch : name.toCharArray()) if (!Character.isDigit(ch)) out.append(ch);
        return out.toString();
    }

    private boolean mentioned(String name) {
        for (String text : texts) if (word(text, name)) return true;
        return false;
    }

    private static boolean word(String text, String name) {
        int at = text.indexOf(name);
        while (at >= 0) {
            int end = at + name.length();
            boolean before = at == 0 || !part(text.charAt(at - 1));
            boolean after = end == text.length() || !part(text.charAt(end));
            if (before && after) return true;
            at = text.indexOf(name, at + 1);
        }
        return false;
    }

    private static boolean part(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_';
    }
}
