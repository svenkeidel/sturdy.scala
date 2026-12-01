package sturdy.language.bytecode.programs;

import java.util.*;
import java.util.function.Function;

public class Generics {
    static class Box<T extends Comparable<T>> {
        private T value;
        Box(T value) { this.value = value; }
        T get() { return value; }
        boolean isBigger(Box<T> other) { return value.compareTo(other.value) > 0; }
        <R extends Comparable<R>> Box<R> map(Function<T, R> f) { return new Box<>(f.apply(value)); }
    }

    static <T extends Comparable<T>> T max(List<T> xs) {
        T best = xs.get(0);
        for (T x : xs) if (x.compareTo(best) > 0) best = x;
        return best;
    }

    static class Node<T> {
        T val; Node<T> next;
        Node(T val, Node<T> next) { this.val = val; this.next = next; }
    }

    static <T> int length(Node<T> n) { return n == null ? 0 : 1 + length(n.next); }

    public static void main(String[] args) {
        Box<Integer> a = new Box<>(5), b = new Box<>(9);
        System.out.println(a.isBigger(b) + " " + b.isBigger(a));
        System.out.println(a.map(x -> "v" + x).get());
        System.out.println(max(Arrays.asList(3, 17, 4)));
        System.out.println(max(Arrays.asList("kiwi", "banana", "zucchini", "apple")));
        Node<String> list = new Node<>("a", new Node<>("b", new Node<>("c", null)));
        System.out.println(length(list));
        Optional<String> opt = Optional.of("present");
        System.out.println(opt.map(String::length).orElse(-1));
        System.out.println(Optional.empty().isPresent());
        Comparator<String> byLength = Comparator.comparingInt(String::length);
        List<String> words = new ArrayList<>(List.of("ccc", "a", "bb"));
        words.sort(byLength.reversed());
        System.out.println(words);
    }
}
