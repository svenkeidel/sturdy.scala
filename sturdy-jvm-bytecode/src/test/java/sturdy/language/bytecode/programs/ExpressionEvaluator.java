package sturdy.language.bytecode.programs;

import java.util.*;

// a small tokenizer, recursive descent parser and evaluator for arithmetic expressions with variables
public class ExpressionEvaluator {
    sealed interface Expr permits Num, Var, BinOp, Neg {}
    record Num(double value) implements Expr {}
    record Var(String name) implements Expr {}
    record BinOp(char op, Expr left, Expr right) implements Expr {}
    record Neg(Expr inner) implements Expr {}

    static class ParseException extends RuntimeException {
        ParseException(String msg) { super(msg); }
    }

    static List<String> tokenize(String input) {
        List<String> tokens = new ArrayList<>();
        int i = 0;
        while (i < input.length()) {
            char c = input.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (Character.isDigit(c) || c == '.') {
                int start = i;
                while (i < input.length() && (Character.isDigit(input.charAt(i)) || input.charAt(i) == '.')) i++;
                tokens.add(input.substring(start, i));
            } else if (Character.isLetter(c)) {
                int start = i;
                while (i < input.length() && Character.isLetterOrDigit(input.charAt(i))) i++;
                tokens.add(input.substring(start, i));
            } else if ("+-*/()^".indexOf(c) >= 0) {
                tokens.add(String.valueOf(c));
                i++;
            } else {
                throw new ParseException("unexpected character '" + c + "' at " + i);
            }
        }
        return tokens;
    }

    static class Parser {
        private final List<String> tokens;
        private int pos = 0;
        Parser(List<String> tokens) { this.tokens = tokens; }

        private String peek() { return pos < tokens.size() ? tokens.get(pos) : null; }
        private String next() { return tokens.get(pos++); }

        Expr parse() {
            Expr e = expr();
            if (peek() != null) throw new ParseException("trailing token " + peek());
            return e;
        }

        private Expr expr() {
            Expr left = term();
            while ("+".equals(peek()) || "-".equals(peek())) {
                char op = next().charAt(0);
                left = new BinOp(op, left, term());
            }
            return left;
        }

        private Expr term() {
            Expr left = factor();
            while ("*".equals(peek()) || "/".equals(peek())) {
                char op = next().charAt(0);
                left = new BinOp(op, left, factor());
            }
            return left;
        }

        private Expr factor() {
            Expr base = unary();
            if ("^".equals(peek())) { next(); return new BinOp('^', base, factor()); }
            return base;
        }

        private Expr unary() {
            String t = peek();
            if (t == null) throw new ParseException("unexpected end of input");
            if (t.equals("-")) { next(); return new Neg(unary()); }
            if (t.equals("(")) {
                next();
                Expr e = expr();
                if (!")".equals(peek())) throw new ParseException("expected )");
                next();
                return e;
            }
            next();
            if (Character.isDigit(t.charAt(0)) || t.charAt(0) == '.') return new Num(Double.parseDouble(t));
            return new Var(t);
        }
    }

    static double eval(Expr e, Map<String, Double> env) {
        if (e instanceof Num n) return n.value();
        if (e instanceof Var v) {
            Double value = env.get(v.name());
            if (value == null) throw new IllegalArgumentException("unbound variable " + v.name());
            return value;
        }
        if (e instanceof Neg n) return -eval(n.inner(), env);
        BinOp b = (BinOp) e;
        double l = eval(b.left(), env), r = eval(b.right(), env);
        switch (b.op()) {
            case '+': return l + r;
            case '-': return l - r;
            case '*': return l * r;
            case '/': return l / r;
            case '^': return Math.pow(l, r);
            default: throw new IllegalStateException();
        }
    }

    static String show(Expr e) {
        if (e instanceof Num n) return n.value() == Math.floor(n.value()) ? String.valueOf((long) n.value()) : String.valueOf(n.value());
        if (e instanceof Var v) return v.name();
        if (e instanceof Neg n) return "(-" + show(n.inner()) + ")";
        BinOp b = (BinOp) e;
        return "(" + show(b.left()) + " " + b.op() + " " + show(b.right()) + ")";
    }

    public static void main(String[] args) {
        Map<String, Double> env = new HashMap<>();
        env.put("x", 3.0);
        env.put("y", 0.5);
        String[] inputs = { "1 + 2 * 3", "(1 + 2) * 3", "2 ^ 3 ^ 2", "-x * (y + 1.5)", "x / 0", "10 / 4 - y", "z + 1", "3 + * 4", "2 $ 3", "((x))" };
        for (String input : inputs) {
            try {
                Expr e = new Parser(tokenize(input)).parse();
                System.out.println(show(e) + " = " + eval(e, env));
            } catch (ParseException ex) {
                System.out.println("parse error: " + ex.getMessage());
            } catch (IllegalArgumentException ex) {
                System.out.println("eval error: " + ex.getMessage());
            }
        }
    }
}
